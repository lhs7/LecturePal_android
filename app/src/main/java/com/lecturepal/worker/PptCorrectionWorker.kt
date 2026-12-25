package com.lecturepal.worker

import android.content.Context
import android.graphics.BitmapFactory
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.rethrowIfCancellation
import com.lecturepal.app.data.local.CorrectedImageGallerySaver
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.data.local.PptCorrectionProcessor
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.FileOutputStream

/**
 * PPT 透视矫正 Worker（幂等）
 *
 * 幂等保证：
 *   - 通过 captureId 确定唯一输出文件
 *   - 如果已有有效 corrected 文件 → 直接 SUCCESS
 *   - 如果旧结果损坏 → 删除后重新处理
 *   - 不会产生 corrected_1.jpg, corrected_2.jpg 等重复文件
 *
 * 输出目录结构：
 *   files/lecture/{lectureId}/captures/  → 原始 JPEG
 *   files/lecture/{lectureId}/corrected/ → 矫正后 JPEG（独立文件，不覆盖原图）
 */
@HiltWorker
class PptCorrectionWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val pptCorrectionProcessor: PptCorrectionProcessor,
    private val scopedStorageDataSource: ScopedStorageDataSource,
    private val captureImageRepo: ICaptureImageRepo,
    private val gallerySaver: CorrectedImageGallerySaver
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val TAG = "LecturePal_PptCorrection"
        const val KEY_LECTURE_ID = "lecture_id"
        const val KEY_CAPTURE_ID = "capture_id"
        const val KEY_IMAGE_PATH = "image_path"

        // 矫正输出质量阈值
        // 原图通常为 1280x720（CameraX 目标分辨率）或更高
        // corrected 输出不应低于原图的 15%
        private const val MIN_CORRECTED_WIDTH = 200
        private const val MIN_CORRECTED_HEIGHT = 150
        private const val MIN_CORRECTED_BYTES = 4096L  // 4KB 最低 JPEG 文件大小
        private const val MIN_CORRECTED_ASPECT_RATIO = 0.25
        private const val MAX_CORRECTED_ASPECT_RATIO = 4.0
    }

    override suspend fun doWork(): Result {
        val lectureId = inputData.getString(KEY_LECTURE_ID) ?: return failure("Missing lecture_id")
        val captureId = inputData.getString(KEY_CAPTURE_ID) ?: return failure("Missing capture_id")
        val imagePath = inputData.getString(KEY_IMAGE_PATH) ?: return failure("Missing image_path")

        LogTrack.lectureCapture(lectureId, "PPT_CORRECTION_RUNNING", captureId)

        // 幂等检查：是否已有有效结果
        if (checkExistingResult(captureId)) {
            LogTrack.lectureCapture(lectureId, "PPT_CORRECTION_SKIPPED_IDEMPOTENT", captureId,
                "output already exists and valid")
            return Result.success()
        }

        updateStatus(captureId, CaptureImage.CorrectionStatus.RUNNING)

        // 输入文件完整性验证
        if (!validateInputFile(imagePath, captureId)) {
            LogTrack.lectureFail(lectureId, "PPT_CORRECTION_INPUT_INVALID", "INPUT_FILE", "input file missing or empty", false)
            return Result.failure()
        }

        // CORRECT_INPUT 日志
        val inputFile = File(imagePath)
        val inputOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imagePath, inputOptions)
        LogTrack.lectureCapture(lectureId, "CORRECT_INPUT", captureId,
            "sessionId=$lectureId path=$imagePath size=${inputOptions.outWidth}x${inputOptions.outHeight} bytes=${inputFile.length()}")

        return try {
            // 使用 correctFromFile：自动处理 EXIF rotation → 归一化方向 → OpenCV 检测
            val correctedResult = pptCorrectionProcessor.correctFromFile(imagePath)

            if (correctedResult.mode == PerspectiveCorrector.MODE_CORRECTED) {
                // 使用独立的 corrected/ 目录
                val correctedPath = scopedStorageDataSource.createCorrectedImageFile(imagePath)
                val correctedFile = File(correctedPath)

                // 确保父目录存在
                correctedFile.parentFile?.mkdirs()

                // 删除旧文件（幂等）
                if (correctedFile.exists()) correctedFile.delete()

                // 写入 corrected.jpg
                FileOutputStream(correctedFile).use { outputStream ->
                    correctedResult.bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, outputStream)
                }

                correctedResult.bitmap.recycle()

                // CORRECT_OUTPUT 日志
                val outputOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(correctedPath, outputOptions)
                LogTrack.lectureCapture(lectureId, "CORRECT_OUTPUT", captureId,
                    "path=$correctedPath size=${outputOptions.outWidth}x${outputOptions.outHeight}")

                // CORRECT_OUTPUT_BYTES 日志
                LogTrack.lectureCapture(lectureId, "CORRECT_OUTPUT_BYTES", captureId,
                    "bytes=${correctedFile.length()}")

                // 验证输出文件完整性
                val validationResult = validateCorrectedFile(correctedFile, captureId, lectureId)
                if (!validationResult.isValid) {
                    // 输出文件无效，删除损坏文件
                    correctedFile.delete()
                    captureImageRepo.updateCorrectedPath(captureId, imagePath, correctedResult.mode)
                    updateStatus(captureId, CaptureImage.CorrectionStatus.FAILED)
                    LogTrack.lectureCapture(lectureId, "CORRECT_OUTPUT_INVALID", captureId,
                        "reason=${validationResult.reason} size=${outputOptions.outWidth}x${outputOptions.outHeight} bytes=${correctedFile.length()}")
                    return Result.success()
                }

                // 更新数据库
                captureImageRepo.updateCorrectedPath(captureId, correctedPath, correctedResult.mode)
                updateStatus(captureId, CaptureImage.CorrectionStatus.SUCCEEDED)
                LogTrack.lectureCapture(lectureId, "PPT_CORRECTION_SUCCESS", captureId,
                    "mode=${correctedResult.mode} score=${"%.3f".format(correctedResult.score)} " +
                    "path=$correctedPath size=${correctedFile.length()}")

                // 保存到系统相册
                saveToGallery(correctedFile, lectureId, captureId)

            } else {
                // 未找到有效四边形 → 保留原图，记录 FALLBACK
                captureImageRepo.updateCorrectedPath(captureId, imagePath, correctedResult.mode)
                updateStatus(captureId, CaptureImage.CorrectionStatus.SKIPPED)
                LogTrack.lectureCapture(lectureId, "PPT_CORRECTION_FALLBACK", captureId,
                    "mode=${correctedResult.mode} score=${"%.3f".format(correctedResult.score)}")
            }

            Result.success()
        } catch (e: Exception) {
            // 取消不是矫正失败：WorkManager 停掉任务时不得把 capture 标成 FAILED，
            // 也不得返回 success 让状态看起来「跑过了」。
            e.rethrowIfCancellation()
            updateStatus(captureId, CaptureImage.CorrectionStatus.FAILED)
            LogTrack.lectureFail(lectureId, "PPT_CORRECTION_OPENCV_FAILED", "OPENCV", e.message ?: "unknown", false)
            Result.success()
        }
    }

    /**
     * 验证 corrected.jpg 输出文件完整性 + 质量阈值
     *
     * 校验项：
     *   1. 文件存在
     *   2. 文件大小 >= MIN_CORRECTED_BYTES
     *   3. 可解码为 Bitmap
     *   4. 宽高 >= MIN_CORRECTED_WIDTH / MIN_CORRECTED_HEIGHT
     *   5. 宽高比在合理范围
     */
    private fun validateCorrectedFile(file: File, captureId: String, lectureId: String): CorrectedFileValidation {
        // 检查文件存在
        if (!file.exists()) {
            return CorrectedFileValidation(false, "file_not_found")
        }

        // 检查文件大小 >= 最低阈值
        val fileSize = file.length()
        if (fileSize <= 0) {
            return CorrectedFileValidation(false, "file_empty")
        }
        if (fileSize < MIN_CORRECTED_BYTES) {
            return CorrectedFileValidation(false, "file_too_small bytes=$fileSize min=$MIN_CORRECTED_BYTES")
        }

        // 检查可以解码为 Bitmap
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeFile(file.absolutePath, options)
            val w = options.outWidth
            val h = options.outHeight

            if (w <= 0 || h <= 0) {
                return CorrectedFileValidation(false, "decode_failed w=$w h=$h")
            }

            // 最小尺寸阈值
            if (w < MIN_CORRECTED_WIDTH || h < MIN_CORRECTED_HEIGHT) {
                return CorrectedFileValidation(false, "too_small size=${w}x${h} min=${MIN_CORRECTED_WIDTH}x${MIN_CORRECTED_HEIGHT}")
            }

            // 宽高比校验
            val aspectRatio = w.toDouble() / h.toDouble()
            if (aspectRatio < MIN_CORRECTED_ASPECT_RATIO || aspectRatio > MAX_CORRECTED_ASPECT_RATIO) {
                return CorrectedFileValidation(false, "bad_aspect_ratio ratio=${"%.2f".format(aspectRatio)} size=${w}x${h}")
            }

        } catch (e: Exception) {
            return CorrectedFileValidation(false, "decode_exception error=${e.message}")
        }

        return CorrectedFileValidation(true, "")
    }

    /**
     * 保存 corrected.jpg 到系统相册，并持久化 galleryUri
     */
    private suspend fun saveToGallery(correctedFile: File, lectureId: String, captureId: String) {
        try {
            val displayName = "讲忆_${lectureId.take(8)}_${captureId.take(8)}"
            val result = gallerySaver.saveToGallery(correctedFile, displayName, captureId)
            if (result.isSuccess && result.galleryUri != null) {
                LogTrack.lectureCapture(lectureId, "GALLERY_SAVE_SUCCESS", captureId,
                    "uri=${result.galleryUri}")
                // 持久化 galleryUri 到数据库
                try {
                    captureImageRepo.updateGalleryUri(captureId, result.galleryUri.toString())
                    LogTrack.lectureCapture(lectureId, "GALLERY_URI_PERSISTED", captureId,
                        "uri=${result.galleryUri}")
                } catch (e: Exception) {
                    LogTrack.lectureCapture(lectureId, "GALLERY_URI_PERSIST_FAILED", captureId,
                        "error=${e.message}")
                }
            } else {
                LogTrack.lectureCapture(lectureId, "GALLERY_SAVE_FAILED", captureId,
                    "reason=${result.errorReason} status=${result.status}")
            }
        } catch (e: Exception) {
            LogTrack.lectureCapture(lectureId, "GALLERY_SAVE_FAILED", captureId,
                "reason=exception error=${e.message}")
        }
    }

    private data class CorrectedFileValidation(
        val isValid: Boolean,
        val reason: String
    )

    /**
     * 幂等检查：是否已有有效结果
     */
    private suspend fun checkExistingResult(captureId: String): Boolean {
        try {
            val existing = captureImageRepo.getImageById(captureId)
            val correctedPath = existing?.correctedImagePath
            if (correctedPath != null && correctedPath.isNotEmpty()) {
                val file = File(correctedPath)
                if (file.exists() && file.isFile && file.length() > 0) {
                    // 验证可以解码
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(correctedPath, options)
                    if (options.outWidth > 0 && options.outHeight > 0) {
                        return true
                    }
                }
                // 只有 correctedPath 指向独立矫正图时才删。未检测到四边形的
                // FALLBACK 分支会把 correctedImagePath 写成原图路径（见下方
                // `updateCorrectedPath(captureId, imagePath, mode)`），此时
                // `file.delete()` 删掉的就是用户的原图——一次「旧结果损坏」的
                // 幂等检查就变成静默删图（#52 的候选元凶之一）。
                if (correctedPath != existing?.imagePath) {
                    file.delete()
                }
                captureImageRepo.updateCorrectedPath(captureId, "")
                captureImageRepo.updateCorrectionStatus(captureId, CaptureImage.CorrectionStatus.PENDING)
            }
        } catch (_: Exception) { }
        return false
    }

    private suspend fun validateInputFile(imagePath: String, captureId: String): Boolean {
        val file = File(imagePath)
        if (!file.exists() || !file.isFile || file.length() <= 0) {
            updateStatus(captureId, CaptureImage.CorrectionStatus.FAILED)
            return false
        }
        return true
    }

    private suspend fun updateStatus(captureId: String, status: String) {
        try {
            captureImageRepo.updateCorrectionStatus(captureId, status)
        } catch (_: Exception) { }
    }

    private fun failure(message: String): Result = Result.failure()
}