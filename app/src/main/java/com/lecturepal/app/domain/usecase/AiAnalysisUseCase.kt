package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.ai.AiProviderRegistry
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.agent.AgentHistory
import com.lecturepal.app.domain.agent.AgentQaTurn
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AI 分析、问答与厂商配置的统一入口。
 *
 * 取消语义：所有挂起方法必须原样抛出 CancellationException，不得写 aiState=FAILED、
 * 不得返回 Result.failure。取消只说明这次请求被中断（用户退出、Worker 被停），
 * 与「分析失败」是两件事，写成失败会覆盖掉上一次成功的结果。
 */
@Singleton
class AiAnalysisUseCase @Inject constructor(
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo,
    private val aiResultRepo: IAiResultRepo,
    private val encryptedPrefs: EncryptedPrefsManager,
    /**
     * 厂商选择统一收口在这里。旧实现本类持有四个 Provider 并各写一遍
     * when 分支，接一家新厂商要改四处；漏改就是「设置页显示已配好、分析却说未配置」。
     */
    private val providers: AiProviderRegistry
) {

    private val TAG = "LecturePal_AI"

    private fun getActiveProvider(): AiProvider = providers.active()

    fun getActiveProviderType(): AiProviderType = providers.activeType()

    fun getProviderType(): AiProviderType = getActiveProvider().type

    fun isAnyProviderConfigured(): Boolean = providers.isAnyConfigured()

    /**
     * 对讲座进行完整 AI 分析
     * 流程：获取字幕文本 → 调用 AI 分析 → 保存结果
     */
    suspend fun analyzeLecture(lectureId: String): Result<AiAnalysisResult> = withContext(Dispatchers.Default) {
        try {
            val provider = getActiveProvider()
            if (!provider.isConfigured) {
                LogTrack.lectureI(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_WAITING_CONFIG,
                    "provider=${provider.type.displayName}")
                return@withContext Result.failure(400, "请先配置 ${provider.type.displayName} API Key")
            }

            return@withContext executeAnalysis(lectureId, provider)
        } catch (e: CancellationException) {
            // 取消不是失败：不写 aiState=FAILED，不覆盖上一次成功的分析结果
            throw e
        } catch (e: Exception) {
            LogTrack.lectureE(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_FAILED,
                "error=${e.message}", e)
            // 失败也要落库，否则详情页仍显示上一次的状态（可能是「未配置」）
            lectureRepo.updateProcessingState(
                lectureId,
                aiState = LectureSession.ProcessingSubState.FAILED
            )
            Result.failure(500, e.message ?: "AI 分析失败")
        }
    }

    /**
     * 使用指定 Provider 重新分析（不重新录制，只用已有 Transcript）
     */
    suspend fun analyzeWithProvider(
        lectureId: String,
        providerType: AiProviderType
    ): Result<AiAnalysisResult> = withContext(Dispatchers.Default) {
        try {
            val provider = providerFor(providerType)
                ?: return@withContext Result.failure(400, "${providerType.displayName} 暂未实现")

            if (!provider.isConfigured) {
                LogTrack.lectureI(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_WAITING_CONFIG,
                    "provider=${providerType.displayName}")
                return@withContext Result.failure(400, "请先配置 ${providerType.displayName} API Key")
            }

            return@withContext executeAnalysis(lectureId, provider)
        } catch (e: CancellationException) {
            // 取消不是失败：重新分析被中断时已有结果保持原样
            throw e
        } catch (e: Exception) {
            LogTrack.lectureE(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_FAILED,
                "error=${e.message}", e)
            Result.failure(500, e.message ?: "AI 分析失败")
        }
    }

    /**
     * 核心分析逻辑
     */
    private suspend fun executeAnalysis(
        lectureId: String,
        provider: AiProvider
    ): Result<AiAnalysisResult> {
        // 日志：AI 状态
        LogTrack.lectureI(lectureId, "AI_PROVIDER",
            "provider=${provider.type.name.lowercase()} displayName=${provider.type.displayName}")
        LogTrack.lectureI(lectureId, "AI_MODEL",
            "model=${provider.model}")
        LogTrack.lectureI(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_RUNNING,
            "start")

        lectureRepo.updateProcessingProgress(lectureId, 70, "AI_ANALYZING", "AI 分析中")

        // 获取字幕文本（Transcript）
        val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
        if (subtitles.isEmpty()) {
            LogTrack.lectureW(lectureId, "AI_ANALYSIS_NO_TRANSCRIPT",
                "subtitleCount=0")
            return Result.failure(400, "没有字幕数据，请先生成字幕")
        }

        val content = subtitles.joinToString(" ") { it.text }
        LogTrack.lectureI(lectureId, "AI_TRANSCRIPT_SIZE",
            "chars=${content.length} subtitleCount=${subtitles.size}")

        // 调用 AI 分析
        LogTrack.lectureI(lectureId, "AI_ANALYSIS_START",
            "provider=${provider.type.displayName} transcriptChars=${content.length}")
        // 长讲座不能一次塞进去：两小时的课字幕三四万字，超上下文、
        // 又贵又慢，而且中段内容会被稀释。先分块逐段浓缩，再用浓缩结果做
        // 最终分析（map-reduce）。短内容仍然只发一次请求，行为不变。
        val chunks = TranscriptChunker.chunk(content)
        val result = if (chunks.size <= 1) {
            provider.analyze(content)
        } else {
            LogTrack.lectureI(lectureId, "AI_ANALYSIS_CHUNKED",
                "chunks=${chunks.size} transcriptChars=${content.length}")
            val partials = chunks.mapIndexed { index, chunk ->
                lectureRepo.updateProcessingProgress(
                    lectureId, 70, "AI_ANALYZING",
                    "AI 分析中（第 ${index + 1}/${chunks.size} 段）"
                )
                provider.generateSummary(chunk, 600)
            }
            provider.analyze(partials.joinToString("\n\n"))
        }

        // 保存结果
        aiResultRepo.saveAnalysis(lectureId, provider.type.name.lowercase(), result)

        if (result.summary.isNotBlank()) {
            lectureRepo.updateSummary(lectureId, result.summary)
        }

        // 必须把 aiState 回写成 SUCCESS。
        // 旧实现这里只写 summaryText，`aiState` 永远停在录制收尾时的
        // SKIPPED_NOT_CONFIGURED——于是详情页「处理状态」显示「AI 分析 未配置」，
        // 而正下方就是完整的 AI 摘要，用户一眼看出自相矛盾（实机截图）。
        //
        // 整体状态也要一起修。Worker 里 AI 失败会把整场标成
        // PARTIAL_AI_FAILED，用户在分析页点「重新分析」成功后 aiState 变 SUCCESS、
        // 摘要也有了，processingStatus 却还停在「AI 分析失败」（实机 40e1f5a6 那场）。
        // 只在原状态确实是 PARTIAL_AI_FAILED 时才升级，避免盖掉「字幕缺失」这类更严重的标记。
        val healedStatus = lectureRepo.getSessionById(lectureId).data
            ?.takeIf { it.processingStatus == LectureSession.ProcessingStatus.PARTIAL_AI_FAILED }
            ?.let { LectureSession.ProcessingStatus.COMPLETED }
        lectureRepo.updateProcessingState(
            lectureId,
            status = healedStatus,
            aiState = LectureSession.ProcessingSubState.SUCCESS
        )

        lectureRepo.updateProcessingProgress(lectureId, 90, "AI_COMPLETED", "AI 分析完成")
        LogTrack.lectureI(lectureId, LectureSession.AiAnalysisState.AI_ANALYSIS_SUCCESS,
            "summaryLen=${result.summary.length} keyPoints=${result.keyPoints.size} keywords=${result.keywords.size}")

        return Result.success(result)
    }

    /**
     * 单轮问答（Claude / Gemini 等非 OpenAI 兼容厂商走这里）。
     *
     * @param history 此前已完成的问答，用于接住追问。这几家走原生协议、没有消息数组，
     *   所以历史以纯文本前缀并进 context。裁剪规则与 Agent 路径同一套
     *   （[AgentHistory.trim]），不要在这里另写一份。
     */
    suspend fun askQuestion(
        lectureId: String,
        question: String,
        history: List<AgentQaTurn> = emptyList()
    ): Result<AiQA> = withContext(Dispatchers.Default) {
        try {
            val provider = getActiveProvider()
            if (!provider.isConfigured) {
                return@withContext Result.failure(400, "请先配置 ${provider.type.displayName} API Key")
            }

            val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
            val transcript = subtitles.joinToString(" ")
            // 只把与问题最相关的段落交给模型：整场字幕塞进去既贵又答不准。
            val context = TranscriptChunker.selectRelevant(transcript, question)
            val historyBlock = AgentHistory.trim(history).joinToString("\n\n") {
                "问：${it.question}\n答：${it.answer}"
            }
            val fullContext = if (historyBlock.isBlank()) {
                context
            } else {
                "【此前对话】\n$historyBlock\n\n【课程转写片段】\n$context"
            }

            val answer = provider.askQuestion(fullContext, question)
            Result.success(answer)
        } catch (e: CancellationException) {
            // 取消不是失败：问答页退出时被取消，不该给用户留一条「问答失败」
            throw e
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AI question failed: ${e.message}", e)
            Result.failure(500, e.message ?: "AI 问答失败")
        }
    }

    /**
     * 读取会话本身（问答页要用它把引用时间戳换成视频跳转参数）。
     * 只做透传，避免让 UI 再注入一个 Repo。
     */
    suspend fun getSession(lectureId: String): Result<LectureSession> = withContext(Dispatchers.IO) {
        lectureRepo.getSessionById(lectureId)
    }

    suspend fun getAnalysisResult(lectureId: String): Result<AiAnalysisResult?> =
        withContext(Dispatchers.IO) {
            try {
                val result = aiResultRepo.getLatestAnalysis(lectureId)
                Result.success(result)
            } catch (e: CancellationException) {
                // 取消不是查询失败
                throw e
            } catch (e: Exception) {
                Result.failure(500, e.message ?: "获取分析结果失败")
            }
        }

    /**
     * 测试连接：向指定 Provider 发送简单请求以验证 API Key 和网络连通性
     */
    suspend fun testConnection(providerType: AiProviderType): Result<String> = withContext(Dispatchers.IO) {
        try {
            val provider = providerFor(providerType)
                ?: return@withContext Result.failure(400, "${providerType.displayName} 暂未实现")
            if (!provider.isConfigured) {
                return@withContext Result.failure(400, "未配置 API Key")
            }
            // 发送简短的测试请求
            provider.generateSummary("Hello", 10)
            Result.success("连接成功")
        } catch (e: CancellationException) {
            // 用户切走设置页时请求被取消，不能显示成「连接失败」
            throw e
        } catch (e: Exception) {
            // 这里只给「原因」，不加「连接失败」前缀：两个调用方（设置页 /
            // 分析页）各自负责前缀。旧实现两边都加，分析页于是显示成
            // 「连接失败: 连接失败: HTTP 401 ...」。
            Result.failure(500, e.message ?: "未知错误")
        }
    }

    /**
     * 持久化 Provider 的 API Key 到加密存储。
     *
     * 旧实现调用 provider.configure(apiKey) 只设内存变量：
     *   - 杀进程即丢，下次启动 isConfigured=false（设置页明明显示已配好）
     *   - 分析页的“API Key 弹窗”入口只存内存，根本没落盘
     * 现在统一存进 EncryptedPrefsManager，三个 Provider 已改为请求时实时读取，
     * 因此无需再调用任何 configure()，保存即生效、重启不丢。
     */
    suspend fun configureProvider(providerType: AiProviderType, apiKey: String): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                // 必须检查返回值：Keystore 运行期失效时 encrypt 会失败并丢弃写入，
                // 旧实现 saveApiKey 返回 Unit，UI 依旧显示"已保存" → 用户陷入
                // 「设置页保存成功但每次提示请先配置」。
                if (!encryptedPrefs.saveApiKey(providerType.name, apiKey)) {
                    return@withContext Result.failure(
                        500,
                        "API Key 保存失败：本机加密存储不可用，请重启应用后重试"
                    )
                }
                // 不记录 API Key 内容
                android.util.Log.d(TAG, "API_KEY_CONFIGURED provider=${providerType.displayName}")
                Result.success(Unit)
            } catch (e: CancellationException) {
                // 保存本身是同步的，取消只可能来自外层作用域；这里透传，
                // 避免将来把保存改成挂起调用后又退回「取消当配置失败」
                throw e
            } catch (e: Exception) {
                Result.failure(500, e.message ?: "配置失败")
            }
        }
    }

    /** 把枚举映射到已实现的 Provider；未实现的返回 null（不再误映射到 OpenAI） */
    private fun providerFor(providerType: AiProviderType): AiProvider? = providers.provider(providerType)
}