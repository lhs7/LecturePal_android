package com.lecturepal.service

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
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
 * 相机拍摄服务
 *
 * 使用 CameraX 管理相机预览和 PPT 拍摄。
 * 拍摄时记录当前录音时间戳，生成 SlideRecord。
 * 拍摄过程独立于录音服务，不中断录音。
 *
 * 文件保存：
 * - 通过 MediaStore.Images.Media 保存到 Pictures/LecturePal/
 * - 文件名：slide_timestamp.jpg
 */
@Singleton
class CameraCaptureService @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "LecturePal_Camera"
        private const val MAX_IMAGE_DIMENSION = 1920
    }

    /**
     * 相机状态
     */
    enum class CameraState {
        CLOSED,
        OPENED,
        ERROR
    }

    private val _cameraState = MutableStateFlow(CameraState.CLOSED)
    val cameraState: StateFlow<CameraState> = _cameraState.asStateFlow()

    private var cameraProvider: ProcessCameraProvider? = null
    var imageCapture: ImageCapture? = null
        private set
    private var preview: Preview? = null
    private var cameraExecutor: ExecutorService? = null
    private val captureMutex = Mutex()
    private var isInitialized = false

    // =========================================================================
    // 初始化/释放
    // =========================================================================

    /**
     * 初始化相机并绑定到生命周期
     *
     * @param lifecycleOwner 生命周期所有者（通常为 Activity 或 Fragment）
     * @param previewView 预览视图
     * @param useBackCamera true=后置摄像头, false=前置
     */
    suspend fun initializeCamera(
        lifecycleOwner: LifecycleOwner,
        previewView: PreviewView,
        useBackCamera: Boolean = true
    ) = withContext(Dispatchers.Main) {
        // 检查相机权限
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

            // 预览配置（始终使用最新的 PreviewView）
            val newPreview = Preview.Builder().build()
            newPreview.setSurfaceProvider(previewView.surfaceProvider)
            preview = newPreview

            // 拍摄配置
            if (imageCapture == null) {
                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setTargetRotation(context.resources.configuration.orientation)
                    .build()
            }

            // 摄像头选择
            val cameraSelector = if (useBackCamera) {
                CameraSelector.DEFAULT_BACK_CAMERA
            } else {
                CameraSelector.DEFAULT_FRONT_CAMERA
            }

            // 重新绑定到生命周期（解绑旧绑定，确保新 PreviewView 生效）
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, cameraSelector, newPreview, imageCapture)

            isInitialized = true
            _cameraState.value = CameraState.OPENED

            android.util.Log.d(TAG, "Camera initialized, useBackCamera=$useBackCamera, imageCapture=${imageCapture != null}")
        } catch (e: Exception) {
            _cameraState.value = CameraState.ERROR
            android.util.Log.e(TAG, "Camera initialization failed: ${e.message}", e)
            throw e
        }
    }

    /**
     * 释放相机资源
     */
    suspend fun releaseCamera() = withContext(Dispatchers.Main) {
        captureMutex.withLock {
            try {
                cameraProvider?.unbindAll()
                cameraExecutor?.shutdown()
            } catch (_: Exception) {}
            cameraProvider = null
            imageCapture = null
            preview = null
            cameraExecutor = null
            isInitialized = false
            _cameraState.value = CameraState.CLOSED
        }
    }

    // =========================================================================
    // 拍摄
    // =========================================================================

    /**
     * 拍摄 PPT 照片
     *
     * @param lectureId 所属讲座 ID（仅用于记录，不用于路径）
     * @return 保存的图片 content URI 字符串
     */
    suspend fun capturePhoto(
        lectureId: String
    ): String = withContext(Dispatchers.IO) {
        captureMutex.withLock {
            val capture = imageCapture
                ?: throw IllegalStateException("Camera not initialized. Call initializeCamera() first.")

            android.util.Log.d(TAG, "CAPTURE_START")

            // 创建 MediaStore 条目
            val displayName = "slide_${System.currentTimeMillis()}.jpg"
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/LecturePal")
                put(MediaStore.Images.Media.IS_PENDING, 1)
                put(MediaStore.Images.Media.TITLE, "LecturePal_${lectureId.take(8)}")
            }

            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            ) ?: throw IllegalStateException("Failed to create MediaStore entry for image")

            android.util.Log.d(TAG, "Image MediaStore URI: $uri")

            // 拍摄并保存到 MediaStore URI
            captureWithRetry(capture, uri)

            // 拍摄后降采样（如果图片过大）
            val optimizedUri = downscaleIfNeeded(uri)

            // 完成 MediaStore 条目（清除 Pending 状态）
            try {
                val updateValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(optimizedUri, updateValues, null, null)
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to finalize MediaStore image: ${e.message}")
            }

            android.util.Log.d(TAG, "CAPTURE_SUCCESS uri=$optimizedUri")
            optimizedUri.toString()
        }
    }

    /**
     * 带重试的拍照，解决 CameraX 偶发的 "Camera is not active" 问题
     */
    private suspend fun captureWithRetry(
        capture: ImageCapture,
        uri: Uri,
        maxRetries: Int = 3
    ): Uri {
        var lastError: Exception? = null
        for (attempt in 1..maxRetries) {
            try {
                return suspendCancellableCoroutine<Uri> { continuation ->
                    val outputOptions = ImageCapture.OutputFileOptions.Builder(
                        context.contentResolver, uri, ContentValues()
                    ).build()

                    capture.takePicture(
                        outputOptions,
                        cameraExecutor ?: Executors.newSingleThreadExecutor(),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                android.util.Log.d(TAG, "CAPTURE_SUCCESS uri=$uri")
                                continuation.resumeWith(Result.success(uri))
                            }

                            override fun onError(exception: ImageCaptureException) {
                                android.util.Log.e(TAG, "CAPTURE_ERROR: ${exception.message}", exception)
                                continuation.resumeWith(Result.failure(exception))
                            }
                        }
                    )
                }
            } catch (e: ImageCaptureException) {
                lastError = e
                android.util.Log.w(TAG, "Capture attempt $attempt failed: ${e.message}")
                if (attempt < maxRetries) {
                    kotlinx.coroutines.delay(300L)
                }
            } catch (e: Exception) {
                lastError = e
                android.util.Log.w(TAG, "Capture attempt $attempt failed: ${e.message}")
                if (attempt < maxRetries) {
                    kotlinx.coroutines.delay(300L)
                }
            }
        }
        throw lastError ?: IllegalStateException("Photo capture failed after $maxRetries attempts")
    }

    /**
     * 图片过大时降采样保存
     *
     * 优化策略：
     * 1. 通过 ContentResolver 读取图片字节
     * 2. 计算合适的 inSampleSize（2 的幂），直接解码出缩略图
     * 3. 避免先解码全尺寸再缩放，防止 OOM
     * 4. 通过 ContentResolver 写回原 URI
     */
    private fun downscaleIfNeeded(uri: Uri): Uri {
        try {
            // 步骤 1：读取图片字节
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: return uri
            val imageBytes = inputStream.use { it.readBytes() }
            if (imageBytes.isEmpty()) return uri

            // 步骤 2：读取原始尺寸
            val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, boundsOptions)

            val width = boundsOptions.outWidth
            val height = boundsOptions.outHeight

            // 不需要缩放
            if (width <= 0 || height <= 0) return uri
            if (width <= MAX_IMAGE_DIMENSION && height <= MAX_IMAGE_DIMENSION) {
                return uri
            }

            // 步骤 3：计算 inSampleSize（必须是 2 的幂）
            val sampleSize = calculateInSampleSize(width, height, MAX_IMAGE_DIMENSION, MAX_IMAGE_DIMENSION)

            // 步骤 4：直接解码缩略图，避免 OOM
            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inMutable = false
                inPreferredConfig = Bitmap.Config.RGB_565  // 节省 50% 内存
            }

            val bitmap = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOptions)
                ?: return uri

            // 步骤 5：如果 inSampleSize 精度不够，精确缩放到目标尺寸
            val resultBitmap = if (bitmap.width > MAX_IMAGE_DIMENSION || bitmap.height > MAX_IMAGE_DIMENSION) {
                val scale = minOf(
                    MAX_IMAGE_DIMENSION.toFloat() / bitmap.width,
                    MAX_IMAGE_DIMENSION.toFloat() / bitmap.height
                )
                val newWidth = (bitmap.width * scale).toInt()
                val newHeight = (bitmap.height * scale).toInt()
                val scaled = Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
                if (scaled !== bitmap) bitmap.recycle()
                scaled
            } else {
                bitmap
            }

            // 步骤 6：通过 ContentResolver 写回原 URI
            context.contentResolver.openOutputStream(uri, "w").use { outputStream ->
                outputStream?.let {
                    resultBitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)
                }
            }
            resultBitmap.recycle()

            return uri

        } catch (e: OutOfMemoryError) {
            android.util.Log.e(TAG, "OOM during downscale, returning original: ${e.message}")
            return uri
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Downscale failed: ${e.message}")
            return uri
        }
    }

    /**
     * 计算合适的 inSampleSize（2 的幂），确保解码后的图片不超过目标尺寸
     */
    private fun calculateInSampleSize(
        rawWidth: Int, rawHeight: Int,
        maxWidth: Int, maxHeight: Int
    ): Int {
        var inSampleSize = 1
        if (rawHeight > maxHeight || rawWidth > maxWidth) {
            val halfHeight = rawHeight / 2
            val halfWidth = rawWidth / 2
            while ((halfHeight / inSampleSize) >= maxHeight &&
                   (halfWidth / inSampleSize) >= maxWidth
            ) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * 从拍摄的图片创建 SlideRecord
     *
     * @param lectureId 讲座 ID
     * @param imagePath 图片 content URI 字符串
     * @param audioTimestamp 当前录音时间戳（毫秒）
     */
    fun createSlideRecord(
        lectureId: String,
        imagePath: String,
        audioTimestamp: Long
    ): com.lecturepal.model.SlideRecord {
        return com.lecturepal.model.SlideRecord(
            id = UUID.randomUUID().toString(),
            lectureId = lectureId,
            imagePath = imagePath,
            captureTime = System.currentTimeMillis(),
            audioTimestamp = audioTimestamp
        )
    }

    /**
     * 检查相机是否已就绪（已初始化且 ImageCapture 可用）
     */
    fun isCameraReady(): Boolean = isInitialized && imageCapture != null
}