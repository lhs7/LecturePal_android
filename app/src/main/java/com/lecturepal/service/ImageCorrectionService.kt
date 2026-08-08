package com.lecturepal.service

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.lecturepal.model.CorrectedImage
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片透视矫正服务
 *
 * 处理流程：
 * 1. 灰度化 + GaussianBlur → Canny边缘检测
 * 2. 轮廓检测 → 寻找最大四边形
 * 3. 获取4个角点坐标
 * 4. 透视变换校正
 * 5. 图像增强锐化
 *
 * 所有操作均在本地通过 OpenCV 完成，不上传云端。
 */
@Singleton
class ImageCorrectionService @Inject constructor() {

    companion object {
        private const val TAG = "LecturePal_Correction"
        private const val MAX_IMAGE_DIMENSION = 1920
        private const val CANNY_LOW_THRESHOLD = 50.0
        private const val CANNY_HIGH_THRESHOLD = 150.0
        private const val GAUSSIAN_KERNEL_SIZE = 5.0
        private const val APPROX_EPSILON_FACTOR = 0.02
        private const val SHARPEN_ALPHA = 1.5
        private const val SHARPEN_BETA = -0.5
    }

    // =========================================================================
    // 公开 API
    // =========================================================================

    /**
     * 执行完整的图片矫正流程
     *
     * @param inputBitmap 原始 Bitmap（可能来自相机拍摄）
     * @return 矫正结果 CorrectedImage
     */
    fun correct(inputBitmap: Bitmap): CorrectedImage {
        val startTime = System.currentTimeMillis()
        val originalWidth = inputBitmap.width
        val originalHeight = inputBitmap.height

        // 1. 大图降采样
        val workingBitmap = downscaleIfNeeded(inputBitmap)

        // 2. 边缘检测
        val edgeMat = detectDocument(workingBitmap)

        // 3. 寻找角点
        val corners = findCorners(edgeMat)

        val documentDetected = corners.size == 4

        // 4. 透视变换
        val correctedBitmap = if (documentDetected) {
            perspectiveTransform(workingBitmap, corners)
        } else {
            // 未检测到文档区域，返回原图
            workingBitmap.copy(Bitmap.Config.ARGB_8888, true)
        }

        // 5. 图像增强锐化
        val enhancedBitmap = enhanceImage(correctedBitmap)
        correctedBitmap.recycle()

        val processingTime = System.currentTimeMillis() - startTime

        return CorrectedImage(
            bitmap = enhancedBitmap,
            originalWidth = originalWidth,
            originalHeight = originalHeight,
            correctedWidth = enhancedBitmap.width,
            correctedHeight = enhancedBitmap.height,
            documentDetected = documentDetected,
            processingTimeMs = processingTime
        )
    }

    /**
     * 从文件加载并矫正
     */
    fun correctFromFile(imagePath: String, maxDimension: Int = MAX_IMAGE_DIMENSION): CorrectedImage? {
        return try {
            val bitmap = decodeSampledBitmap(imagePath, maxDimension) ?: return null
            val result = correct(bitmap)
            bitmap.recycle()
            result
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Error correcting image from file: ${e.message}", e)
            null
        }
    }

    /**
     * 保存矫正后的图片到文件
     */
    fun saveToFile(correctedImage: CorrectedImage, outputPath: String, quality: Int = 90): Boolean {
        return try {
            FileOutputStream(outputPath).use { outputStream ->
                correctedImage.bitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
                outputStream.flush()
            }
            correctedImage.savedPath = outputPath
            android.util.Log.d(TAG, "Saved corrected image to: $outputPath")
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to save corrected image: ${e.message}", e)
            false
        }
    }

    // =========================================================================
    // 步骤 1: 文档边缘检测
    // =========================================================================

    /**
     * 边缘检测
     * 输入 Bitmap → 灰度化 → GaussianBlur → Canny → 输出边缘 Mat
     */
    fun detectDocument(bitmap: Bitmap): Mat {
        val srcMat = Mat()
        Utils.bitmapToMat(bitmap, srcMat)

        val gray = Mat()
        val blurred = Mat()
        val edges = Mat()

        try {
            // 转换为灰度图
            Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_RGBA2GRAY)

            // 高斯模糊降噪
            Imgproc.GaussianBlur(
                gray, blurred,
                Size(GAUSSIAN_KERNEL_SIZE, GAUSSIAN_KERNEL_SIZE),
                0.0
            )

            // Canny 边缘检测
            Imgproc.Canny(blurred, edges, CANNY_LOW_THRESHOLD, CANNY_HIGH_THRESHOLD)

            // 膨胀操作，连接断裂的边缘
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            Imgproc.dilate(edges, edges, kernel)

            return edges
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Edge detection failed: ${e.message}", e)
            srcMat.release()
            gray.release()
            blurred.release()
            throw e
        } finally {
            srcMat.release()
            gray.release()
            blurred.release()
        }
    }

    // =========================================================================
    // 步骤 2: 角点检测
    // =========================================================================

    /**
     * 从边缘图中寻找文档的4个角点
     *
     * @param edgeMat Canny 边缘检测后的 Mat
     * @return 4个角点列表（按左上、右上、右下、左下顺序），若未检测到则返回空列表
     */
    fun findCorners(edgeMat: Mat): List<Point> {
        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()

        try {
            // 轮廓检测
            Imgproc.findContours(
                edgeMat, contours, hierarchy,
                Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE
            )

            if (contours.isEmpty()) {
                android.util.Log.w(TAG, "No contours found")
                return emptyList()
            }

            // 按面积降序排列，取最大轮廓
            val sortedContours = contours.sortedByDescending { Imgproc.contourArea(it) }
            val largestContour = sortedContours[0]

            val contourArea = Imgproc.contourArea(largestContour)
            if (contourArea < edgeMat.total() * 0.01) {
                android.util.Log.w(TAG, "Largest contour too small: $contourArea")
                return emptyList()
            }

            // 多边形逼近
            val contourFloat = MatOfPoint2f()
            largestContour.convertTo(contourFloat, CvType.CV_32F)

            val approx = MatOfPoint2f()
            val epsilon = APPROX_EPSILON_FACTOR * Imgproc.arcLength(contourFloat, true)
            Imgproc.approxPolyDP(contourFloat, approx, epsilon, true)

            val corners = approx.toArray()

            if (corners.size != 4) {
                android.util.Log.d(TAG, "Detected ${corners.size} corners, expected 4")
                return emptyList()
            }

            // 排序角点：左上、右上、右下、左下
            val sortedCorners = orderPoints(corners.toList())
            android.util.Log.d(TAG, "Found 4 corners: ${sortedCorners.joinToString { "(${it.x}, ${it.y})" }}")
            return sortedCorners

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Corner detection failed: ${e.message}", e)
            return emptyList()
        } finally {
            // 释放轮廓资源
            contours.forEach { it.release() }
            hierarchy.release()
        }
    }

    // =========================================================================
    // 步骤 3: 透视变换
    // =========================================================================

    /**
     * 根据角点进行透视变换矫正
     *
     * @param bitmap 原始 Bitmap
     * @param corners 4个角点（已排序）
     * @return 矫正后的 Bitmap
     */
    fun perspectiveTransform(bitmap: Bitmap, corners: List<Point>): Bitmap {
        if (corners.size != 4) {
            throw IllegalArgumentException("Need exactly 4 corners, got ${corners.size}")
        }

        val srcMat = Mat()
        Utils.bitmapToMat(bitmap, srcMat)

        val resultMat: Mat
        try {
            // 计算目标矩形尺寸
            val topWidth = distance(corners[0], corners[1])
            val bottomWidth = distance(corners[3], corners[2])
            val leftHeight = distance(corners[0], corners[3])
            val rightHeight = distance(corners[1], corners[2])

            val maxWidth = maxOf(topWidth, bottomWidth).toInt()
            val maxHeight = maxOf(leftHeight, rightHeight).toInt()

            // 源点（检测到的角点）和目标点（标准矩形）
            val srcPoints = MatOfPoint2f(*corners.toTypedArray())
            val dstPoints = MatOfPoint2f(
                Point(0.0, 0.0),
                Point(maxWidth.toDouble(), 0.0),
                Point(maxWidth.toDouble(), maxHeight.toDouble()),
                Point(0.0, maxHeight.toDouble())
            )

            // 计算透视变换矩阵
            val transformMatrix = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)

            // 应用透视变换
            resultMat = Mat()
            Imgproc.warpPerspective(
                srcMat, resultMat, transformMatrix,
                Size(maxWidth.toDouble(), maxHeight.toDouble())
            )

            // 释放资源
            srcPoints.release()
            dstPoints.release()

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Perspective transform failed: ${e.message}", e)
            srcMat.release()
            throw e
        } finally {
            srcMat.release()
        }

        // 转换为 Bitmap
        val resultBitmap = Bitmap.createBitmap(
            resultMat.cols(), resultMat.rows(),
            Bitmap.Config.ARGB_8888
        )
        Utils.matToBitmap(resultMat, resultBitmap)
        resultMat.release()

        return resultBitmap
    }

    // =========================================================================
    // 步骤 4: 图像增强锐化
    // =========================================================================

    /**
     * 图像增强锐化
     * 使用拉普拉斯锐化 + 自适应对比度增强
     *
     * @param bitmap 透视变换后的 Bitmap
     * @return 增强后的 Bitmap
     */
    fun enhanceImage(bitmap: Bitmap): Bitmap {
        val srcMat = Mat()
        Utils.bitmapToMat(bitmap, srcMat)

        val enhancedMat: Mat
        try {
            val gray = Mat()
            Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_RGBA2GRAY)

            // 直方图均衡化（增强对比度）
            val equalized = Mat()
            Imgproc.equalizeHist(gray, equalized)

            // 拉普拉斯锐化核
            // kernel = [[0, -1, 0], [-1, 5, -1], [0, -1, 0]]
            val sharpenKernel = Mat(3, 3, CvType.CV_32F).apply {
                put(0, 0, 0.0, -1.0, 0.0)
                put(1, 0, -1.0, 5.0, -1.0)
                put(2, 0, 0.0, -1.0, 0.0)
            }

            // 应用锐化
            val sharpened = Mat()
            Imgproc.filter2D(equalized, sharpened, CvType.CV_8U, sharpenKernel)

            // 自适应阈值二值化（增强文字可读性）
            val binary = Mat()
            Imgproc.adaptiveThreshold(
                sharpened, binary,
                255.0, Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY, 11, 2.0
            )

            // 将二值化结果转回彩色图，用于输出
            enhancedMat = Mat()
            Imgproc.cvtColor(binary, enhancedMat, Imgproc.COLOR_GRAY2RGBA)

            // 释放中间资源
            gray.release()
            equalized.release()
            sharpened.release()
            binary.release()
            sharpenKernel.release()

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Image enhancement failed: ${e.message}", e)
            srcMat.release()
            // 增强失败时返回原图副本
            return bitmap.copy(Bitmap.Config.ARGB_8888, true)
        } finally {
            srcMat.release()
        }

        val resultBitmap = Bitmap.createBitmap(
            enhancedMat.cols(), enhancedMat.rows(),
            Bitmap.Config.ARGB_8888
        )
        Utils.matToBitmap(enhancedMat, resultBitmap)
        enhancedMat.release()

        return resultBitmap
    }

    // =========================================================================
    // 辅助方法
    // =========================================================================

    /**
     * 大图降采样
     * 如果图片尺寸超过最大限制，按比例缩小
     */
    private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap {
        val width = bitmap.width
        val height = bitmap.height

        if (width <= MAX_IMAGE_DIMENSION && height <= MAX_IMAGE_DIMENSION) {
            return bitmap
        }

        val scale = minOf(
            MAX_IMAGE_DIMENSION.toFloat() / width,
            MAX_IMAGE_DIMENSION.toFloat() / height
        )

        val newWidth = (width * scale).toInt()
        val newHeight = (height * scale).toInt()

        android.util.Log.d(TAG, "Downscaling image: ${width}x${height} -> ${newWidth}x${newHeight}")

        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }

    /**
     * 从文件解码时降采样
     */
    private fun decodeSampledBitmap(imagePath: String, maxDimension: Int): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(imagePath, options)

        val sampleSize = calculateInSampleSize(options, maxDimension)

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        return BitmapFactory.decodeFile(imagePath, decodeOptions)
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, maxDimension: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1

        if (height > maxDimension || width > maxDimension) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= maxDimension &&
                (halfWidth / inSampleSize) >= maxDimension
            ) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * 排序角点：按左上、右上、右下、左下顺序
     *
     * 排序策略：
     * 1. 按 (x + y) 排序，最小的是左上角，最大的是右下角
     * 2. 剩余两个点按 x 排序，x 小的是左下角，x 大的是右上角
     */
    private fun orderPoints(points: List<Point>): List<Point> {
        if (points.size != 4) return points

        // 按 (x + y) 排序
        val sortedBySum = points.sortedBy { it.x + it.y }
        val topLeft = sortedBySum[0]
        val bottomRight = sortedBySum[3]

        // 剩余两个点按 x 排序
        val remaining = listOf(sortedBySum[1], sortedBySum[2]).sortedBy { it.x }
        val topRight = remaining[1]
        val bottomLeft = remaining[0]

        return listOf(topLeft, topRight, bottomRight, bottomLeft)
    }

    private fun distance(p1: Point, p2: Point): Double {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /**
     * 将 Mat 转为 Bitmap（工具方法）
     */
    private fun matToBitmap(mat: Mat): Bitmap {
        val bitmap = Bitmap.createBitmap(mat.cols(), mat.rows(), Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(mat, bitmap)
        return bitmap
    }
}