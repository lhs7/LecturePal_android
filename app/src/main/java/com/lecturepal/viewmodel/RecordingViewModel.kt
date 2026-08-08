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
import com.lecturepal.model.SlideRecord
import com.lecturepal.service.AudioRecorderService
import com.lecturepal.service.CameraCaptureService
import com.lecturepal.service.CameraCaptureService.CameraState as ServiceCameraState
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

    private var timerJob: Job? = null
    private var currentSessionId: String? = null
    private var lifecycleOwner: LifecycleOwner? = null

    override fun onCleared() {
        super.onCleared()
        timerJob?.cancel()
        viewModelScope.launch {
            cameraCaptureService.releaseCamera()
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

        viewModelScope.launch {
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

        // 先释放相机（安全：captureMutex 防止竞争）
        viewModelScope.launch {
            try {
                cameraCaptureService.releaseCamera()
            } catch (e: Exception) {
                android.util.Log.e("RecordingVM", "Release camera error: ${e.message}")
            }
            _cameraState.value = ServiceCameraState.CLOSED
        }

        // 停止录音前台服务，等待文件写入完成
        viewModelScope.launch {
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
        _uiState.value = UiState.Idle
        _elapsedTime.value = 0L
        _pptCount.value = 0
        _capturedSlides.value = emptyList()
        _audioFilePath.value = null
        _cameraState.value = ServiceCameraState.CLOSED
        _lastCapturedSlideUri.value = null
    }

    fun getCurrentSessionId(): String = currentSessionId ?: UUID.randomUUID().toString()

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