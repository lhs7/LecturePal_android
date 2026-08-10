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

    private var currentLectureId: String? = null

    fun loadAnalysis(lectureId: String) {
        currentLectureId = lectureId
        _uiState.value = UiState.Loading
        viewModelScope.launch {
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
        viewModelScope.launch {
            val result = aiAnalysisUseCase.analyzeLecture(lectureId)
            if (result.isSuccess) {
                _uiState.value = UiState.Success(result.data!!)
            } else {
                _uiState.value = UiState.Error(result.message)
            }
        }
    }

    fun askQuestion(question: String) {
        val lectureId = currentLectureId ?: return
        if (question.isBlank()) return

        _uiState.value = when (val current = _uiState.value) {
            is UiState.Success -> current.copy(isLoadingQA = true)
            else -> UiState.Idle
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
            aiAnalysisUseCase.configureProvider(_providerType.value, apiKey)
            _showApiKeyDialog.value = false
        }
    }

    fun setProviderType(type: AiProviderType) {
        _providerType.value = type
    }

    sealed class UiState {
        object Idle : UiState()
        object Loading : UiState()
        object NoData : UiState()
        data class Success(val result: AiAnalysisResult, val isLoadingQA: Boolean = false) : UiState()
        data class Error(val message: String) : UiState()
    }
}