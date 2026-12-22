package com.lecturepal.app.feature.ui.analysis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result as CoreResult
import com.lecturepal.app.data.local.QaHistoryStore
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.agent.AgentEvent
import com.lecturepal.app.domain.agent.AgentQaTurn
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.usecase.AgentQaUseCase
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AiAnalysisViewModel @Inject constructor(
    private val aiAnalysisUseCase: AiAnalysisUseCase,
    private val agentQaUseCase: AgentQaUseCase,
    private val scopedStorageDataSource: ScopedStorageDataSource,
    private val qaHistoryStore: QaHistoryStore
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _qaHistory = MutableStateFlow<List<AiQA>>(emptyList())
    val qaHistory: StateFlow<List<AiQA>> = _qaHistory.asStateFlow()

    /** Agent 正在执行的工具轨迹（运行中 → 完成 / 失败），回答落地后清空。 */
    private val _agentTrace = MutableStateFlow<List<AgentTraceRow>>(emptyList())
    val agentTrace: StateFlow<List<AgentTraceRow>> = _agentTrace.asStateFlow()

    /** 当前讲座（用于把引用时间戳换成视频跳转参数）。 */
    private val _session = MutableStateFlow<LectureSession?>(null)
    val session: StateFlow<LectureSession?> = _session.asStateFlow()

    /**
     * 引用 chip 实际要跳的地址（#52）：DB 路径的文件在就用它，不在就去相册反查。
     * 与 `PlaybackViewModel.resolveVideoSource` 同一套规则——两处不一致会出现
     * 「详情页能播、问答页引用点了报错」。
     */
    private var videoSource: String? = null

    private val _showApiKeyDialog = MutableStateFlow(false)
    val showApiKeyDialog: StateFlow<Boolean> = _showApiKeyDialog.asStateFlow()

    private val _providerType = MutableStateFlow(AiProviderType.implemented.first())
    val providerType: StateFlow<AiProviderType> = _providerType.asStateFlow()

    private val _testResult = MutableStateFlow<String?>(null)
    val testResult: StateFlow<String?> = _testResult.asStateFlow()

    private var currentLectureId: String? = null

    fun loadAnalysis(lectureId: String) {
        // 🔴 问答历史是「这节课」的上下文：换讲座必须清空内存再从磁盘读回来。
        // 多轮追问上线后，历史会作为上下文喂给模型——不清的话，同一 ViewModel 实例
        // 被复用时会把上一节课的问答当成这一节的证据（表现为「答案对，但引用的是别的课」）。
        val switched = lectureId != currentLectureId
        if (switched) {
            _qaHistory.value = emptyList()
            _agentTrace.value = emptyList()
        }
        currentLectureId = lectureId
        _uiState.value = UiState.Loading
        // 🔴 顶部的厂商胶囊默认是 OPEN_AI 枚举值，不刷新就会出现
        // 「实际用商汤分析、界面上写着 OpenAI」——用户会以为 Key 配错了。
        _providerType.value = aiAnalysisUseCase.getActiveProviderType()
        viewModelScope.launch {
            // 历史落在会话目录里（QaHistoryStore），退出详情页再回来还能接着问。
            if (switched) {
                _qaHistory.value = qaHistoryStore.load(lectureId).map {
                    AiQA(question = it.question, answer = it.answer)
                }
            }
            // 引用跳转需要视频路径：先拿到会话，再决定引用 chip 是否可点。
            val sessionResult = aiAnalysisUseCase.getSession(lectureId)
            if (sessionResult.isSuccess && sessionResult.data != null) {
                _session.value = sessionResult.data
                videoSource = resolveVideoSource(sessionResult.data)
            }

            if (!aiAnalysisUseCase.isAnyProviderConfigured()) {
                _uiState.value = UiState.NotConfigured
                return@launch
            }
            val result = aiAnalysisUseCase.getAnalysisResult(lectureId)
            if (result.isSuccess) {
                if (result.data != null) {
                    _uiState.value = UiState.Success(result.data)
                } else {
                    _uiState.value = UiState.NoData
                }
            } else {
                _uiState.value = UiState.Error(result.message)
            }
        }
    }

    fun startAnalysis(lectureId: String) {
        currentLectureId = lectureId
        _uiState.value = UiState.Loading
        _testResult.value = null
        viewModelScope.launch {
            val result = aiAnalysisUseCase.analyzeLecture(lectureId)
            // 🔴 不用 result.data!!：本项目的 Result 允许 isSuccess=true 而 data=null
            // （见 loadAnalysis 的判法），一旦 Provider 返回空摘要就是 NPE 崩溃。
            _uiState.value = when {
                result.isSuccess && result.data != null -> UiState.Success(result.data)
                result.isSuccess -> UiState.NoData
                else -> UiState.Error(result.message)
            }
        }
    }

    /**
     * 使用指定 Provider 重新分析（不重新录制，只用已有 Transcript）
     */
    fun reAnalyze(lectureId: String, providerType: AiProviderType) {
        currentLectureId = lectureId
        _uiState.value = UiState.Loading
        _testResult.value = null
        viewModelScope.launch {
            val result = aiAnalysisUseCase.analyzeWithProvider(lectureId, providerType)
            _uiState.value = when {
                result.isSuccess && result.data != null -> UiState.Success(result.data)
                result.isSuccess -> UiState.NoData
                else -> UiState.Error(result.message)
            }
        }
    }

    fun testConnection(providerType: AiProviderType) {
        _testResult.value = null
        viewModelScope.launch {
            val result = aiAnalysisUseCase.testConnection(providerType)
            // 前缀只在 UI 层加一次：UseCase 返回的是原因，避免出现
            // 「连接失败: 连接失败: ...」
            _testResult.value = if (result.isSuccess) "连接成功" else "连接失败：${result.message}"
        }
    }

    /**
     * 「问这节课」走 Agent 运行时：模型自己决定检索什么、读哪一段，
     * UI 实时展示工具轨迹（"正在检索字幕：秩"），最后把轨迹与引用一起落进气泡。
     *
     * 🔴 原先 else 分支把任何非 Success 状态（如重新分析期间的 Loading）直接清成
     * Idle，会丢掉已经加载好的 summary/keyPoints/keywords。这里只翻转 QA 加载标记，
     * 不破坏既有状态。
     */
    fun askQuestion(question: String) {
        val lectureId = currentLectureId ?: return
        if (question.isBlank()) return

        _uiState.value = when (val current = _uiState.value) {
            is UiState.Success -> current.copy(isLoadingQA = true)
            else -> current
        }
        _agentTrace.value = emptyList()

        // 多轮追问：把本场此前**成功**的问答带进去（失败气泡不带，那是噪音）。
        // 轮数与字符预算的裁剪在 AgentHistory.trim 里做，这里只管收集。
        val history = _qaHistory.value
            .filterNot { it.isError }
            .map { AgentQaTurn(it.question, it.answer) }

        viewModelScope.launch {
            val trace = mutableListOf<AgentTraceRow>()
            var settled = false

            // 🔴 collect 里抛出的异常（网络、JSON 解析）会直接冒泡出协程：
            // 不接住的话 isLoadingQA 永远是 true，问答页卡在转圈。
            try {
                agentQaUseCase.ask(lectureId, question, history).collect { event ->
                    when (event) {
                        is AgentEvent.ToolStarted -> {
                            trace += AgentTraceRow(event.summary, TraceStatus.RUNNING)
                            _agentTrace.value = trace.toList()
                        }
                        is AgentEvent.ToolFinished -> {
                            // 事件只带工具名，按「最后一个仍在运行的行」配对——
                            // 运行时是串行执行工具的，顺序天然对应。
                            val index = trace.indexOfLast { it.status == TraceStatus.RUNNING }
                            if (index >= 0) {
                                trace[index] = trace[index].copy(
                                    status = if (event.ok) TraceStatus.DONE else TraceStatus.FAILED
                                )
                                _agentTrace.value = trace.toList()
                            }
                        }
                        is AgentEvent.Completed -> {
                            settled = true
                            _qaHistory.value = _qaHistory.value + AiQA(
                                question = question,
                                answer = event.answer,
                                steps = event.steps,
                                citations = event.citations
                            )
                            // 只落盘成功的问答：失败气泡对下一次提问是噪音。
                            qaHistoryStore.append(lectureId, question, event.answer)
                        }
                        is AgentEvent.Failed -> {
                            settled = true
                            _qaHistory.value = _qaHistory.value +
                                AiQA(question = question, answer = "问答失败: ${event.message}", isError = true)
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                settled = true
                _qaHistory.value = _qaHistory.value +
                    AiQA(question = question, answer = "问答失败: ${e.message ?: "网络异常"}", isError = true)
            } finally {
                if (!settled) {
                    // 流被取消/异常结束时不给用户留一个空气泡。
                    _qaHistory.value = _qaHistory.value +
                        AiQA(question = question, answer = "问答失败: 连接中断，请重试", isError = true)
                }
                _agentTrace.value = emptyList()
                _uiState.value = when (val current = _uiState.value) {
                    is UiState.Success -> current.copy(isLoadingQA = false)
                    else -> _uiState.value
                }
            }
        }
    }

    /**
     * 清空本场问答：内存与磁盘一起清。
     *
     * 历史会作为上下文喂给模型，留着旧话题会让追问越问越偏；用户也需要一个
     * 「重新开始问」的出口（聊天类界面都有）。
     */
    fun clearQaHistory() {
        val lectureId = currentLectureId ?: return
        _qaHistory.value = emptyList()
        _agentTrace.value = emptyList()
        viewModelScope.launch { qaHistoryStore.clear(lectureId) }
    }

    fun selectTab(index: Int) {
        _selectedTab.value = index
    }

    fun showApiKeyDialog() {
        _showApiKeyDialog.value = true
    }

    fun dismissApiKeyDialog() {
        _showApiKeyDialog.value = false
    }

    fun configureApiKey(apiKey: String) {
        viewModelScope.launch {
            val result = aiAnalysisUseCase.configureProvider(_providerType.value, apiKey)
            _showApiKeyDialog.value = false
            // 🔴 保存后必须重算 uiState。此前只写 key + 关弹窗，而 AiAnalysisScreen 的
            // LaunchedEffect(lectureId) 不会重跑 → 页面仍是「请先配置」，唯一按钮又是
            // 「去配置」→ 反复配也出不来，只能返回首页再进。
            if (!result.isSuccess) {
                _testResult.value = "保存失败: ${result.message}"
                return@launch
            }
            val lectureId = currentLectureId
            if (lectureId != null) {
                loadAnalysis(lectureId)
            } else if (_uiState.value is UiState.NotConfigured &&
                aiAnalysisUseCase.isAnyProviderConfigured()
            ) {
                _uiState.value = UiState.Idle
            }
        }
    }

    fun setProviderType(type: AiProviderType) {
        _providerType.value = type
    }

    fun clearTestResult() {
        _testResult.value = null
    }

    /**
     * 引用跳转目标：`(视频路径, 字幕路径)`。没有视频的会话返回 null，
     * 此时引用 chip 只展示时间、不可点击（与字幕行的降级规则一致）。
     */
    fun videoTarget(): Pair<String, String?>? {
        // 🔴 用解析后的 videoSource，不用 session.videoPath：私有目录被清空后
        // 后者仍是非空字符串，点下去必然停在「视频文件无效」。
        val path = videoSource?.takeIf { it.isNotBlank() } ?: return null
        return path to _session.value?.subtitleVttPath?.takeIf { it.isNotBlank() }
    }

    /**
     * 与 `PlaybackViewModel` 同一套规则：内部文件在就用它，不在就退到相册副本（#52）。
     * 相册里没有这场讲座的视频时返回 null，引用 chip 只展示时间、不可点。
     */
    private suspend fun resolveVideoSource(session: LectureSession): String? {
        val path = session.videoPath?.takeIf { it.isNotBlank() }
        if (path != null) {
            val file = java.io.File(path)
            if (file.exists() && file.length() > 0L) return path
        }
        return scopedStorageDataSource.findAlbumVideoUri(session.lectureId)?.toString()
    }

    sealed class UiState {
        object Idle : UiState()
        object Loading : UiState()
        object NoData : UiState()
        object NotConfigured : UiState()
        data class Success(val result: AiAnalysisResult, val isLoadingQA: Boolean = false) : UiState()
        data class Error(val message: String) : UiState()
    }
}

/** Agent 工具轨迹的一行（UI 展示用，不进数据库）。 */
data class AgentTraceRow(val text: String, val status: TraceStatus)

enum class TraceStatus { RUNNING, DONE, FAILED }