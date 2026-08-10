package com.lecturepal.app.feature.ui.record

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.usecase.CapturePptUseCase
import com.lecturepal.app.domain.usecase.LectureRecordUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class RecordViewModel @Inject constructor(
    private val lectureRecordUseCase: LectureRecordUseCase,
    private val capturePptUseCase: CapturePptUseCase,
    private val lectureProcessManager: com.lecturepal.app.data.manager.LectureProcessManager
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState

    private val _recordedDuration = MutableStateFlow(0L)
    val recordedDuration: StateFlow<Long> = _recordedDuration

    private val _imageCount = MutableStateFlow(0)
    val imageCount: StateFlow<Int> = _imageCount

    private var currentSession: LectureSession? = null

    // 追踪拍照任务，确保 stop 时先取消
    private var captureJob: kotlinx.coroutines.Job? = null

    override fun onCleared() {
        super.onCleared()
        captureJob?.cancel()
        viewModelScope.launch {
            try {
                capturePptUseCase.releaseCamera()
            } catch (e: kotlinx.coroutines.CancellationException) {
                android.util.Log.d("RecordViewModel", "Camera onCleared cancelled normally")
                throw e
            } catch (e: Exception) {
                android.util.Log.e("RecordViewModel", "Camera onCleared error", e)
            }
        }
    }

    sealed class UiState {
        object Idle : UiState()
        object Recording : UiState()
        object Processing : UiState()
        data class Completed(val session: LectureSession) : UiState()
        data class Failed(val message: String) : UiState()
        object PermissionDenied : UiState()
        object CameraReady : UiState()
    }

    fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        viewModelScope.launch(Dispatchers.Main) {
            try {
                capturePptUseCase.initializeCamera(lifecycleOwner, previewView)
                _uiState.value = UiState.CameraReady
            } catch (e: Exception) {
                _uiState.value = UiState.Failed("相机初始化失败: ${e.message}")
            }
        }
    }

    fun startRecording() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureRecordUseCase.startRecording()
            if (result.isSuccess && result.data != null) {
                _uiState.value = UiState.Recording
                currentSession = result.data

                withContext(Dispatchers.Main) {
                    updateDuration()
                }
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun onPermissionsDenied() {
        _uiState.value = UiState.PermissionDenied
    }

    fun captureImage() {
        captureJob?.cancel()
        captureJob = viewModelScope.launch {
            currentSession?.let {
                val result = capturePptUseCase.captureImage(it.lectureId)
                if (result.isSuccess) {
                    withContext(Dispatchers.Main) {
                        _imageCount.value += 1
                    }
                } else {
                    android.util.Log.e("RecordViewModel", "CAPTURE_FAILED: ${result.message}")
                }
            }
        }
    }

    fun stopRecording() {
        viewModelScope.launch {
            _uiState.value = UiState.Processing

            // 先取消拍照任务，防止 releaseCamera 后仍有拍照请求
            captureJob?.cancel()
            captureJob = null

            // 先释放相机（确保 Camera 资源及时释放）
            try {
                capturePptUseCase.releaseCamera()
            } catch (e: Exception) {
                android.util.Log.e("RecordViewModel", "Release camera failed: ${e.message}", e)
            }

            // 再停止录音
            val result = currentSession?.let { session ->
                lectureRecordUseCase.stopRecording(session.lectureId)
            }

            val completedSession = when {
                result?.isSuccess == true && result.data != null -> result.data
                currentSession != null -> currentSession
                else -> null
            }

            if (completedSession != null) {
                _uiState.value = UiState.Completed(completedSession)
                android.util.Log.d("RecordViewModel", "Recording completed, materials saved for: ${completedSession.lectureId}")
            } else {
                _uiState.value = UiState.Completed(
                    LectureSession(
                        lectureId = "",
                        title = "未命名讲座",
                        durationMs = _recordedDuration.value,
                        startTime = System.currentTimeMillis(),
                        endTime = System.currentTimeMillis(),
                        audioPath = "",
                        videoPath = null,
                        imageCount = _imageCount.value,
                        summaryText = null,
                        isCompleted = true,
                        isVideoGenerated = false,
                        processingStatus = "PROCESSING_NONE",
                        processingProgress = 0,
                        processingStage = "",
                        processingStageDetail = "",
                        lastError = "",
                        errorCode = 0,
                        createTime = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private suspend fun updateDuration() {
        while (lectureRecordUseCase.isRecording()) {
            _recordedDuration.value = lectureRecordUseCase.getCurrentRecordingOffsetUs() / 1000
            kotlinx.coroutines.delay(100)
        }
    }
}