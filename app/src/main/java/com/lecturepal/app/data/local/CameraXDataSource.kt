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

    companion object {
        private const val TAG = "LecturePal_DEBUG"
    }

    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        withContext(Dispatchers.Main) {
            // 检查相机权限
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED
            ) {
                throw SecurityException("Camera permission not granted")
            }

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
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed: ${e.message}", e)
                throw e
            }
        }
    }

    suspend fun captureImage(lectureId: String): String {
        return withContext(Dispatchers.IO) {
            captureMutex.withLock {
                val imageFile = scopedStorageDataSource.createImageFile(lectureId)
                val outputFileOptions = ImageCapture.OutputFileOptions.Builder(imageFile).build()

                return@withContext kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                    imageCapture?.takePicture(
                        outputFileOptions,
                        cameraExecutor ?: Executors.newSingleThreadExecutor(),
                        object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                                continuation.resumeWith(Result.success(imageFile.absolutePath))
                            }

                            override fun onError(exception: ImageCaptureException) {
                                Log.e(TAG, "Image capture failed: ${exception.message}", exception)
                                continuation.resumeWith(Result.failure(exception))
                            }
                        }
                    ) ?: continuation.resumeWith(Result.failure(IllegalStateException("ImageCapture is null")))
                }
            }
        }
    }

    suspend fun releaseCamera() {
        captureMutex.withLock {
            withContext(Dispatchers.Main) {
                cameraProvider?.unbindAll()
                cameraExecutor?.shutdown()
                cameraExecutor = null
                imageCapture = null
                cameraProvider = null
                preview = null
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