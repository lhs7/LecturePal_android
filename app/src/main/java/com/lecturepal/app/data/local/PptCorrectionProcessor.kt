package com.lecturepal.app.data.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Log
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PPT 图片透视矫正处理器
 *
 * 输入：Bitmap（原始相机拍摄的 PPT 图片）
 * 输出：CorrectedResult（矫正后的 Bitmap + 矫正模式）
 *
 * 使用 OpenCV 多策略检测实现：
 *   策略 A: Canny + contour + approxPolyDP
 *   策略 B: adaptiveThreshold + morphology + contour
 *   策略 C: HoughLinesP 直线检测 + 四边形组合
 *   策略 D: 5边形→4边形恢复
 *
 * 输出模式：
 *   SUCCESS_PERSPECTIVE_CORRECTION — 成功矫正
 *   FALLBACK_DETECTION_FAILED      — 未检测到任何候选
 *   FALLBACK_LOW_CONFIDENCE        — 有候选但置信度不足
 */
@Singleton
class PptCorrectionProcessor @Inject constructor(
    private val perspectiveCorrector: PerspectiveCorrector
) {

    private val TAG = "LecturePal_PptCorrection"

    data class CorrectedResult(
        val bitmap: Bitmap,
        val mode: String,
        val score: Double
    )

    /**
     * 矫正单张 PPT 图片
     */
    fun correct(input: Bitmap): Bitmap {
        if (input.isRecycled) {
            Log.w(TAG, "CORRECT_SKIPPED: input bitmap is recycled")
            return input
        }
        Log.d(TAG, "CORRECT_START size=${input.width}x${input.height}")
        val result = perspectiveCorrector.correctPerspective(input)
        Log.d(TAG, "CORRECT_DONE size=${result.width}x${result.height}")
        return result
    }

    /**
     * 矫正并返回详细结果（包含校正模式）
     */
    fun correctWithDetail(input: Bitmap): CorrectedResult {
        if (input.isRecycled) {
            Log.w(TAG, "CORRECT_SKIPPED: input bitmap is recycled")
            return CorrectedResult(input, PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED, 0.0)
        }
        Log.d(TAG, "CORRECT_START size=${input.width}x${input.height}")
        val detail = perspectiveCorrector.correctPerspectiveWithDetail(input)
        Log.d(TAG, "CORRECT_DONE mode=${detail.mode} size=${detail.bitmap.width}x${detail.bitmap.height} score=${"%.3f".format(detail.score)}")
        return CorrectedResult(detail.bitmap, detail.mode, detail.score)
    }

    /**
     * 从文件路径加载并矫正图片（带旋转归一化）
     *
     * 处理流程：
     *   1. 读取 EXIF orientation
     *   2. 解码原始 Bitmap
     *   3. 应用 rotation → 归一化方向
     *   4. 执行 OpenCV 透视矫正
     *   5. 保存矫正结果（JPEG，rotation=0）
     *
     * @param imagePath 原始图片路径
     * @return CorrectedResult
     */
    fun correctFromFile(imagePath: String): CorrectedResult {
        val file = File(imagePath)
        if (!file.exists()) {
            Log.w(TAG, "CORRECT_FILE_NOT_FOUND: $imagePath")
            return CorrectedResult(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED, 0.0)
        }

        // 读取 EXIF orientation
        val rotation = readExifRotation(imagePath)
        Log.d(TAG, "PPT_ORIENTATION rawRotation=$rotation rawPath=$imagePath")

        // 解码原始图片
        val rawBitmap = BitmapFactory.decodeFile(imagePath)
        if (rawBitmap == null) {
            Log.w(TAG, "CORRECT_DECODE_FAILED: $imagePath")
            return CorrectedResult(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED, 0.0)
        }

        val rawWidth = rawBitmap.width
        val rawHeight = rawBitmap.height
        Log.d(TAG, "PPT_ORIENTATION rawWidth=$rawWidth rawHeight=$rawHeight")

        // 归一化方向：应用 rotation 得到规范方向的 bitmap
        val normalizedBitmap = if (rotation != 0) {
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val normalized = Bitmap.createBitmap(rawBitmap, 0, 0, rawWidth, rawHeight, matrix, true)
            if (normalized != rawBitmap) rawBitmap.recycle()
            normalized
        } else {
            rawBitmap
        }

        val normalizedWidth = normalizedBitmap.width
        val normalizedHeight = normalizedBitmap.height
        Log.d(TAG, "PPT_ORIENTATION normalizedWidth=$normalizedWidth normalizedHeight=$normalizedHeight")

        // 执行 OpenCV 透视矫正
        val result = correctWithDetail(normalizedBitmap)

        val outputWidth = result.bitmap.width
        val outputHeight = result.bitmap.height
        Log.d(TAG, "PPT_ORIENTATION outputWidth=$outputWidth outputHeight=$outputHeight outputRotation=0")

        return result
    }

    /**
     * 检查是否可矫正
     */
    fun isCorrectable(input: Bitmap): Boolean {
        if (input.isRecycled) return false
        val result = correctWithDetail(input)
        return result.mode == PerspectiveCorrector.MODE_CORRECTED
    }

    /**
     * 读取 JPEG 文件的 EXIF rotation
     */
    private fun readExifRotation(imagePath: String): Int {
        return try {
            val exif = ExifInterface(imagePath)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (e: Exception) {
            Log.w(TAG, "EXIF_READ_FAILED: ${e.message}")
            0
        }
    }
}