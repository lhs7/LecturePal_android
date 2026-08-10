package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AiAnalysisUseCase @Inject constructor(
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo,
    private val aiResultRepo: IAiResultRepo,
    private val openAiProvider: com.lecturepal.app.data.ai.OpenAiProvider,
    private val claudeAiProvider: com.lecturepal.app.data.ai.ClaudeAiProvider,
    private val geminiAiProvider: com.lecturepal.app.data.ai.GeminiAiProvider
) {

    private val TAG = "LecturePal_AI"

    /**
     * 获取 AI 提供商
     * 按优先级：OpenAI > Claude > Gemini
     */
    private fun getActiveProvider(): AiProvider {
        return when {
            openAiProvider.isConfigured -> openAiProvider
            claudeAiProvider.isConfigured -> claudeAiProvider
            geminiAiProvider.isConfigured -> geminiAiProvider
            else -> openAiProvider // 默认返回 OpenAI（虽然未配置，但调用时会报错提示）
        }
    }

    fun getProviderType(): AiProviderType = getActiveProvider().type

    /**
     * 对讲座进行完整 AI 分析
     * 流程：获取字幕文本 → 调用 AI 分析 → 保存结果
     */
    suspend fun analyzeLecture(lectureId: String): Result<AiAnalysisResult> = withContext(Dispatchers.Default) {
        try {
            val provider = getActiveProvider()
            if (!provider.isConfigured) {
                return@withContext Result.failure(400, "请先配置 ${provider.type.displayName} API Key")
            }

            lectureRepo.updateProcessingProgress(lectureId, 70, "AI_ANALYZING", "AI 分析中")

            // 获取字幕文本
            val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
            if (subtitles.isEmpty()) {
                return@withContext Result.failure(400, "没有字幕数据，请先生成字幕")
            }

            val content = subtitles.joinToString(" ") { it.text }

            // 调用 AI 分析
            android.util.Log.d(TAG, "AI_ANALYSIS_STARTED lectureId=$lectureId")
            val result = provider.analyze(content)

            // 保存结果
            aiResultRepo.saveAnalysis(lectureId, provider.type.name.lowercase(), result)

            // 更新讲座摘要
            if (result.summary.isNotBlank()) {
                lectureRepo.updateSummary(lectureId, result.summary)
            }

            lectureRepo.updateProcessingProgress(lectureId, 90, "AI_COMPLETED", "AI 分析完成")
            android.util.Log.d(TAG, "AI_SUMMARY_COMPLETED lectureId=$lectureId")

            Result.success(result)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AI analysis failed: ${e.message}", e)
            Result.failure(500, e.message ?: "AI 分析失败")
        }
    }

    /**
     * AI 问答
     */
    suspend fun askQuestion(lectureId: String, question: String): Result<AiQA> = withContext(Dispatchers.Default) {
        try {
            val provider = getActiveProvider()
            if (!provider.isConfigured) {
                return@withContext Result.failure(400, "请先配置 ${provider.type.displayName} API Key")
            }

            val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
            val context = subtitles.joinToString(" ") { it.text }

            val answer = provider.askQuestion(context, question)
            Result.success(answer)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AI question failed: ${e.message}", e)
            Result.failure(500, e.message ?: "AI 问答失败")
        }
    }

    /**
     * 获取已保存的分析结果
     */
    suspend fun getAnalysisResult(lectureId: String): Result<AiAnalysisResult?> = withContext(Dispatchers.IO) {
        try {
            val result = aiResultRepo.getLatestAnalysis(lectureId)
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(500, e.message ?: "获取分析结果失败")
        }
    }

    /**
     * 配置 API Key
     */
    suspend fun configureProvider(providerType: AiProviderType, apiKey: String): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                when (providerType) {
                    AiProviderType.OPEN_AI -> openAiProvider.configure(apiKey)
                    AiProviderType.CLAUDE -> claudeAiProvider.configure(apiKey)
                    AiProviderType.GEMINI -> geminiAiProvider.configure(apiKey)
                }
                android.util.Log.d(TAG, "API_KEY_CONFIGURED provider=${providerType.displayName}")
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(500, e.message ?: "配置失败")
            }
        }
    }
}