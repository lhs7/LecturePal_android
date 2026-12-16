package com.lecturepal.app.feature.ui.analysis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result as CoreResult
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AiAnalysisViewModel @Inject constructor(
    private val aiAnalysisUseCase: AiAnalysisUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _qaHistory = MutableStateFlow<List<AiQA>>(emptyList())
    val qaHistory: StateFlow<List<AiQA>> = _qaHistory.asStateFlow()

    private val _showApiKeyDialog = MutableStateFlow(false)
    val showApiKeyDialog: StateFlow<Boolean> = _showApiKeyDialog.asStateFlow()

    private val _providerType = MutableStateFlow(AiProviderType.OPEN_AI)
    val providerType: StateFlow<AiProviderType> = _providerType.asStateFlow()

    private val _testResult = MutableStateFlow<String?>(null)
    val testResult: StateFlow<String?> = _testResult.asStateFlow()

    private var currentLectureId: String? = null

    fun loadAnalysis(lectureId: String) {
        currentLectureId = lectureId
        _uiState.value = UiState.Loading
        viewModelScope.launch {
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
            _testResult.value = if (result.isSuccess) "连接成功" else "连接失败: ${result.message}"
        }
    }

    fun askQuestion(question: String) {
        val lectureId = currentLectureId ?: return
        if (question.isBlank()) return

        // 🔴 原先 else 分支把任何非 Success 状态（如重新分析期间的 Loading）直接清成
        // Idle，会丢掉已经加载好的 summary/keyPoints/keywords。这里只翻转 QA 加载标记，
        // 不破坏既有状态。
        _uiState.value = when (val current = _uiState.value) {
            is UiState.Success -> current.copy(isLoadingQA = true)
            else -> current
        }

        viewModelScope.launch {
            val result = aiAnalysisUseCase.askQuestion(lectureId, question)
            if (result.isSuccess && result.data != null) {
                _qaHistory.value = _qaHistory.value + result.data
            } else {
                _qaHistory.value = _qaHistory.value + AiQA(question = question, answer = "问答失败: ${result.message}")
            }
            _uiState.value = when (val current = _uiState.value) {
                is UiState.Success -> current.copy(isLoadingQA = false)
                else -> _uiState.value
            }
        }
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

    sealed class UiState {
        object Idle : UiState()
        object Loading : UiState()
        object NoData : UiState()
        object NotConfigured : UiState()
        data class Success(val result: AiAnalysisResult, val isLoadingQA: Boolean = false) : UiState()
        data class Error(val message: String) : UiState()
    }
}