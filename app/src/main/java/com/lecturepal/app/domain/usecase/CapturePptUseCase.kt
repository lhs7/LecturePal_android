package com.lecturepal.app.domain.usecase

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.lecturepal.app.core.ImagePerspectiveUtil
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.ICameraCaptureRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class CapturePptUseCase @Inject constructor(
    private val cameraCaptureRepo: ICameraCaptureRepo,
    private val captureImageRepo: ICaptureImageRepo,
    private val audioRecordRepo: IAudioRecordRepo,
    private val lectureRepo: ILectureRepo,
    private val imagePerspectiveUtil: ImagePerspectiveUtil,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    suspend fun captureImage(lectureId: String): Result<CaptureImage> {
        return withContext(Dispatchers.IO) {
            try {
                val imagePath = cameraCaptureRepo.captureImage(lectureId)
                val audioTimestampUs = audioRecordRepo.getCurrentRecordingOffsetUs()
                val existingCount = captureImageRepo.countImagesByLectureId(lectureId)

                val captureImage = CaptureImage(
                    captureId = UUID.randomUUID().toString(),
                    lectureId = lectureId,
                    imagePath = imagePath,
                    audioTimestampUs = audioTimestampUs,
                    correctedImagePath = null,
                    orderIndex = existingCount,
                    createTime = System.currentTimeMillis()
                )

                captureImageRepo.saveImage(captureImage)
                lectureRepo.updateProcessingProgress(
                    lectureId,
                    (existingCount + 1) * 10,
                    "CAPTURE",
                    "已抓拍 ${existingCount + 1} 张图片"
                )

                Result.success(captureImage)
            } catch (e: Exception) {
                android.util.Log.e("CapturePptUseCase", "Capture image failed: ${e.message}", e)
                Result.failure(500, e.message ?: "抓拍失败")
            }
        }
    }

    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        withContext(Dispatchers.Main) {
            cameraCaptureRepo.initializeCamera(lifecycleOwner, previewView)
        }
    }

    suspend fun releaseCamera() {
        withContext(Dispatchers.Main) {
            cameraCaptureRepo.releaseCamera()
        }
    }

    suspend fun correctAllImages(lectureId: String): Result<Unit> {
        return withContext(Dispatchers.Default) {
            try {
                lectureRepo.updateProcessingProgress(lectureId, 0, "CORRECT_IMAGES", "图片矫正中")

                val images = captureImageRepo.getImagesByLectureId(lectureId)
                var correctedCount = 0

                images.forEach { image ->
                    if (image.correctedImagePath == null) {
                        val correctedPath = scopedStorageDataSource.createCorrectedImageFile(image.imagePath)
                        if (imagePerspectiveUtil.correctPerspective(image.imagePath, correctedPath)) {
                            captureImageRepo.updateCorrectedPath(image.captureId, correctedPath)
                            correctedCount++
                        }
                    }
                }

                lectureRepo.updateProcessingProgress(lectureId, 100, "CORRECT_IMAGES", "图片矫正完成，共矫正 $correctedCount 张")
                Result.success()
            } catch (e: Exception) {
                android.util.Log.e("CapturePptUseCase", "Correct images failed: ${e.message}", e)
                lectureRepo.updateProcessingProgress(lectureId, -1, "CORRECT_IMAGES", e.message ?: "矫正失败")
                Result.failure(500, e.message ?: "图片矫正失败")
            }
        }
    }
}