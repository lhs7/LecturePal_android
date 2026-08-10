package com.lecturepal.service

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 相机拍摄服务（支持 ImageCapture + VideoCapture）
 *
 * 使用 CameraX 管理相机预览、PPT 拍摄和视频录制。
 *
 * 图片保存：MediaStore.Images.Media → Pictures/LecturePal/
 * 视频保存：MediaStore.Video.Media → Movies/LecturePal/
 */
@Singleton
class CameraCaptureService @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "LecturePal_Camera"
        private const val MAX_IMAGE_DIMENSION = 1920
        private var captureIdCounter = 0L
    }

    enum class CameraState {
        CLOSED, OPENED, ERROR
    }

    private val _cameraState = MutableStateFlow(CameraState.CLOSED)
    val cameraState: StateFlow<CameraState> = _cameraState.asStateFlow()

    private val _isVideoRecording = MutableStateFlow(false)
    val isVideoRecording: StateFlow<Boolean> = _isVideoRecording.asStateFlow()

    private val _videoRecordingUri = MutableStateFlow<String?>(null)
    val videoRecordingUri: StateFlow<String?> = _videoRecordingUri.asStateFlow()

    private var cameraProvider: ProcessCameraProvider? = null
    var imageCapture: ImageCapture? = null
        private set
    var videoCapture: VideoCapture<Recorder>? = null
        private set
    private var preview: Preview? = null
    private var cameraExecutor: ExecutorService? = null
    private val captureMutex = Mutex()
    private var isInitialized = false
    private var isReleased = false
    private var activeRecording: Recording? = null

    // =========================================================================
    // 初始化/释放
    // =========================================================================

    suspend fun initializeCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useBackCamera: Boolean = true
    ) = withContext(Dispatchers.Main) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Camera permission not granted")
        }

        try {
            if (cameraExecutor == null) {
                cameraExecutor = Executors.newSingleThreadExecutor()
            }

            val provider = ProcessCameraProvider.getInstance(context).get()
            cameraProvider = provider

            val newPreview = Preview.Builder().build()
            newPreview.setSurfaceProvider(previewView.surfaceProvider)
            preview = newPreview

            // ImageCapture for PPT screenshots
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(context.resources.configuration.orientation)
                .build()

            // VideoCapture for lecture recording
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    androidx.camera.video.QualitySelector.from(
                        androidx.camera.video.Quality.HIGHEST
                    )
                )
                .build()
            videoCapture = VideoCapture.withOutput(recorder)

            val cameraSelector = if (useBackCamera) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else {
                CameraSelector.DEFAULT_FRONT_CAMERA
            }

            provider.unbindAll()
            provider.bindToLifecycle(
                lifecycleOwner, cameraSelector,
                newPreview, imageCapture, videoCapture
            )

            isInitialized = true
            isReleased = false
            _cameraState.value = CameraState.OPENED

            android.util.Log.d(TAG, "VIDEO_RECORD_READY imageCapture=${imageCapture != null} videoCapture=${videoCapture != null}")
        } catch (e: Exception) {
            _cameraState.value = CameraState.ERROR
            android.util.Log.e(TAG, "Camera initialization failed: ${e.message}", e)
            throw e
        }
    }

    suspend fun releaseCamera() = withContext(Dispatchers.Main) {
        if (isReleased) {
            android.util.Log.d(TAG, "CAMERA_RELEASE_SKIPPED: already released")
            return@withContext
        }
        captureMutex.withLock {
            isReleased = true
            android.util.Log.d(TAG, "CAMERA_CLOSING")
            // 停止正在进行的视频录制
            stopActiveRecording()
            try {
                cameraProvider?.unbindAll()
                android.util.Log.d(TAG, "CAMERA_UNBOUND")
                cameraExecutor?.shutdown()
            } catch (e: kotlinx.coroutines.CancellationException) {
                android.util.Log.d(TAG, "CAMERA_UNBIND_CANCELLED")
                throw e
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Camera unbind failed", e)
            }
            cameraProvider = null
            imageCapture = null
            videoCapture = null
            preview = null
            cameraExecutor = null
            isInitialized = false
            _cameraState.value = CameraState.CLOSED
            android.util.Log.d(TAG, "CAMERA_CLOSED")
        }
    }

    private fun stopActiveRecording() {
        activeRecording?.let {
            try {
                it.stop()
                android.util.Log.d(TAG, "VIDEO_RECORD_STOPPED (active recording stopped)")
            } catch (_: Exception) {}
            activeRecording = null
        }
        _isVideoRecording.value = false
    }

    // =========================================================================
    // 视频录制
    // =========================================================================

    /**
     * 开始视频录制，保存到 MediaStore.Video.Media
     */
    suspend fun startVideoRecording(lectureId: String): Unit = withContext(Dispatchers.Main) {
        val capture = videoCapture ?: throw IllegalStateException("VideoCapture not initialized")
        if (_isVideoRecording.value) {
            android.util.Log.w(TAG, "VIDEO_RECORD_SKIPPED: already recording")
            return@withContext
        }

        val displayName = "lecture_${lectureId.take(8)}_${System.currentTimeMillis()}.mp4"
        val contentValues = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/LecturePal")
            put(MediaStore.Video.Media.IS_PENDING, 1)
            put(MediaStore.Video.Media.TITLE, "LecturePal_${lectureId.take(8)}")
        }
        val collectionUri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

        val mediaStoreOutputOptions = MediaStoreOutputOptions.Builder(
            context.contentResolver, collectionUri
        ).setContentValues(contentValues).build()

        val recording = capture.output
            ?.prepareRecording(context, mediaStoreOutputOptions)
            ?.withAudioEnabled()
            ?.start(cameraExecutor ?: Executors.newSingleThreadExecutor()) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        _isVideoRecording.value = true
                        android.util.Log.d(TAG, "VIDEO_RECORD_STARTED")
                    }
                    is VideoRecordEvent.Finalize -> {
                        val outputUri = event.outputResults.outputUri
                        _videoRecordingUri.value = outputUri?.toString()
                        _isVideoRecording.value = false
                        activeRecording = null
                        // 清除 Pending 状态
                        if (outputUri != null) {
                            try {
                                val updateValues = ContentValues().apply {
                                    put(MediaStore.Video.Media.IS_PENDING, 0)
                                }
                                context.contentResolver.update(outputUri, updateValues, null, null)
                            } catch (_: Exception) {}
                        }
                        android.util.Log.d(TAG, "VIDEO_RECORD_FINISHED uri=$outputUri")
                    }
                    is VideoRecordEvent.Status -> { /* 录制中 */ }
                }
            }

        if (recording != null) {
            activeRecording = recording
            android.util.Log.d(TAG, "VIDEO_RECORD_STARTED id=$lectureId file=$displayName")
        } else {
            android.util.Log.e(TAG, "VIDEO_RECORD_FAILED: prepareRecording returned null")
        }
    }

    /**
     * 停止视频录制
     */
    suspend fun stopVideoRecording(): String? = withContext(Dispatchers.Main) {
        if (!_isVideoRecording.value) {
            android.util.Log.w(TAG, "VIDEO_RECORD_SKIPPED: not recording")
            return@withContext _videoRecordingUri.value
        }
        try {
            activeRecording?.stop()
            android.util.Log.d(TAG, "VIDEO_RECORD_STOP_REQUESTED")
        } catch (e: Exception) {
            android.util.Log.e(TAG, "VIDEO_RECORD_STOP_FAILED: ${e.message}")
        }
        activeRecording = null
        _isVideoRecording.value = false
        val uri = _videoRecordingUri.value
        android.util.Log.d(TAG, "VIDEO_RECORD_FINISHED uri=$uri")
        uri
    }

    // =========================================================================
    // 拍摄（PPT 截图）
    // =========================================================================

    suspend fun capturePhoto(lectureId: String): String = withContext(Dispatchers.IO) {
        captureMutex.withLock {
            if (_cameraState.value != CameraState.OPENED) {
                throw IllegalStateException("Camera is not active (state=${_cameraState.value})")
            }
            val capture = imageCapture
                ?: throw IllegalStateException("Camera not initialized. Call initializeCamera() first.")

            val captureId = ++captureIdCounter
            android.util.Log.d(TAG, "CAPTURE_START id=$captureId")

            val displayName = "slide_${System.currentTimeMillis()}.jpg"
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LecturePal")
                put(MediaStore.Images.Media.IS_PENDING, 1)
                put(MediaStore.Images.Media.TITLE, "LecturePal_${lectureId.take(8)}")
            }
            val collectionUri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            android.util.Log.d(TAG, "CAPTURE_REQUEST_CREATED id=$captureId")

            val savedUri = captureWithRetry(capture, collectionUri, contentValues, captureId)
            android.util.Log.d(TAG, "MEDIASTORE_INSERT id=$captureId uri=$savedUri")

            val optimizedUri = downscaleIfNeeded(savedUri)

            try {
                val updateValues = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                context.contentResolver.update(optimizedUri, updateValues, null, null)
                android.util.Log.d(TAG, "MEDIASTORE_FINALIZE id=$captureId uri=$optimizedUri")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "MEDIASTORE_FINALIZE id=$captureId failed: ${e.message}")
            }
            android.util.Log.d(TAG, "CAPTURE_FINISHED id=$captureId uri=$optimizedUri")
            optimizedUri.toString()
        }
    }

    private suspend fun captureWithRetry(
        capture: ImageCapture,
        collectionUri: Uri,
        contentValues: ContentValues,
        captureId: Long,
        maxRetries: Int = 1
    ): Uri {
        var lastError: Exception? = null
        for (attempt in 1..maxRetries) {
            try {
                return suspendCancellableCoroutine<Uri> { continuation ->
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(
                        context.contentResolver, collectionUri, contentValues
                    ).build()
                    if (cameraProvider == null) {
                        continuation.resumeWith(Result.failure(IllegalStateException("Camera provider is null")))
                        return@suspendCancellableCoroutine
                    }
                    capture.takePicture(
                        outputOptions,
                        cameraExecutor ?: Executors.newSingleThreadExecutor(),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                if (!continuation.isActive) return
                                val savedUri = output.savedUri
                                if (savedUri != null) {
                                    continuation.resumeWith(Result.success(savedUri))
                                } else {
                                    continuation.resumeWith(Result.failure(IllegalStateException("CameraX returned null savedUri")))
                                }
                            }
                            override fun onError(exception: ImageCaptureException) {
                                if (!continuation.isActive) return
                                continuation.resumeWith(Result.failure(exception))
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt < maxRetries) kotlinx.coroutines.delay(300L)
            }
        }
        throw lastError ?: IllegalStateException("Photo capture failed after $maxRetries attempts")
    }

    private fun downscaleIfNeeded(uri: Uri): Uri {
        try {
            val inputStream = context.contentResolver.openInputStream(uri) ?: return uri
            val imageBytes = inputStream.use { it.readBytes() }
            if (imageBytes.isEmpty()) return uri
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOptions)
            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight
            if (width <= 0 || height <= 0) return uri
            if (width <= MAX_IMAGE_DIMENSION && height <= MAX_IMAGE_DIMENSION) return uri

            val sampleSize = calculateInSampleSize(width, height, MAX_IMAGE_DIMENSION, MAX_IMAGE_DIMENSION)
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inMutable = false
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOptions) ?: return uri
            val resultBitmap = if (bitmap.width > MAX_IMAGE_DIMENSION || bitmap.height > MAX_IMAGE_DIMENSION) {
                val scale = minOf(MAX_IMAGE_DIMENSION.toFloat() / bitmap.width, MAX_IMAGE_DIMENSION.toFloat() / bitmap.height)
                val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
                if (scaled !== bitmap) bitmap.recycle()
                scaled
            } else bitmap
            context.contentResolver.openOutputStream(uri, "w").use { it?.let { resultBitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
            resultBitmap.recycle()
            return uri
        } catch (_: Exception) { return uri }
    }

    private fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, maxWidth: Int, maxHeight: Int): Int {
        var inSampleSize = 1
        if (rawHeight > maxHeight || rawWidth > maxWidth) {
            val halfHeight = rawHeight / 2
            val halfWidth = rawWidth / 2
            while ((halfHeight / inSampleSize) >= maxHeight && (halfWidth / inSampleSize) >= maxWidth) inSampleSize *= 2
        }
        return inSampleSize
    }

    fun createSlideRecord(
        lectureId: String, imagePath: String, audioTimestamp: Long
    ): com.lecturepal.model.SlideRecord {
        return com.lecturepal.model.SlideRecord(
            id = UUID.randomUUID().toString(), lectureId = lectureId,
            imagePath = imagePath, captureTime = System.currentTimeMillis(), audioTimestamp = audioTimestamp
        )
    }

    fun isCameraReady(): Boolean = isInitialized && imageCapture != null
}