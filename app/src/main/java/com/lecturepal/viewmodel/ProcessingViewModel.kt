package com.lecturepal.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 处理页面 ViewModel
 * Phase 1: 模拟处理流程UI，后续接入实际服务
 */
@HiltViewModel
class ProcessingViewModel @Inject constructor() : ViewModel() {

    sealed class ProcessingState {
        object Idle : ProcessingState()
        object Processing : ProcessingState()
        data class Completed(val lectureId: String) : ProcessingState()
        data class Failed(val message: String) : ProcessingState()
    }

    private val _state = MutableStateFlow<ProcessingState>(ProcessingState.Idle)
    val state: StateFlow<ProcessingState> = _state.asStateFlow()

    private val _currentStepIndex = MutableStateFlow(0)
    val currentStepIndex: StateFlow<Int> = _currentStepIndex.asStateFlow()

    private val _progressText = MutableStateFlow("")
    val progressText: StateFlow<String> = _progressText.asStateFlow()

    private var processingJob: Job? = null

    /** 总处理步骤数 */
    private val totalSteps = 5

    fun startProcessing(lectureId: String) {
        if (_state.value == ProcessingState.Processing) return

        _state.value = ProcessingState.Processing
        _currentStepIndex.value = 0

        processingJob = viewModelScope.launch {
            val steps = listOf(
                "音频文件处理中..." to 1000L,
                "PPT图片透视矫正中..." to 1500L,
                "AI语音转文字，生成字幕中..." to 2000L,
                "AI生成讲座总结中..." to 1500L,
                "音视频合成生成回放视频中..." to 2000L
            )

            for (i in steps.indices) {
                _currentStepIndex.value = i
                _progressText.value = steps[i].first
                delay(steps[i].second)
            }

            _state.value = ProcessingState.Completed(lectureId)
        }
    }

    fun cancelProcessing() {
        processingJob?.cancel()
        _state.value = ProcessingState.Idle
        _currentStepIndex.value = 0
        _progressText.value = ""
    }

    override fun onCleared() {
        super.onCleared()
        processingJob?.cancel()
    }
}