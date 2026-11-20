package com.lecturepal.app.domain.usecase

import android.graphics.BitmapFactory
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.PptCorrectionProcessor
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.ICameraCaptureRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import java.io.FileOutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class CapturePptUseCase @Inject constructor(
    private val cameraCaptureRepo: ICameraCaptureRepo,
    private val captureImageRepo: ICaptureImageRepo,
    private val audioRecordRepo: IAudioRecordRepo,
    private val lectureRepo: ILectureRepo,
    private val pptCorrectionProcessor: PptCorrectionProcessor,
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
                    createTime = System.currentTimeMillis(),
                    sessionRelativeMs = 0L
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
                    // 🔴 此前只检查 correctedImagePath == null 才矫正，但旧的低分结果
                    // （MODE_FALLBACK_LOW_CONFIDENCE / 检测失败）已经有 correctedImagePath
                    // 指向原图或扭曲图，会被跳过永远不重试。改为：只有 MODE_CORRECTED
                    // （成功矫正）才跳过，其余一律重新矫正。
                    val alreadyCorrected = image.correctedImagePath != null &&
                        image.correctionMode == com.lecturepal.app.data.local.PerspectiveCorrector.MODE_CORRECTED
                    if (!alreadyCorrected) {
                        try {
                            val inputBitmap = BitmapFactory.decodeFile(image.imagePath)
                            if (inputBitmap != null) {
                                val detail = pptCorrectionProcessor.correctWithDetail(inputBitmap)
                                val correctedPath = scopedStorageDataSource.createCorrectedImageFile(image.imagePath)
                                FileOutputStream(correctedPath).use { out ->
                                    detail.bitmap.compress(
                                        android.graphics.Bitmap.CompressFormat.JPEG, 90, out
                                    )
                                }
                                // 用 correctWithDetail 拿到 mode，写回 DB（含回退模式）
                                captureImageRepo.updateCorrectedPath(image.captureId, correctedPath, detail.mode)
                                if (detail.bitmap != inputBitmap) detail.bitmap.recycle()
                                inputBitmap.recycle()
                                correctedCount++
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("CapturePptUseCase", "Correct image failed: ${e.message}", e)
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