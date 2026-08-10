package com.lecturepal.app.data.local

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class CameraXDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource,
    private val perspectiveCorrector: PerspectiveCorrector
) {

    private var cameraProvider: ProcessCameraProvider? = null
    private var imageCapture: ImageCapture? = null
    private var cameraExecutor: ExecutorService? = null
    private var preview: Preview? = null
    private val captureMutex = Mutex()
    private var isReleased = false

    // 相机状态追踪
    private val _cameraState = MutableStateFlow(CameraState.CLOSED)
    val cameraState: StateFlow<CameraState> = _cameraState

    enum class CameraState {
        CLOSED,
        INITIALIZING,
        READY,
        CAPTURING,
        STOPPING,
        ERROR
    }

    companion object {
        private const val TAG = "LecturePal_Camera"
    }

    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        withContext(Dispatchers.Main) {
            // 检查相机权限
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED
            ) {
                _cameraState.value = CameraState.ERROR
                throw SecurityException("Camera permission not granted")
            }

            _cameraState.value = CameraState.INITIALIZING
            Log.d(TAG, "CAMERA_BIND_START")

            cameraExecutor = Executors.newSingleThreadExecutor()

            val provider = ProcessCameraProvider.getInstance(context).get()
            cameraProvider = provider

            preview = Preview.Builder().build().apply {
                setSurfaceProvider(previewView.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setTargetRotation(context.resources.configuration.orientation)
                .build()

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    imageCapture
                )
                _cameraState.value = CameraState.READY
                isReleased = false
                Log.d(TAG, "CAMERA_READY imageCapture=${imageCapture.hashCode()}")
            } catch (e: Exception) {
                _cameraState.value = CameraState.ERROR
                Log.e(TAG, "CAMERA_ERROR: ${e.message}", e)
                throw e
            }
        }
    }

    suspend fun captureImage(lectureId: String): String {
        return withContext(Dispatchers.IO) {
            captureMutex.withLock {
                // 检查相机状态
                if (_cameraState.value != CameraState.READY) {
                    throw IllegalStateException("Camera is not ready (state=${_cameraState.value})")
                }
                if (imageCapture == null) {
                    throw IllegalStateException("ImageCapture is null")
                }

                _cameraState.value = CameraState.CAPTURING
                Log.d(TAG, "CAPTURE_REQUEST id=$lectureId")

                val imageFile = scopedStorageDataSource.createImageFile(lectureId)
                val outputFileOptions = ImageCapture.OutputFileOptions.Builder(imageFile).build()

                return@withContext kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                    imageCapture?.takePicture(
                        outputFileOptions,
                        cameraExecutor ?: Executors.newSingleThreadExecutor(),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                if (!continuation.isActive) {
                                    Log.w(TAG, "CAPTURE_IGNORED: continuation not active after save")
                                    return
                                }
                                _cameraState.value = CameraState.READY
                                Log.d(TAG, "CAPTURE_SUCCESS id=$lectureId file=${imageFile.absolutePath}")
                                continuation.resumeWith(Result.success(imageFile.absolutePath))
                            }

                            override fun onError(exception: ImageCaptureException) {
                                if (!continuation.isActive) {
                                    Log.w(TAG, "CAPTURE_IGNORED: continuation not active after error")
                                    return
                                }
                                _cameraState.value = CameraState.READY
                                Log.e(TAG, "CAPTURE_FAILED id=$lectureId: ${exception.message}", exception)
                                continuation.resumeWith(Result.failure(exception))
                            }
                        }
                    ) ?: run {
                        _cameraState.value = CameraState.READY
                        continuation.resumeWith(Result.failure(IllegalStateException("ImageCapture is null")))
                    }
                }
            }
        }
    }

    suspend fun releaseCamera() {
        if (isReleased) {
            Log.d(TAG, "CAMERA_RELEASE_SKIPPED: already released")
            return
        }
        captureMutex.withLock {
            isReleased = true
            _cameraState.value = CameraState.STOPPING
            Log.d(TAG, "CAMERA_CLOSING")
            withContext(Dispatchers.Main) {
                try {
                    cameraProvider?.unbindAll()
                    cameraExecutor?.shutdown()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    Log.d(TAG, "CAMERA_UNBIND_CANCELLED")
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Camera unbind failed", e)
                }
                cameraExecutor = null
                imageCapture = null
                cameraProvider = null
                preview = null
                _cameraState.value = CameraState.CLOSED
                Log.d(TAG, "CAMERA_CLOSED")
            }
        }
    }

    /**
     * 使用 OpenCV 进行真正的透视矫正
     *
     * 委托给 PerspectiveCorrector，使用 OpenCV 的 findContours + getPerspectiveTransform
     * 实现真正的四点透视变换，替代之前的 Matrix 近似计算。
     */
    suspend fun correctPerspective(imagePath: String): String {
        return withContext(Dispatchers.Default) {
            val inputBitmap = BitmapFactory.decodeFile(imagePath)
                ?: return@withContext imagePath

            val outputPath = scopedStorageDataSource.createCorrectedImageFile(imagePath)

            try {
                val correctedBitmap = perspectiveCorrector.correctPerspective(inputBitmap)

                FileOutputStream(outputPath).use { outputStream ->
                    correctedBitmap.compress(Bitmap.CompressFormat.JPEG, 90, outputStream)
                }

                inputBitmap.recycle()
                correctedBitmap.recycle()

                Log.d(TAG, "Perspective correction completed: $outputPath")
                outputPath
            } catch (e: Exception) {
                Log.e(TAG, "Perspective correction failed: ${e.message}", e)
                inputBitmap.recycle()
                imagePath
            }
        }
    }
}