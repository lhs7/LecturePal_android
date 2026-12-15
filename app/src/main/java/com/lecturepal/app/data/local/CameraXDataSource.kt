package com.lecturepal.app.data.local

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Size
import androidx.annotation.RequiresApi
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.lecturepal.app.core.LogTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * 统一 CameraController（LectureCameraController）
 *
 * 只允许本类负责：bind / capture / record / stop / release
 * 外部不得直接调用 cameraProvider.bindToLifecycle() / imageCapture.takePicture() / cameraProvider.unbindAll()
 *
 * 所有 start/stop/release 操作均为幂等。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class CameraXDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recorder: Recorder? = null
    private var activeRecording: Recording? = null
    private var currentVideoPath: String = ""
    private var cameraExecutor: ExecutorService? = null
    private var preview: Preview? = null
    private var currentPreviewView: PreviewView? = null
    private val captureMutex = Mutex()
    // 拍照状态机：IDLE → CAPTURE_REQUESTED → CAPTURE_IN_PROGRESS → SUCCESS/FAILED → IDLE
    private val captureInProgress = AtomicBoolean(false)
    private val stopRequested = AtomicBoolean(false)
    private var isReleased = false
    private var isReleasing = false
    private var videoRecordingError: VideoRecordEvent.Finalize? = null
    private var videoRecordingSucceeded: Boolean = false
    private var finalizeDeferred: CompletableDeferred<VideoRecordEvent.Finalize>? = null
    // Session generation：防止旧 session 的 callback 污染新 session
    private var cameraGeneration: Int = 0

    private val _cameraState = MutableStateFlow(CameraState.IDLE)
    val cameraState: StateFlow<CameraState> = _cameraState

    enum class CameraState {
        IDLE, BINDING, READY, CAPTURING, RECORDING, STOPPING, RELEASED, ERROR
    }

    // 拍照子状态
    enum class CaptureSubState {
        IDLE, CAPTURE_REQUESTED, CAPTURE_IN_PROGRESS, CAPTURE_SUCCESS, CAPTURE_FAILED
    }
    private var captureSubState = CaptureSubState.IDLE

    companion object {
        private const val TAG = "LecturePal_Camera"
        private const val VIDEO_TARGET_WIDTH = 1280
        private const val VIDEO_TARGET_HEIGHT = 720
        private const val MIN_MP4_FILE_SIZE = 1024L
    }

    // ---- 幂等初始化 ----

    fun setGeneration(generation: Int) {
        cameraGeneration = generation
        LogTrack.i("LIFECYCLE", "CAMERA_GENERATION", "generation=$generation")
    }

    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        if (_cameraState.value == CameraState.READY || _cameraState.value == CameraState.RECORDING) {
            return // 幂等：已初始化
        }
        withContext(Dispatchers.Main) {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED
            ) {
                _cameraState.value = CameraState.ERROR
                throw SecurityException("Camera permission not granted")
            }

            _cameraState.value = CameraState.BINDING
            cameraExecutor = Executors.newSingleThreadExecutor()
            currentPreviewView = previewView

            val provider = withContext(Dispatchers.IO) {
                ProcessCameraProvider.getInstance(context).get()
            }
            cameraProvider = provider

            preview = Preview.Builder().build()
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetResolution(Size(VIDEO_TARGET_WIDTH, VIDEO_TARGET_HEIGHT))
                .setTargetRotation(context.resources.configuration.orientation)
                .build()

            val qualitySelector = QualitySelector.from(Quality.HD)
            recorder = Recorder.Builder().setQualitySelector(qualitySelector).build()
            videoCapture = VideoCapture.withOutput(recorder!!)

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageCapture, videoCapture)
                preview?.setSurfaceProvider(previewView.surfaceProvider)
                _cameraState.value = CameraState.READY
                isReleased = false
                isReleasing = false
                captureInProgress.set(false)
                captureSubState = CaptureSubState.IDLE
                stopRequested.set(false)
                videoRecordingError = null
                videoRecordingSucceeded = false
            } catch (e: Exception) {
                _cameraState.value = CameraState.ERROR
                throw e
            }
        }
    }

    suspend fun rebindPreviewSurface() {
        withContext(Dispatchers.Main) {
            val pv = currentPreviewView
            if (pv != null && preview != null) {
                preview?.setSurfaceProvider(pv.surfaceProvider)
            }
        }
    }

    // ---- 拍照 (幂等保护 + 状态机) ----

    private fun logCaptureState(lectureId: String, oldState: CaptureSubState, newState: CaptureSubState, reason: String = "") {
        LogTrack.lectureCapture(lectureId, "CAPTURE_STATE", "camera",
            "old=$oldState new=$newState reason=$reason")
    }

    suspend fun captureImage(lectureId: String): String {
        return withContext(Dispatchers.IO) {
            // 业务层守卫：防止重复调用 ImageCapture.takePicture()
            if (!captureInProgress.compareAndSet(false, true)) {
                logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                    "CAPTURE_ALREADY_IN_PROGRESS cameraState=${_cameraState.value}")
                throw IllegalStateException("CAPTURE_ALREADY_IN_PROGRESS")
            }
            logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_REQUESTED, "capture requested")
            captureSubState = CaptureSubState.CAPTURE_REQUESTED

            try {
                captureMutex.withLock {
                    if (isReleasing || _cameraState.value == CameraState.RELEASED || _cameraState.value == CameraState.STOPPING) {
                        throw IllegalStateException("Camera is releasing/released, cannot capture")
                    }

                    var waitAttempts = 0
                    while (_cameraState.value != CameraState.READY && _cameraState.value != CameraState.RECORDING && waitAttempts < 50) {
                        if (isReleasing || _cameraState.value == CameraState.ERROR || _cameraState.value == CameraState.RELEASED || _cameraState.value == CameraState.STOPPING) {
                            throw IllegalStateException("Camera in unrecoverable state: ${_cameraState.value}")
                        }
                        kotlinx.coroutines.delay(100)
                        waitAttempts++
                    }
                    if (isReleasing) throw IllegalStateException("Camera started releasing during wait")

                    if (imageCapture == null) throw IllegalStateException("ImageCapture is null")

                    logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_IN_PROGRESS, "takePicture called")
                    captureSubState = CaptureSubState.CAPTURE_IN_PROGRESS
                    _cameraState.value = CameraState.CAPTURING
                    val imageFile = scopedStorageDataSource.createImageFile(lectureId)
                    val outputFileOptions = ImageCapture.OutputFileOptions.Builder(imageFile).build()
                    val gen = cameraGeneration

                    return@withContext suspendCancellableCoroutine { continuation ->
                        continuation.invokeOnCancellation {
                            // 协程取消时确保释放所有状态
                            captureInProgress.set(false)
                            _cameraState.value = CameraState.READY
                            captureSubState = CaptureSubState.IDLE
                            LogTrack.lectureCapture(lectureId, "CAPTURE_STATE", "camera",
                                "old=$captureSubState new=IDLE reason=coroutine_cancelled")
                        }
                        // 🔴 executor 为 null（相机未初始化）时直接失败，不要
                        // 用 ?: 临时 newSingleThreadExecutor()——那个实例无人持有、
                        // 永不 shutdown，泄漏线程（#25）。
                        val executor = cameraExecutor
                        if (executor == null) {
                            _cameraState.value = CameraState.READY
                            captureInProgress.set(false)
                            logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                                "cameraExecutor is null (camera not initialized)")
                            captureSubState = CaptureSubState.CAPTURE_FAILED
                            continuation.resumeWith(Result.failure(IllegalStateException("相机未初始化，无法抓拍")))
                            return@suspendCancellableCoroutine
                        }
                        val result = imageCapture?.takePicture(outputFileOptions, executor,
                            object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                    if (!continuation.isActive) return
                                    // Stale callback 保护
                                    if (cameraGeneration != gen) {
                                        LogTrack.lectureCapture(lectureId, "STALE_CALLBACK_IGNORED", "camera",
                                            "callbackGeneration=$gen currentGeneration=$cameraGeneration type=ImageCapture.onImageSaved")
                                        return
                                    }
                                    _cameraState.value = CameraState.READY
                                    captureInProgress.set(false)
                                    logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_SUCCESS, "image saved")
                                    captureSubState = CaptureSubState.CAPTURE_SUCCESS
                                    continuation.resumeWith(Result.success(imageFile.absolutePath))
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    if (!continuation.isActive) return
                                    // Stale callback 保护
                                    if (cameraGeneration != gen) {
                                        LogTrack.lectureCapture(lectureId, "STALE_CALLBACK_IGNORED", "camera",
                                            "callbackGeneration=$gen currentGeneration=$cameraGeneration type=ImageCapture.onError")
                                        return
                                    }
                                    _cameraState.value = CameraState.READY
                                    captureInProgress.set(false)
                                    logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                                        "error=${exception.message}")
                                    captureSubState = CaptureSubState.CAPTURE_FAILED
                                    continuation.resumeWith(Result.failure(exception))
                                }
                            }
                        )
                        if (result == null) {
                            _cameraState.value = CameraState.READY
                            captureInProgress.set(false)
                            logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                                "takePicture returned null")
                            captureSubState = CaptureSubState.CAPTURE_FAILED
                            continuation.resumeWith(Result.failure(IllegalStateException("ImageCapture is null")))
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                captureInProgress.set(false)
                _cameraState.value = CameraState.READY
                logCaptureState(lectureId, captureSubState, CaptureSubState.IDLE,
                    "reason=cancelled")
                captureSubState = CaptureSubState.IDLE
                throw e
            } catch (e: Exception) {
                captureInProgress.set(false)
                _cameraState.value = CameraState.READY
                logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                    "exception=${e.message}")
                captureSubState = CaptureSubState.CAPTURE_FAILED
                throw e
            }
        }
    }

    // ---- 视频录制 (幂等保护) ----

    suspend fun startVideoRecording(lectureId: String) {
        if (activeRecording != null) return // 幂等：已在录制
        withContext(Dispatchers.Main) {
            val r = recorder ?: return@withContext
            try {
                val videoFilePath = scopedStorageDataSource.createVideoFile(lectureId)
                val videoFile = File(videoFilePath)
                // 确保父目录存在
                videoFile.parentFile?.mkdirs()
                val outputOptions = FileOutputOptions.Builder(videoFile).build()
                currentVideoPath = videoFilePath
                videoRecordingError = null
                videoRecordingSucceeded = false
                finalizeDeferred = CompletableDeferred()
                _cameraState.value = CameraState.RECORDING
                val gen = cameraGeneration
                LogTrack.lectureI(lectureId, "VIDEO_START_REQUESTED", "path=$videoFilePath generation=$gen")
                LogTrack.lectureI(lectureId, "VIDEO_START", "path=$videoFilePath")

                val recording = r.prepareRecording(context, outputOptions)
                    .withAudioEnabled()
                    .start(ContextCompat.getMainExecutor(context)) { event ->
                        // Stale callback 保护
                        if (cameraGeneration != gen) {
                            LogTrack.lectureI(lectureId, "STALE_CALLBACK_IGNORED",
                                "callbackGeneration=$gen currentGeneration=$cameraGeneration type=VideoRecordEvent")

                            return@start
                        }
                        when (event) {
                            is VideoRecordEvent.Start -> {
                                LogTrack.lectureI(lectureId, "VIDEO_STARTED",
                                    "path=$videoFilePath")
                            }
                            is VideoRecordEvent.Finalize -> {
                                LogTrack.lectureI(lectureId, "VIDEO_FINALIZE_RECEIVED",
                                    "path=$videoFilePath")
                                val error = event.getError()
                                videoRecordingSucceeded = (error == VideoRecordEvent.Finalize.ERROR_NONE)
                                if (!videoRecordingSucceeded) {
                                    videoRecordingError = event
                                    LogTrack.lectureE(lectureId, "VIDEO_FINALIZE_ERROR",
                                        "error=${event.getError()} cause=${event.getCause()?.message} path=$videoFilePath")
                                } else {
                                    LogTrack.lectureI(lectureId, "VIDEO_FINALIZE_SUCCESS",
                                        "path=$videoFilePath")
                                }
                                _cameraState.value = CameraState.READY
                                finalizeDeferred?.complete(event)
                            }
                            is VideoRecordEvent.Status -> { }
                            else -> { }
                        }
                    }
                activeRecording = recording
            } catch (e: Exception) {
                LogTrack.lectureE(lectureId, "VIDEO_START_FAILED", e.message ?: "", e)
                _cameraState.value = CameraState.READY
                finalizeDeferred?.completeExceptionally(e)
            }
        }
    }

    suspend fun stopVideoRecording(): String {
        if (activeRecording == null) {
            LogTrack.i("VIDEO_STOP_REQUESTED already stopped — activeRecording is null")
            return ""
        }
        if (!stopRequested.compareAndSet(false, true)) {
            LogTrack.w("VIDEO_STOP_REQUESTED already in progress — ignoring duplicate")
            return ""
        }
        val deferred = finalizeDeferred ?: return ""
        return withContext(Dispatchers.IO) {
            try {
                _cameraState.value = CameraState.STOPPING
                val path = currentVideoPath
                LogTrack.i("VIDEO_STOP_REQUESTED path=$path")

                // 调用 stop() 触发 Finalize 回调
                activeRecording?.stop()
                // 不立即置空 activeRecording — Finalize 回调中会完成 deferred

                // 等待 Finalize 完成（最多 15 秒超时）
                val finalizeEvent = withTimeout(15_000L) {
                    deferred.await()
                }
                activeRecording = null
                finalizeDeferred = null

                val error = finalizeEvent.getError()
                val cause = finalizeEvent.getCause()
                LogTrack.i("VIDEO_FINALIZE_COMPLETED error=$error cause=${cause?.message} path=$path")

                videoRecordingError = if (error != VideoRecordEvent.Finalize.ERROR_NONE) finalizeEvent else null
                videoRecordingSucceeded = (error == VideoRecordEvent.Finalize.ERROR_NONE)
                currentVideoPath = ""
                path
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                LogTrack.e("VIDEO_FINALIZE_TIMEOUT path=$currentVideoPath")
                activeRecording = null
                finalizeDeferred = null
                videoRecordingSucceeded = false
                _cameraState.value = CameraState.READY
                val path = currentVideoPath
                currentVideoPath = ""
                path
            } catch (e: Exception) {
                LogTrack.e("VIDEO_STOP_FAILED", e)
                activeRecording = null
                finalizeDeferred = null
                videoRecordingSucceeded = false
                _cameraState.value = CameraState.READY
                ""
            }
        }
    }

    // ---- 完整性验证 (增强版) ----

    /**
     * 增强 MP4 完整性检查
     *
     * 使用 MediaMetadataRetriever + MediaExtractor 双重验证：
     *   - 文件存在且大小合理
     *   - 可被 MediaMetadataRetriever 打开
     *   - 存在 video track
     *   - duration > 0
     *   - width > 0, height > 0
     * 失败时记录完整 diagnostics
     */
    suspend fun checkMp4Integrity(filePath: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val file = File(filePath)
                if (!file.exists()) {
                    LogTrack.e("MP4_INTEGRITY: file not found: $filePath")
                    return@withContext false
                }
                val fileSize = file.length()
                if (fileSize < MIN_MP4_FILE_SIZE) {
                    LogTrack.e("MP4_INTEGRITY: file too small: size=$fileSize min=$MIN_MP4_FILE_SIZE path=$filePath")
                    return@withContext false
                }

                // MediaMetadataRetriever 验证
                val retriever = MediaMetadataRetriever()
                var duration = 0L
                var hasVideo = false
                var width = 0
                var height = 0
                var retrieverOk = false
                try {
                    retriever.setDataSource(filePath)
                    retrieverOk = true
                    val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    duration = durationStr?.toLongOrNull() ?: 0L
                    hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                    width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                } catch (e: Exception) {
                    LogTrack.e("MP4_INTEGRITY: retriever.setDataSource failed: ${e.message} path=$filePath")
                } finally {
                    try { retriever.release() } catch (_: Exception) { }
                }

                if (!retrieverOk) {
                    LogTrack.e("MP4_INTEGRITY: cannot open with MediaMetadataRetriever path=$filePath size=$fileSize")
                    return@withContext false
                }

                if (duration <= 0 || !hasVideo || width <= 0 || height <= 0) {
                    LogTrack.e("MP4_INTEGRITY: metadata invalid dur=$duration hasVideo=$hasVideo ${width}x${height} size=$fileSize path=$filePath")
                    return@withContext false
                }

                // MediaExtractor 验证（可解析 track）
                val extractor = MediaExtractor()
                var trackCount = 0
                var hasVideoTrack = false
                var videoMime = ""
                try {
                    extractor.setDataSource(filePath)
                    trackCount = extractor.trackCount
                    for (i in 0 until trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                        if (mime.startsWith("video/")) {
                            hasVideoTrack = true
                            videoMime = mime
                            break
                        }
                    }
                } catch (e: Exception) {
                    LogTrack.e("MP4_INTEGRITY: extractor.setDataSource failed: ${e.message} path=$filePath")
                } finally {
                    try { extractor.release() } catch (_: Exception) { }
                }

                if (!hasVideoTrack) {
                    LogTrack.e("MP4_INTEGRITY: no video track trackCount=$trackCount mime=$videoMime path=$filePath size=$fileSize")
                    return@withContext false
                }

                LogTrack.i("MP4_INTEGRITY: OK dur=${duration}ms ${width}x${height} tracks=$trackCount mime=$videoMime size=$fileSize")
                true
            } catch (e: Exception) {
                LogTrack.e("MP4_INTEGRITY: exception ${e.message}", e)
                false
            }
        }
    }

    /**
     * 音频文件完整性验证
     */
    suspend fun checkAudioIntegrity(filePath: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val file = File(filePath)
                if (!file.exists() || file.length() < 512) return@withContext false

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(filePath)
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    duration > 0
                } finally {
                    try { retriever.release() } catch (_: Exception) { }
                }
            } catch (e: Exception) {
                false
            }
        }
    }

    fun isVideoRecordingSuccessful(): Boolean = videoRecordingSucceeded
    fun getVideoRecordingError(): VideoRecordEvent.Finalize? = videoRecordingError
    fun isVideoRecording(): Boolean = activeRecording != null

    // ---- 释放 (幂等) ----

    suspend fun releaseCamera() {
        if (isReleased) return // 幂等
        captureMutex.withLock {
            isReleasing = true
            isReleased = true
            captureInProgress.set(false)
            captureSubState = CaptureSubState.IDLE
            stopRequested.set(false)
            _cameraState.value = CameraState.STOPPING

            // 如果还有 activeRecording 未停止，说明 stopVideoRecording 未被调用
            // 此时尝试停止但不等待 Finalize（资源清理场景）
            if (activeRecording != null) {
                LogTrack.w("CAMERA_RELEASE_WITH_ACTIVE_RECORDING", "forcing stop")
                try { activeRecording?.stop(); activeRecording = null } catch (_: Exception) { }
            }
            finalizeDeferred?.let {
                try { it.completeExceptionally(IllegalStateException("Camera released during recording")) } catch (_: Exception) { }
                finalizeDeferred = null
            }

            withContext(Dispatchers.Main) {
                try { cameraProvider?.unbindAll(); cameraExecutor?.shutdown() }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { }
                cameraExecutor = null
                imageCapture = null
                videoCapture = null
                recorder = null
                cameraProvider = null
                preview = null
                currentPreviewView = null
                _cameraState.value = CameraState.RELEASED
            }
        }
    }
}