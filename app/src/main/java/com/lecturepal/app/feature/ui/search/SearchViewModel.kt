package com.lecturepal.app.feature.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.usecase.LectureSearchResult
import com.lecturepal.app.domain.usecase.LectureSearchUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchUseCase: LectureSearchUseCase
) : ViewModel() {

    sealed class UiState {
        object Idle : UiState()
        data class Searching(val query: String) : UiState()
        data class Results(val result: LectureSearchResult) : UiState()
        data class Error(val message: String) : UiState()
    }

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState

    private var searchJob: Job? = null

    /**
     * 输入即搜，但延迟 250ms 合并连续击键。
     *
     * 不用 `debounce` 算子：它在这个 coroutines 版本仍标 `@FlowPreview`，
     * 而「取消上一个 job + delay」语义相同、没有 API 稳定性负担。
     */
    fun updateQuery(value: String) {
        _query.value = value
        searchJob?.cancel()

        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            _uiState.value = UiState.Idle
            return
        }

        _uiState.value = UiState.Searching(trimmed)
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(250)
            val result = searchUseCase.search(trimmed)
            if (result.isSuccess && result.data != null) {
                _uiState.value = UiState.Results(result.data)
            } else {
                _uiState.value = UiState.Error(result.message)
            }
        }
    }

    /** 从首页带着关键词进来时用；同一关键词不重复触发。 */
    fun setInitialQuery(value: String) {
        if (value.isNotBlank() && value != _query.value) {
            updateQuery(value)
        }
    }
}
