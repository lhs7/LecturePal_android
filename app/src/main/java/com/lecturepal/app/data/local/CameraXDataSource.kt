package com.lecturepal.app.data.local

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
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
        // 录像分辨率由 QualitySelector.from(Quality.HD)（1280x720）决定；
        // 抓拍分辨率走 ResolutionSelector 的 16:9 策略，见 initializeCamera。
        private const val MIN_MP4_FILE_SIZE = 1024L
    }

    // ---- 幂等初始化 ----

    fun setGeneration(generation: Int) {
        cameraGeneration = generation
        LogTrack.i("LIFECYCLE", "CAMERA_GENERATION", "generation=$generation")
    }

    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        if (_cameraState.value == CameraState.READY || _cameraState.value == CameraState.RECORDING) {
            // 幂等：相机已经起来了，不再重复初始化。
            // 🔴 但**必须**顺手把预览重新指向传进来的 PreviewView。
            // 此前这里直接 return，后果是真机「手机一横屏摄像头画面就黑」：
            // 旋转会重建 Activity → Compose 重新创建 AndroidView → 新的 PreviewView
            // 实例 → 本方法被再调一次 → 直接 return，CameraX 仍往**已销毁的旧
            // TextureView** 上画，于是整块预览全黑（录制本身还在跑，只是看不见）。
            rebindPreviewSurface(previewView)
            return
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

            // 🔴 原写法 `.setTargetRotation(context.resources.configuration.orientation)`
            // 是错的：`configuration.orientation` 只有 PORTRAIT=1 / LANDSCAPE=2 两个值，
            // 而 setTargetRotation 要的是 `Surface.ROTATION_0/90/180/270` = 0/1/2/3。
            // 竖屏时 1 恰好等于 ROTATION_90（蒙对了），横屏时 2 = ROTATION_180
            // → 横屏拍到的 PPT 全部倒置。改用 PreviewView 所在屏幕的真实旋转角，
            // 并在 rebindPreviewSurface() 里随旋转刷新。
            val initialRotation = previewView.display?.rotation
                ?: android.view.Surface.ROTATION_0

            preview = Preview.Builder().build()
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                // 🔴 不要用 setTargetResolution(Size(1280,720)) 选抓拍分辨率。
                // CameraX 选流前会先把目标尺寸按 targetRotation 旋进 sensor 坐标系：
                // 竖屏（targetRotation=ROTATION_0）时 1280x720 被旋成 720x1280 的
                // 竖幅请求，而设备没有 4.7MP 的竖幅 JPEG，于是退回**正方形**
                // 2176x2176（真机日志：`ImageCapture: primaryStreamSpec =
                // StreamSpec{resolution=2176x2176}`），画面左右被裁掉一截。
                // 改用宽高比策略后，选流与屏幕方向无关，稳定拿到 16:9 的 2176x1224。
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(
                            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                        )
                        .build()
                )
                .setTargetRotation(initialRotation)
                .build()

            val qualitySelector = QualitySelector.from(Quality.HD)
            recorder = Recorder.Builder().setQualitySelector(qualitySelector).build()
            videoCapture = VideoCapture.withOutput(recorder!!).apply {
                targetRotation = initialRotation
            }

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

    /**
     * 把预览重新绑到 PreviewView 的 SurfaceProvider 上。
     *
     * @param previewView 传了就用它（并更新内部的 [currentPreviewView]）；
     *   不传则沿用上次初始化时的那个。**重建后一定要传** —— 旧实例的
     *   TextureView 已经被销毁，往它上面画就是黑屏。
     */
    suspend fun rebindPreviewSurface(previewView: PreviewView? = null) {
        withContext(Dispatchers.Main) {
            val pv = previewView ?: currentPreviewView
            if (pv != null && preview != null) {
                currentPreviewView = pv
                preview?.setSurfaceProvider(pv.surfaceProvider)
                // 旋转后拍照/录像的 targetRotation 要跟着屏幕走，否则横屏时
                // 抓到的 PPT 是倒的（见上方 initialRotation 处的注释）。
                pv.display?.rotation?.let { rot ->
                    imageCapture?.targetRotation = rot
                    videoCapture?.targetRotation = rot
                }
                LogTrack.i("LIFECYCLE", "PREVIEW_REBIND",
                    "view=${System.identityHashCode(pv)} isNew=${previewView != null}")
            }
        }
    }

    // ---- 拍照 (幂等保护 + 状态机) ----

    /**
     * 取「此刻」屏幕的旋转角（`Surface.ROTATION_0/90/180/270`）。
     *
     * 🔴 不要在初始化时把旋转角存成常量：本页 Activity 声明了 `configChanges`，
     * 旋转时 **不会重建**，`initializeCamera` 也就不会再跑一次，存下来的旧角度
     * 会一直用到录制结束。真机复现（vivo V2057A）：竖屏开始录、中途横过来，
     * 之后拍到的 PPT 全部方向错乱。每次拍照/开录前现取一次才准。
     *
     * 优先 `context.display`（API 30+，跟随当前窗口），否则退回
     * `WindowManager.defaultDisplay`（API 29）。
     */
    private fun currentDisplayRotation(): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display?.rotation ?: wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
            } else {
                @Suppress("DEPRECATION")
                wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
            }
        } catch (e: Exception) {
            LogTrack.w("CAPTURE_ROTATION_FALLBACK", "reason=${e.message}")
            Surface.ROTATION_0
        }
    }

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
                    val gen = cameraGeneration

                    // 🔴 每次拍照前刷新 targetRotation（旋转不重建 Activity，见 currentDisplayRotation）。
                    val displayRotation = currentDisplayRotation()
                    imageCapture?.targetRotation = displayRotation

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
                        // 🔴 改用 OnImageCapturedCallback 自己落盘，而不是让
                        // OutputFileOptions 直写文件。原因：vivo V2057A 的相机 HAL
                        // 会往 JPEG 里写 `Orientation=0`（EXIF 规范里 0 是非法值），
                        // CameraX 的补丁也没纠正过来，下游 ExifInterface 读到 0 就
                        // 当成「不旋转」→ 抓拍的 PPT 全躺着，透视矫正再基于躺着的
                        // 图跑，输出 180° 倒置、识别率也崩。
                        // ImageProxy.imageInfo.rotationDegrees 是 CameraX 给的权威
                        // 「让这张图正过来需要顺时针转多少度」，自己转完再存，
                        // 产物方向就是确定的（EXIF 归一为 1）。
                        val ic = imageCapture ?: run {
                            _cameraState.value = CameraState.READY
                            captureInProgress.set(false)
                            logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                                "imageCapture became null before takePicture")
                            captureSubState = CaptureSubState.CAPTURE_FAILED
                            continuation.resumeWith(Result.failure(IllegalStateException("ImageCapture is null")))
                            return@suspendCancellableCoroutine
                        }
                        ic.takePicture(executor,
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    try {
                                        if (!continuation.isActive) return
                                        // Stale callback 保护
                                        if (cameraGeneration != gen) {
                                            LogTrack.lectureCapture(lectureId, "STALE_CALLBACK_IGNORED", "camera",
                                                "callbackGeneration=$gen currentGeneration=$cameraGeneration type=ImageCapture.onCaptureSuccess")
                                            return
                                        }
                                        val rotationDegrees = image.imageInfo.rotationDegrees
                                        val buffer = image.planes[0].buffer
                                        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
                                        // CameraX 给的 rotationDegrees 是**残差**
                                        // （requestRotation - HAL 已经写进 JPEG 的 EXIF 旋转，
                                        // 见 ProcessingInput2Packet.createPacketWithHalRotation），
                                        // 所以必须把原始 EXIF 一起记下来，才能判断方向对不对。
                                        val exifOrientation = try {
                                            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
                                                ExifInterface.TAG_ORIENTATION, -1
                                            )
                                        } catch (e: Exception) {
                                            -1
                                        }
                                        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                                            ?: throw IllegalStateException("JPEG decode failed")
                                        val upright = if (rotationDegrees % 360 != 0) {
                                            Bitmap.createBitmap(
                                                decoded, 0, 0, decoded.width, decoded.height,
                                                Matrix().apply { postRotate(rotationDegrees.toFloat()) },
                                                true
                                            )
                                        } else decoded
                                        FileOutputStream(imageFile).use { out ->
                                            upright.compress(Bitmap.CompressFormat.JPEG, 95, out)
                                        }
                                        val outW = upright.width
                                        val outH = upright.height
                                        if (upright !== decoded) decoded.recycle()
                                        upright.recycle()
                                        LogTrack.lectureCapture(lectureId, "CAPTURE_ROTATION", "camera",
                                            "displayRot=$displayRotation targetRotation=${ic.targetRotation} " +
                                                "rotationDegrees=$rotationDegrees buffer=${image.width}x${image.height} " +
                                                "exifOrientation=$exifOrientation out=${outW}x${outH}")

                                        _cameraState.value = CameraState.READY
                                        captureInProgress.set(false)
                                        logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_SUCCESS, "image saved")
                                        captureSubState = CaptureSubState.CAPTURE_SUCCESS
                                        continuation.resumeWith(Result.success(imageFile.absolutePath))
                                    } catch (e: Exception) {
                                        LogTrack.lectureCapture(lectureId, "CAPTURE_ROTATE_FAILED", "camera",
                                            "error=${e.message}")
                                        _cameraState.value = CameraState.READY
                                        captureInProgress.set(false)
                                        logCaptureState(lectureId, captureSubState, CaptureSubState.CAPTURE_FAILED,
                                            "rotate/save error=${e.message}")
                                        captureSubState = CaptureSubState.CAPTURE_FAILED
                                        continuation.resumeWith(Result.failure(e))
                                    } finally {
                                        image.close()
                                    }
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

                // 开录前把旋转角刷新到当前屏幕方向（同上：旋转不重建 Activity）。
                val displayRotation = currentDisplayRotation()
                videoCapture?.targetRotation = displayRotation
                LogTrack.lectureI(lectureId, "VIDEO_START_ROTATION", "displayRot=$displayRotation")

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
        // 🔴 三条提前返回都曾经直接 `return ""`，上层（LectureSessionManager）把它
        // 解读为 VIDEO_STOP_FAILED —— 即使磁盘上的 mp4 完好无损。真机复现：
        // 会话 aae7817d 报 VIDEO_STOP_FAILED，但 video_*.mp4 有 152MB、ffprobe
        // 能正常解析出 h264+aac。根因是「文件已落盘，但本函数的收尾状态已丢失」，
        // 于是把一个**成功的录制**判成了失败，进而（修复前）连 Worker 都被跳过。
        // 现在统一走 recoverExistingVideo()：只要能找到可信的落盘文件就返回它，
        // 完整性交给上层 checkMp4Integrity() 复核，不再在这里一票否决。
        if (activeRecording == null) {
            LogTrack.w("VIDEO_STOP_REQUESTED already stopped — activeRecording is null")
            return recoverExistingVideo("activeRecording==null")
        }
        if (!stopRequested.compareAndSet(false, true)) {
            LogTrack.w("VIDEO_STOP_REQUESTED already in progress — ignoring duplicate")
            return recoverExistingVideo("stopRequested already true")
        }
        val deferred = finalizeDeferred
            ?: return recoverExistingVideo("finalizeDeferred==null")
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
                recoverExistingVideo("stop exception: ${e.message}")
            }
        }
    }

    /**
     * 「状态丢了但文件还在」时的兜底：只要 [currentVideoPath] 指向一个大小合理的
     * 落盘文件，就把它当作本次录制的产物返回，而不是返回空串。
     *
     * 上层 [com.lecturepal.app.data.manager.LectureSessionManager] 拿到路径后会跑
     * checkMp4Integrity()，真正损坏的文件仍会被判 VIDEO_INTEGRITY_FAILED ——
     * 所以这里放宽不会放过坏文件，只会避免把好文件误杀。
     *
     * 大小阈值取 8KB：低于这个量级的 mp4 只有 moov box 没有实际帧，必然是废的。
     */
    private fun recoverExistingVideo(reason: String): String {
        val path = currentVideoPath
        val file = if (path.isNotEmpty()) File(path) else null
        val ok = file != null && file.exists() && file.length() > 8 * 1024
        if (ok) {
            LogTrack.w("VIDEO_STOP_RECOVERED",
                "reason=$reason path=$path size=${file!!.length()}")
            return path
        }
        LogTrack.w("VIDEO_STOP_EMPTY", "reason=$reason path=$path exists=${file?.exists()}")
        return ""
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