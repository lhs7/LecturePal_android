package com.lecturepal.viewmodel

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.camera.view.PreviewView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.lecturepal.model.SlideRecord
import com.lecturepal.service.AudioRecorderService
import com.lecturepal.service.CameraCaptureService
import com.lecturepal.service.CameraCaptureService.CameraState as ServiceCameraState
import com.lecturepal.worker.LectureProcessingWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * 录制页面 ViewModel
 *
 * 协调音频录制（AudioRecorderService）和 PPT 拍摄（CameraCaptureService）。
 * 录音通过 Android Foreground Service 实现后台稳定运行。
 * 拍摄通过 CameraX 实现，不中断录音。
 *
 * 文件保存：
 * - 音频：MediaStore → Music/LecturePal/LecturePal_audio_xxx.m4a
 * - 图片：MediaStore → Pictures/LecturePal/slide_xxx.jpg
 * - 路径存储类型：content URI 字符串
 */
@HiltViewModel
class RecordingViewModel @Inject constructor(
    private val application: Application,
    private val cameraCaptureService: CameraCaptureService
) : AndroidViewModel(application) {

    sealed class UiState {
        object Idle : UiState()
        object Recording : UiState()
        object Paused : UiState()
        object Processing : UiState()
        object Completed : UiState()
        data class Failed(val message: String) : UiState()
    }

    /**
     * 相机状态（映射自 CameraCaptureService.CameraState）
     */
    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _elapsedTime = MutableStateFlow(0L)
    val elapsedTime: StateFlow<Long> = _elapsedTime.asStateFlow()

    private val _pptCount = MutableStateFlow(0)
    val pptCount: StateFlow<Int> = _pptCount.asStateFlow()

    private val _capturedSlides = MutableStateFlow<List<SlideRecord>>(emptyList())
    val capturedSlides: StateFlow<List<SlideRecord>> = _capturedSlides.asStateFlow()

    private val _audioFilePath = MutableStateFlow<String?>(null)
    val audioFilePath: StateFlow<String?> = _audioFilePath.asStateFlow()

    private val _cameraState = MutableStateFlow(ServiceCameraState.CLOSED)
    val cameraState: StateFlow<ServiceCameraState> = _cameraState.asStateFlow()

    /**
     * 最近一次拍摄的图片 URI，用于 UI 展示缩略图反馈
     */
    private val _lastCapturedSlideUri = MutableStateFlow<String?>(null)
    val lastCapturedSlideUri: StateFlow<String?> = _lastCapturedSlideUri.asStateFlow()

    /**
     * 拍照失败计数器，每次递增。UI 可观察此值变化来重置拍照按钮状态。
     * 使用 Long 计数器而非 Boolean，确保 Compose 重组能正确触发。
     */
    private val _captureErrorCount = MutableStateFlow(0L)
    val captureErrorCount: StateFlow<Long> = _captureErrorCount.asStateFlow()

    /**
     * 拍照失败的错误消息，UI 可显示给用户（如 Toast/Snackbar）。
     * 成功拍照或开始新拍照时清除。
     */
    private val _captureErrorMessage = MutableStateFlow<String?>(null)
    val captureErrorMessage: StateFlow<String?> = _captureErrorMessage.asStateFlow()

    // 视频录制模式
    private val _isVideoMode = MutableStateFlow(false)
    val isVideoMode: StateFlow<Boolean> = _isVideoMode.asStateFlow()

    private val _videoUri = MutableStateFlow<String?>(null)
    val videoUri: StateFlow<String?> = _videoUri.asStateFlow()

    private val _isVideoRecording = MutableStateFlow(false)
    val isVideoRecording: StateFlow<Boolean> = _isVideoRecording.asStateFlow()

    private var timerJob: Job? = null
    private var captureJob: Job? = null
    private var currentSessionId: String? = null
    private var lifecycleOwner: LifecycleOwner? = null

    /**
     * 清理资源（页面退出时调用）
     * 释放相机、取消所有任务，确保页面退出后 Camera 不再运行
     */
    fun cleanup() {
        timerJob?.cancel()
        captureJob?.cancel()
        captureJob = null
        viewModelScope.launch {
            try {
                cameraCaptureService.releaseCamera()
            } catch (e: kotlinx.coroutines.CancellationException) {
                android.util.Log.d("RecordingVM", "Camera cleanup cancelled normally")
                throw e
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "Cleanup camera error", e)
            }
            _cameraState.value = ServiceCameraState.CLOSED
        }
    }

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        captureJob?.cancel()
        viewModelScope.launch {
            try {
                cameraCaptureService.releaseCamera()
            } catch (e: kotlinx.coroutines.CancellationException) {
                android.util.Log.d("RecordingVM", "Camera onCleared cancelled normally")
                throw e
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "Camera onCleared error", e)
            }
        }
    }

    // =========================================================================
    // 公开 API
    // =========================================================================

    /**
     * 开始录音 + 初始化相机
     */
    fun startRecording() {
        currentSessionId = UUID.randomUUID().toString()
        _elapsedTime.value = 0L
        _pptCount.value = 0
        _capturedSlides.value = emptyList()
        _lastCapturedSlideUri.value = null
        _captureErrorMessage.value = null
        _uiState.value = UiState.Recording
        _audioFilePath.value = null

        // 启动录音前台服务（不再传递 outputDir）
        val intent = AudioRecorderService.startIntent(
            application, currentSessionId!!
        )
        application.startForegroundService(intent)

        // 启动计时器
        startTimer()
    }

    /**
     * 初始化相机预览
     */
    fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        this.lifecycleOwner = lifecycleOwner
        viewModelScope.launch {
            try {
                cameraCaptureService.initializeCamera(lifecycleOwner, previewView)
                // 观察服务端相机状态
                viewModelScope.launch {
                    cameraCaptureService.cameraState.collect { state ->
                        _cameraState.value = state
                    }
                }
            } catch (e: Exception) {
                _cameraState.value = ServiceCameraState.ERROR
                android.util.Log.e("RecordingVM", "Camera init failed: ${e.message}")
            }
        }
    }

    /**
     * 拍摄 PPT 照片
     *
     * 拍摄同时记录当前录音时间戳，生成 SlideRecord。
     * 拍摄过程不会中断录音。
     */
    fun capturePpt() {
        if (_uiState.value != UiState.Recording) return
        if (_cameraState.value != ServiceCameraState.OPENED) {
            android.util.Log.w("RecordingVM", "Camera not ready (state=${_cameraState.value}), ignoring capture")
            return
        }

        // 清除上次错误消息
        _captureErrorMessage.value = null

        captureJob?.cancel()
        captureJob = viewModelScope.launch {
            try {
                val sessionId = currentSessionId ?: return@launch

                // 拍摄照片（返回 content URI 字符串）
                val imageUri = cameraCaptureService.capturePhoto(sessionId)

                // 记录当前录音时间戳（使用已过时间）
                val audioTimestamp = _elapsedTime.value

                // 创建 SlideRecord（imagePath 存储 content URI）
                val slideRecord = cameraCaptureService.createSlideRecord(
                    lectureId = sessionId,
                    imagePath = imageUri,
                    audioTimestamp = audioTimestamp
                )

                // 更新状态
                _capturedSlides.value = _capturedSlides.value + slideRecord
                _pptCount.value += 1
                // 设置最近一张拍摄图片 URI，用于 UI 缩略图反馈
                _lastCapturedSlideUri.value = imageUri

                android.util.Log.d("RecordingVM", "PPT captured: ${slideRecord.imagePath} @ ${audioTimestamp}ms, total=${_pptCount.value}")
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "PPT capture failed: ${e.message}", e)
                // 通知 UI 拍照失败，以便重置 isCapturing 状态
                _captureErrorCount.value = _captureErrorCount.value + 1
                // 设置用户可读的错误消息（不显示内部异常详情）
                _captureErrorMessage.value = "拍照失败，请重试"
            }
        }
    }

    /**
     * 暂停录音
     */
    fun pauseRecording() {
        if (_uiState.value != UiState.Recording) return
        _uiState.value = UiState.Paused
        timerJob?.cancel()

        application.startService(
            AudioRecorderService.pauseIntent(application)
        )
    }

    /**
     * 恢复录音
     */
    fun resumeRecording() {
        if (_uiState.value != UiState.Paused) return
        _uiState.value = UiState.Recording

        application.startService(
            AudioRecorderService.resumeIntent(application)
        )

        startTimer()
    }

    /**
     * 停止录音 + 释放相机
     *
     * 等待录音服务真正完成文件写入后才更新状态为 Completed。
     * 只有文件写入成功（MediaStore IS_PENDING = 0），才设置 _audioFilePath。
     */
    fun stopRecording() {
        timerJob?.cancel()
        _uiState.value = UiState.Processing  // 改为 Processing 状态，等待实际完成

        // 先取消正在进行的拍照任务，防止释放相机后仍有拍照请求
        captureJob?.cancel()
        captureJob = null

        // 在一个协程中顺序执行：释放相机 → 停止录音
        // 必须保证：先停止拍照 → 再释放相机 → 再停止录音，否则会出现
        // "Camera is not active" 异常
        viewModelScope.launch {
            // 第一步：释放相机
            try {
                cameraCaptureService.releaseCamera()
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "Release camera error: ${e.message}")
            }
            _cameraState.value = ServiceCameraState.CLOSED

            // 第二步：停止录音前台服务，等待文件写入完成
            try {
                application.startService(
                    AudioRecorderService.stopIntent(application)
                )

                // 等待服务完成文件写入（最多等 5 秒）
                var waitCount = 0
                val audioUri = AudioRecorderService.lastRecordingPath
                while (waitCount < 50) {
                    if (audioUri.isNotEmpty() && AudioRecorderService.isRecordingReady) {
                        break
                    }
                    delay(100)
                    waitCount++
                }

                if (audioUri.isNotEmpty() && AudioRecorderService.isRecordingReady) {
                    _audioFilePath.value = audioUri
                    android.util.Log.d("RecordingVM", "Audio file saved: $audioUri (content URI)")
                    _uiState.value = UiState.Completed
                } else {
                    android.util.Log.e("RecordingVM", "Audio file not found or not ready: $audioUri")
                    _uiState.value = UiState.Failed("录音文件保存失败，请重试")
                }
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "Stop recording error: ${e.message}", e)
                _uiState.value = UiState.Failed("录制停止失败: ${e.message}")
            }
        }
    }

    fun resetState() {
        timerJob?.cancel()
        captureJob?.cancel()
        _uiState.value = UiState.Idle
        _elapsedTime.value = 0L
        _pptCount.value = 0
        _capturedSlides.value = emptyList()
        _audioFilePath.value = null
        _cameraState.value = ServiceCameraState.CLOSED
        _lastCapturedSlideUri.value = null
        _captureErrorMessage.value = null
        _captureErrorCount.value = 0L
        _isVideoMode.value = false
        _videoUri.value = null
        _isVideoRecording.value = false
    }

    fun getCurrentSessionId(): String = currentSessionId ?: UUID.randomUUID().toString()

    // =========================================================================
    // 视频录制
    // =========================================================================

    /**
     * 切换视频录制模式 / 音频+PPT 模式
     */
    fun toggleVideoMode() {
        _isVideoMode.value = !_isVideoMode.value
        android.util.Log.d("RecordingVM", "VIDEO_MODE_TOGGLED: ${_isVideoMode.value}")
    }

    /**
     * 开始视频录制
     */
    fun startVideoRecording() {
        if (_uiState.value != UiState.Idle) return

        currentSessionId = UUID.randomUUID().toString()
        _elapsedTime.value = 0L
        _videoUri.value = null
        _uiState.value = UiState.Recording
        _isVideoRecording.value = true

        viewModelScope.launch {
            try {
                cameraCaptureService.startVideoRecording(currentSessionId!!)
                android.util.Log.d("RecordingVM", "VIDEO_STARTED session=$currentSessionId")
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "VIDEO_START_FAILED: ${e.message}", e)
                _isVideoRecording.value = false
                _uiState.value = UiState.Failed("视频录制启动失败: ${e.message}")
            }
        }
        startTimer()
    }

    /**
     * 停止视频录制 + 提交后台处理
     */
    fun stopVideoRecording() {
        if (_uiState.value != UiState.Recording || !_isVideoRecording.value) return

        timerJob?.cancel()
        _uiState.value = UiState.Processing

        viewModelScope.launch {
            try {
                // 1. 停止视频录制
                val uri = cameraCaptureService.stopVideoRecording()
                _videoUri.value = uri
                _isVideoRecording.value = false

                android.util.Log.d("RecordingVM", "VIDEO_STOPPED uri=$uri")

                // 2. 释放相机
                try {
                    cameraCaptureService.releaseCamera()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("RecordingVM", "Release camera after video: ${e.message}")
                }
                _cameraState.value = ServiceCameraState.CLOSED

                // 3. 提交后台处理 Worker
                if (uri != null && currentSessionId != null) {
                    enqueueProcessingWorker(currentSessionId!!, uri)
                }

                _uiState.value = UiState.Completed
                android.util.Log.d("RecordingVM", "VIDEO_COMPLETED session=$currentSessionId uri=$uri")

            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "VIDEO_STOP_FAILED: ${e.message}", e)
                _uiState.value = UiState.Failed("视频录制停止失败: ${e.message}")
            }
        }
    }

    /**
     * 提交 LectureProcessingWorker 到后台处理队列
     *
     * 流程: videoUri → extract audio → ASR → subtitle → AI summary → 保存数据库
     */
    private fun enqueueProcessingWorker(lectureId: String, videoUri: String) {
        val inputData = workDataOf(
            LectureProcessingWorker.KEY_LECTURE_ID to lectureId,
            LectureProcessingWorker.KEY_VIDEO_URI to videoUri
        )

        val processingRequest = OneTimeWorkRequestBuilder<LectureProcessingWorker>()
            .setInputData(inputData)
            .build()

        WorkManager.getInstance(application)
            .enqueueUniqueWork(
                "lecture_processing_$lectureId",
                ExistingWorkPolicy.REPLACE,
                processingRequest
            )

        android.util.Log.d("RecordingVM", "WORKER_ENQUEUED lectureId=$lectureId videoUri=$videoUri")
    }

    // =========================================================================
    // 内部方法
    // =========================================================================

    private fun startTimer() {
        timerJob?.cancel()
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000)
                _elapsedTime.value += 1000
            }
        }
    }
}