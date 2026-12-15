package com.lecturepal.app.data.local

import android.graphics.Bitmap
import android.util.Log
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 透视矫正引擎
 *
 * 多策略候选四边形检测：
 *   Strategy A: Canny + contour + approxPolyDP（原有）
 *   Strategy B: adaptiveThreshold + morphology + contour
 *   Strategy C: HoughLinesP 直线检测 + 四边形组合
 *   Strategy D: 3 边恢复（如果只有 3 条有效边）
 *
 * 候选排序综合：面积占比、凸性、角度、边长、透视畸变、中心位置、边缘连续性
 *
 * 输出模式：
 *   SUCCESS_PERSPECTIVE_CORRECTION — 成功矫正
 *   FALLBACK_DETECTION_FAILED      — 未检测到任何候选
 *   FALLBACK_LOW_CONFIDENCE        — 有候选但置信度不足
 */
class PerspectiveCorrector {

    private val TAG = "LecturePal_Perspective"

    companion object {
        // 候选四边形最小面积占比（放宽）
        private const val MIN_QUAD_AREA_RATIO = 0.02
        // 目标尺寸最小占比
        private const val MIN_TARGET_DIMENSION_RATIO = 0.05
        // 四边形角度范围（放宽）
        private const val MIN_ANGLE_DEG = 30.0
        private const val MAX_ANGLE_DEG = 150.0
        // 宽高比合理范围
        private const val MIN_ASPECT_RATIO = 0.25
        private const val MAX_ASPECT_RATIO = 4.0
        // 最小候选评分阈值
        // 🔴 此前 1.5 过低：日志里 score=6.3/6.5 的候选实际检测到的是图像底部一条细缝
        // （不是 PPT 屏幕），矫正出来是扭曲废片。实测正确 PPT 检测 score ≥ 8.2，
        // 错误检测 score 在 5~7 区间。提到 7.5：低于此分回退原图，不产出扭曲结果。
        private const val MIN_SCORE = 7.5
        // 🔴 早退阈值：某轮已出 ≥ 此值的候选即跳过后续所有轮次。
        // 实测正确 PPT 检测 score ≥ 8.2、错误检测在 5~7（见 MIN_SCORE 注释），
        // 取 8.5 只放行「明显正确」的情形；拿不准的（7.5~8.5）照旧跑满全部轮次。
        // 此前每张图无条件跑满 3 尺度 × 2 核 × 2 策略 + Hough 共 13 轮完整检测，
        // 5s 一张连拍下 CPU 可观。
        private const val EARLY_EXIT_SCORE = 8.5
        // 多尺度检测的缩放级别
        private val SCALES = doubleArrayOf(0.5, 0.75, 1.0)
        // 形态学核大小
        private val KERNEL_SIZES = intArrayOf(5, 7)

        // 输出模式常量
        const val MODE_CORRECTED = "SUCCESS_PERSPECTIVE_CORRECTION"
        const val MODE_FALLBACK_DETECTION_FAILED = "FALLBACK_DETECTION_FAILED"
        const val MODE_FALLBACK_LOW_CONFIDENCE = "FALLBACK_LOW_CONFIDENCE"
    }

    data class CorrectionResult(
        val bitmap: Bitmap,
        val mode: String,
        val score: Double,
        val corners: List<Point>?,
        val targetSize: Pair<Int, Int>?
    )

    data class DetectionStats(
        // 🔴 字段必须 var：检测过程中直接赋值收集统计。此前字段是 val，
        // 代码里 stats.copy(...) 的返回值全被丢弃（copy 返回新对象而非原地修改），
        // 日志里 gray/edgeNonZero/contourCount 等永远打印默认值 0，
        // 看起来像整条检测管线没产出，实际是统计日志失真，误导排查。
        var sourceWidth: Int = 0,
        var sourceHeight: Int = 0,
        var grayWidth: Int = 0,
        var grayHeight: Int = 0,
        var edgeNonZero: Int = 0,
        var thresholdNonZero: Int = 0,
        var contourCount: Int = 0,
        var polygonCount: Int = 0,
        var quadrilateralCount: Int = 0,
        var rejectedByArea: Int = 0,
        var rejectedByAspect: Int = 0,
        var rejectedByConvex: Int = 0,
        var rejectedByAngle: Int = 0,
        var rejectedByBorder: Int = 0,
        var finalCandidateCount: Int = 0
    )

    fun correctPerspective(bitmap: Bitmap): Bitmap {
        return correctPerspectiveWithDetail(bitmap).bitmap
    }

    fun correctPerspectiveWithDetail(bitmap: Bitmap): CorrectionResult {
        val imgWidth = bitmap.width
        val imgHeight = bitmap.height
        val imgArea = imgWidth * imgHeight.toLong()
        Log.d(TAG, "CORRECT_INPUT size=${imgWidth}x${imgHeight}")

        val srcMat = Mat()
        Utils.bitmapToMat(bitmap, srcMat)

        try {
            // 收集所有候选四边形
            val allCandidates = mutableListOf<QuadCandidate>()
            var earlyExit = false

            // Strategy A: Canny + contour + approxPolyDP（多尺度 + 多核）
            for (scale in SCALES) {
                for (kernelSize in KERNEL_SIZES) {
                    val (candidates, stats) = detectCandidatesAtScale(
                        srcMat, scale, kernelSize, imgWidth, imgHeight, "canny"
                    )
                    allCandidates.addAll(candidates)
                    Log.d(TAG, "CORRECT_SCALE strategy=canny scale=${"%.2f".format(scale)} kernel=${kernelSize}x${kernelSize} " +
                        "candidates=${candidates.size} " +
                        "gray=${stats.grayWidth}x${stats.grayHeight} " +
                        "edgeNonZero=${stats.edgeNonZero} " +
                        "contourCount=${stats.contourCount} " +
                        "polygonCount=${stats.polygonCount} " +
                        "quadCount=${stats.quadrilateralCount} " +
                        "rejArea=${stats.rejectedByArea} " +
                        "rejAspect=${stats.rejectedByAspect} " +
                        "rejConvex=${stats.rejectedByConvex} " +
                        "rejAngle=${stats.rejectedByAngle} " +
                        "rejBorder=${stats.rejectedByBorder} " +
                        "final=${stats.finalCandidateCount}")
                    if (hasEarlyExitCandidate(allCandidates, "canny", scale, kernelSize)) {
                        earlyExit = true
                        break
                    }
                }
                if (earlyExit) break
            }

            // Strategy B: adaptiveThreshold + morphology + contour（多尺度）
            if (!earlyExit) {
                for (scale in SCALES) {
                    for (kernelSize in KERNEL_SIZES) {
                        val (candidates, stats) = detectCandidatesAtScale(
                            srcMat, scale, kernelSize, imgWidth, imgHeight, "adaptive"
                        )
                        allCandidates.addAll(candidates)
                        Log.d(TAG, "CORRECT_SCALE strategy=adaptive scale=${"%.2f".format(scale)} kernel=${kernelSize}x${kernelSize} " +
                            "candidates=${candidates.size} " +
                            "threshNonZero=${stats.thresholdNonZero} " +
                            "contourCount=${stats.contourCount} " +
                            "polygonCount=${stats.polygonCount} " +
                            "quadCount=${stats.quadrilateralCount} " +
                            "rejArea=${stats.rejectedByArea} " +
                            "rejAspect=${stats.rejectedByAspect} " +
                            "rejConvex=${stats.rejectedByConvex} " +
                            "rejAngle=${stats.rejectedByAngle} " +
                            "rejBorder=${stats.rejectedByBorder} " +
                            "final=${stats.finalCandidateCount}")
                        if (hasEarlyExitCandidate(allCandidates, "adaptive", scale, kernelSize)) {
                            earlyExit = true
                            break
                        }
                    }
                    if (earlyExit) break
                }
            }

            // Strategy C: HoughLinesP 直线检测（仅在 1.0x 尺度）
            if (!earlyExit) {
                val houghCandidates = detectHoughLines(srcMat, imgWidth, imgHeight)
                allCandidates.addAll(houghCandidates)
                Log.d(TAG, "CORRECT_SCALE strategy=hough candidates=${houghCandidates.size}")
            }

            Log.d(TAG, "CORRECT_TOTAL_CANDIDATES total=${allCandidates.size}")

            if (allCandidates.isEmpty()) {
                Log.w(TAG, "CORRECT_NO_VALID_QUAD: no candidates found at any scale with any strategy")
                srcMat.release()
                return CorrectionResult(bitmap, MODE_FALLBACK_DETECTION_FAILED, 0.0, null, null)
            }

            // 按评分排序
            allCandidates.sortByDescending { it.score }
            val best = allCandidates[0]

            // 打印前10个候选的详细评分
            allCandidates.forEachIndexed { index, candidate ->
                if (index < 10) {
                    Log.d(TAG, "CANDIDATE_${index} areaRatio=${"%.3f".format(candidate.areaRatio)} " +
                        "aspectRatio=${"%.2f".format(candidate.aspectRatio)} " +
                        "rectangularity=${"%.2f".format(candidate.rectangularity)} " +
                        "angleScore=${"%.2f".format(candidate.angleScore)} " +
                        "edgeScore=${"%.2f".format(candidate.edgeScore)} " +
                        "totalScore=${"%.3f".format(candidate.score)} " +
                        "strategy=${candidate.strategy} " +
                        "scale=${"%.2f".format(candidate.scale)} kernel=${candidate.kernelSize}")
                }
            }

            Log.d(TAG, "CORRECT_SELECTED score=${"%.3f".format(best.score)} " +
                "areaRatio=${"%.3f".format(best.areaRatio)} " +
                "aspectRatio=${"%.2f".format(best.aspectRatio)} " +
                "strategy=${best.strategy} " +
                "scale=${"%.2f".format(best.scale)}")

            // MIN_SCORE 检查
            if (best.score < MIN_SCORE) {
                Log.w(TAG, "CORRECT_LOW_CONFIDENCE: best score ${"%.3f".format(best.score)} < MIN_SCORE=$MIN_SCORE")
                srcMat.release()
                return CorrectionResult(bitmap, MODE_FALLBACK_LOW_CONFIDENCE, best.score, null, null)
            }

            val quadPoints = best.points
            Log.d(TAG, "CORRECT_SELECTED corners=[(${"%.1f".format(quadPoints[0].x)},${"%.1f".format(quadPoints[0].y)}),(${"%.1f".format(quadPoints[1].x)},${"%.1f".format(quadPoints[1].y)}),(${"%.1f".format(quadPoints[2].x)},${"%.1f".format(quadPoints[2].y)}),(${"%.1f".format(quadPoints[3].x)},${"%.1f".format(quadPoints[3].y)})]")
            Log.i(TAG, "CORRECT_DETECTED_CORNERS corners=[(${"%.1f".format(quadPoints[0].x)},${"%.1f".format(quadPoints[0].y)}),(${"%.1f".format(quadPoints[1].x)},${"%.1f".format(quadPoints[1].y)}),(${"%.1f".format(quadPoints[2].x)},${"%.1f".format(quadPoints[2].y)}),(${"%.1f".format(quadPoints[3].x)},${"%.1f".format(quadPoints[3].y)})] score=${"%.3f".format(best.score)} strategy=${best.strategy}")

            // 面积占比验证
            if (best.areaRatio < MIN_QUAD_AREA_RATIO) {
                Log.w(TAG, "CORRECT_LOW_CONFIDENCE: areaRatio ${"%.3f".format(best.areaRatio)} < MIN_QUAD_AREA_RATIO")
                srcMat.release()
                return CorrectionResult(bitmap, MODE_FALLBACK_LOW_CONFIDENCE, best.score, null, null)
            }

            // 排序角点
            val sortedPoints = orderPoints(quadPoints.map { Point(it.x, it.y) }.toTypedArray())

            // 计算目标尺寸
            val topWidth = distance(sortedPoints[0], sortedPoints[1])
            val bottomWidth = distance(sortedPoints[2], sortedPoints[3])
            val leftHeight = distance(sortedPoints[0], sortedPoints[3])
            val rightHeight = distance(sortedPoints[1], sortedPoints[2])

            val targetWidth = max(topWidth, bottomWidth).toInt()
            val targetHeight = max(leftHeight, rightHeight).toInt()

            Log.d(TAG, "CORRECT_TARGET_SIZE target=${targetWidth}x${targetHeight} topW=${"%.1f".format(topWidth)} bottomW=${"%.1f".format(bottomWidth)} leftH=${"%.1f".format(leftHeight)} rightH=${"%.1f".format(rightHeight)}")

            // 目标尺寸验证
            val minDimension = (min(imgWidth, imgHeight) * MIN_TARGET_DIMENSION_RATIO).toInt()
            if (targetWidth < minDimension || targetHeight < minDimension) {
                Log.w(TAG, "CORRECT_LOW_CONFIDENCE: target too small ${targetWidth}x${targetHeight} < min=$minDimension")
                srcMat.release()
                return CorrectionResult(bitmap, MODE_FALLBACK_LOW_CONFIDENCE, best.score, null, null)
            }

            // 宽高比验证
            val targetAspectRatio = targetWidth.toDouble() / targetHeight.toDouble()
            if (targetAspectRatio < MIN_ASPECT_RATIO || targetAspectRatio > MAX_ASPECT_RATIO) {
                Log.w(TAG, "CORRECT_LOW_CONFIDENCE: aspect ratio ${"%.2f".format(targetAspectRatio)} out of range")
                srcMat.release()
                return CorrectionResult(bitmap, MODE_FALLBACK_LOW_CONFIDENCE, best.score, null, null)
            }

            // 透视变换
            val dstPoints = arrayOf(
                Point(0.0, 0.0),
                Point(targetWidth.toDouble(), 0.0),
                Point(targetWidth.toDouble(), targetHeight.toDouble()),
                Point(0.0, targetHeight.toDouble())
            )

            val srcMatOfPoint = MatOfPoint2f(*sortedPoints)
            val dstMatOfPoint = MatOfPoint2f(*dstPoints)
            val transform = Imgproc.getPerspectiveTransform(srcMatOfPoint, dstMatOfPoint)

            val resultMat = Mat()
            Imgproc.warpPerspective(srcMat, resultMat, transform, Size(targetWidth.toDouble(), targetHeight.toDouble()))

            val enhancedMat = enhanceContrast(resultMat)

            val resultBitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(enhancedMat, resultBitmap)

            resultMat.release()
            enhancedMat.release()
            srcMatOfPoint.release()
            dstMatOfPoint.release()
            srcMat.release()

            val corners = sortedPoints.map { Point(it.x, it.y) }
            Log.d(TAG, "CORRECT_SUCCESS mode=$MODE_CORRECTED score=${"%.3f".format(best.score)} " +
                "result=${targetWidth}x${targetHeight} " +
                "source=${imgWidth}x${imgHeight}")
            return CorrectionResult(resultBitmap, MODE_CORRECTED, best.score, corners, Pair(targetWidth, targetHeight))

        } catch (e: Exception) {
            Log.e(TAG, "CORRECT_EXCEPTION: ${e.message}", e)
            srcMat.release()
            return CorrectionResult(bitmap, MODE_FALLBACK_DETECTION_FAILED, 0.0, null, null)
        }
    }

    /**
     * 早退检查：当前候选里已有明显高分（≥ [EARLY_EXIT_SCORE]）即不再跑后续轮次。
     */
    private fun hasEarlyExitCandidate(
        allCandidates: List<QuadCandidate>,
        strategy: String,
        scale: Double,
        kernelSize: Int
    ): Boolean {
        val best = allCandidates.maxOfOrNull { it.score } ?: return false
        if (best >= EARLY_EXIT_SCORE) {
            Log.d(TAG, "CORRECT_EARLY_EXIT score=${"%.3f".format(best)} after strategy=$strategy " +
                "scale=${"%.2f".format(scale)} kernel=$kernelSize")
            return true
        }
        return false
    }

    /**
     * 在指定尺度下检测候选四边形
     * @param strategy "canny" 或 "adaptive"
     */
    private fun detectCandidatesAtScale(
        srcMat: Mat,
        scale: Double,
        kernelSize: Int,
        origWidth: Int,
        origHeight: Int,
        strategy: String
    ): Pair<List<QuadCandidate>, DetectionStats> {
        val candidates = mutableListOf<QuadCandidate>()
        val stats = DetectionStats(sourceWidth = origWidth, sourceHeight = origHeight)

        // 缩放
        val scaledWidth = (origWidth * scale).toInt()
        val scaledHeight = (origHeight * scale).toInt()
        if (scaledWidth < 100 || scaledHeight < 100) return Pair(candidates, stats)

        val scaled = Mat()
        if (scale < 1.0) {
            Imgproc.resize(srcMat, scaled, Size(scaledWidth.toDouble(), scaledHeight.toDouble()))
        } else {
            srcMat.copyTo(scaled)
        }

        val gray = Mat()
        Imgproc.cvtColor(scaled, gray, Imgproc.COLOR_RGBA2GRAY)
        stats.grayWidth = gray.cols()
        stats.grayHeight = gray.rows()
        // 亮度先验的基准：投影幕通常明显亮于周围环境
        val grayMean = Core.mean(gray).`val`[0]

        val blurred = Mat()
        Imgproc.GaussianBlur(gray, blurred, Size(3.0, 3.0), 0.0)

        // 边缘/阈值图像
        val binary = Mat()
        when (strategy) {
            "canny" -> {
                val mean = Core.mean(blurred)
                val lowThreshold = (mean.`val`[0] * 0.35).coerceIn(15.0, 90.0)
                val highThreshold = lowThreshold * 3.0
                Imgproc.Canny(blurred, binary, lowThreshold, highThreshold)
                stats.edgeNonZero = Core.countNonZero(binary)
            }
            "adaptive" -> {
                // adaptiveThreshold 对光照不均更鲁棒
                Imgproc.adaptiveThreshold(blurred, binary, 255.0,
                    Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, Imgproc.THRESH_BINARY, 11, 2.0)
                stats.thresholdNonZero = Core.countNonZero(binary)
            }
        }

        // 形态学闭运算 — 连接断裂边缘
        val morphKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(kernelSize.toDouble(), kernelSize.toDouble()))
        val morphed = Mat()
        Imgproc.morphologyEx(binary, morphed, Imgproc.MORPH_CLOSE, morphKernel)
        morphKernel.release()

        // 查找轮廓
        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()
        // 同时用 RETR_EXTERNAL 和 RETR_LIST 增加候选
        Imgproc.findContours(morphed, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        stats.contourCount = contours.size

        val scaledArea = scaledWidth.toLong() * scaledHeight.toLong()
        var polygonCount = 0
        var rejectedByArea = 0
        var rejectedByAspect = 0
        var rejectedByConvex = 0
        var rejectedByAngle = 0
        var rejectedByBorder = 0

        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            val areaRatio = area / scaledArea

            // 放宽面积过滤 — 允许更大的屏幕占比
            if (areaRatio < 0.001 || areaRatio > 0.995) {
                rejectedByArea++
                continue
            }

            val cnt2f = MatOfPoint2f(*contour.toArray())
            val perimeter = Imgproc.arcLength(cnt2f, true)

            // 尝试多个 epsilon 逼近四边形
            var foundQuad = false
            for (epsFactor in doubleArrayOf(0.01, 0.02, 0.04, 0.06, 0.08)) {
                val quad = MatOfPoint2f()
                Imgproc.approxPolyDP(cnt2f, quad, epsFactor * perimeter, true)
                val vertexCount = quad.total().toInt()
                polygonCount++

                if (vertexCount == 4) {
                    val pts = quad.toArray()
                    // 映射回原图坐标
                    val mappedPoints = pts.map { Point(it.x / scale, it.y / scale) }.toTypedArray()

                    // 凸性检查
                    if (!isConvexQuad(mappedPoints)) {
                        rejectedByConvex++
                        quad.release()
                        continue
                    }

                    // 角度检查（放宽，不直接拒绝，而是降低评分）
                    val angleScore = scoreCornerAngles(mappedPoints)
                    if (angleScore < 0.1) {
                        rejectedByAngle++
                        quad.release()
                        continue
                    }

                    // 宽高比检查
                    val sorted = orderPoints(mappedPoints.map { Point(it.x, it.y) }.toTypedArray())
                    val w = max(distance(sorted[0], sorted[1]), distance(sorted[2], sorted[3]))
                    val h = max(distance(sorted[0], sorted[3]), distance(sorted[1], sorted[2]))
                    val aspectRatio = if (h > 0) w / h else 0.0
                    if (aspectRatio < MIN_ASPECT_RATIO || aspectRatio > MAX_ASPECT_RATIO) {
                        rejectedByAspect++
                        quad.release()
                        continue
                    }

                    // 边缘检查（放宽，允许靠近边缘）
                    val edgeScore = scoreEdgeCoverage(mappedPoints, origWidth, origHeight)
                    if (edgeScore < 0.1) {
                        rejectedByBorder++
                        quad.release()
                        continue
                    }

                    val score = scoreCandidate(mappedPoints, area, areaRatio, origWidth, origHeight, contour, gray, grayMean)
                    if (score > 0) {
                        val rect = Imgproc.boundingRect(contour)
                        val rectArea = rect.width.toDouble() * rect.height.toDouble()
                        val rectangularity = if (rectArea > 0) area / rectArea else 0.0

                        candidates.add(QuadCandidate(
                            points = mappedPoints,
                            area = area,
                            score = score,
                            areaRatio = areaRatio,
                            contour = contour,
                            scale = scale,
                            kernelSize = kernelSize,
                            strategy = strategy,
                            aspectRatio = aspectRatio,
                            rectangularity = rectangularity,
                            angleScore = angleScore,
                            edgeScore = edgeScore
                        ))
                    }
                    foundQuad = true
                    quad.release()
                    break
                }
                quad.release()
            }
            if (!foundQuad) {
                // 尝试 5 边形逼近（有时 PPT 边缘有额外噪点）
                val quad = MatOfPoint2f()
                Imgproc.approxPolyDP(cnt2f, quad, 0.02 * perimeter, true)
                if (quad.total() == 5L) {
                    // 从 5 边形中提取最佳 4 边形
                    val pts5 = quad.toArray()
                    val best4 = extractBestQuadFrom5(pts5, origWidth, origHeight, scale)
                    if (best4 != null) {
                        val score = scoreCandidate(best4, area, areaRatio, origWidth, origHeight, contour, gray, grayMean)
                        if (score > 0) {
                            candidates.add(QuadCandidate(
                                points = best4,
                                area = area,
                                score = score * 0.8,  // 5→4 降权
                                areaRatio = areaRatio,
                                contour = contour,
                                scale = scale,
                                kernelSize = kernelSize,
                                strategy = strategy,
                                aspectRatio = 0.0,
                                rectangularity = 0.0,
                                angleScore = 0.0,
                                edgeScore = 0.0
                            ))
                        }
                    }
                }
                quad.release()
            }

            cnt2f.release()
        }

        contours.forEach { it.release() }
        scaled.release()
        gray.release()
        blurred.release()
        binary.release()
        morphed.release()
        hierarchy.release()

        stats.polygonCount = polygonCount
        stats.quadrilateralCount = candidates.size
        stats.rejectedByArea = rejectedByArea
        stats.rejectedByAspect = rejectedByAspect
        stats.rejectedByConvex = rejectedByConvex
        stats.rejectedByAngle = rejectedByAngle
        stats.rejectedByBorder = rejectedByBorder
        stats.finalCandidateCount = candidates.size

        return Pair(candidates, stats)
    }

    /**
     * Strategy C: HoughLinesP 直线检测 + 四边形组合
     */
    private fun detectHoughLines(
        srcMat: Mat,
        origWidth: Int,
        origHeight: Int
    ): List<QuadCandidate> {
        val candidates = mutableListOf<QuadCandidate>()

        val gray = Mat()
        Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_RGBA2GRAY)
        val blurred = Mat()
        Imgproc.GaussianBlur(gray, blurred, Size(5.0, 5.0), 0.0)
        val edges = Mat()
        Imgproc.Canny(blurred, edges, 50.0, 150.0)

        val lines = Mat()
        Imgproc.HoughLinesP(edges, lines, 1.0, Math.PI / 180.0, 50, 50.0, 10.0)

        if (lines.rows() < 4) {
            gray.release(); blurred.release(); edges.release(); lines.release()
            return candidates
        }

        // 收集所有线段
        val segments = mutableListOf<LineSegment>()
        for (i in 0 until lines.rows()) {
            val vals = lines.get(i, 0)
            segments.add(LineSegment(
                Point(vals[0], vals[1]),
                Point(vals[2], vals[3])
            ))
        }

        // 按角度聚类（水平/垂直 两组）
        val horizontal = segments.filter { seg ->
            val angle = abs(Math.toDegrees(seg.angle()))
            angle < 30.0 || angle > 150.0
        }
        val vertical = segments.filter { seg ->
            val angle = abs(Math.toDegrees(seg.angle()))
            angle in 60.0..120.0
        }

        // 如果水平线和垂直线都有至少 2 条，尝试组合四边形
        if (horizontal.size >= 2 && vertical.size >= 2) {
            // 取最长的 2 条水平线
            val topLines = horizontal.sortedByDescending { it.length() }.take(4)
            val sideLines = vertical.sortedByDescending { it.length() }.take(4)

            // 尝试所有水平线对和垂直线对的组合
            for (h1 in topLines) {
                for (h2 in topLines) {
                    if (h1 === h2) continue
                    // 确保 h1 在 h2 上方
                    val (top, bottom) = if (h1.midY() < h2.midY()) Pair(h1, h2) else Pair(h2, h1)
                    if (bottom.midY() - top.midY() < origHeight * 0.1) continue

                    for (v1 in sideLines) {
                        for (v2 in sideLines) {
                            if (v1 === v2) continue
                            val (left, right) = if (v1.midX() < v2.midX()) Pair(v1, v2) else Pair(v2, v1)
                            if (right.midX() - left.midX() < origWidth * 0.1) continue

                            // 计算四个交点
                            val corners = arrayOf(
                                intersectLines(top, left),    // top-left
                                intersectLines(top, right),   // top-right
                                intersectLines(bottom, right),// bottom-right
                                intersectLines(bottom, left)  // bottom-left
                            )

                            // 验证交点是否在图像范围内
                            if (corners.any { it.x < 0 || it.x > origWidth || it.y < 0 || it.y > origHeight }) continue

                            // 计算面积
                            val area = quadrilateralArea(corners)
                            val areaRatio = area / (origWidth * origHeight.toDouble())
                            if (areaRatio < 0.02 || areaRatio > 0.98) continue

                            val angleScore = scoreCornerAngles(corners)
                            if (angleScore < 0.2) continue

                            val score = areaRatio * 3.0 + angleScore * 2.0 + 0.5
                            candidates.add(QuadCandidate(
                                points = corners,
                                area = area,
                                score = score,
                                areaRatio = areaRatio,
                                contour = MatOfPoint(),
                                scale = 1.0,
                                kernelSize = 0,
                                strategy = "hough",
                                aspectRatio = 0.0,
                                rectangularity = 0.0,
                                angleScore = angleScore,
                                edgeScore = 0.5
                            ))
                        }
                    }
                }
            }
        }

        gray.release(); blurred.release(); edges.release(); lines.release()
        return candidates
    }

    /**
     * 从 5 边形中提取最佳 4 边形
     */
    private fun extractBestQuadFrom5(
        pts5: Array<Point>,
        origWidth: Int,
        origHeight: Int,
        scale: Double
    ): Array<Point>? {
        var best: Array<Point>? = null
        var bestScore = 0.0

        // 尝试移除每一条边，用剩余 4 个顶点
        for (skip in 0 until 5) {
            val quad = pts5.filterIndexed { index, _ -> index != skip }.toTypedArray()
            val mapped = quad.map { Point(it.x / scale, it.y / scale) }.toTypedArray()

            if (isConvexQuad(mapped)) {
                val angleScore = scoreCornerAngles(mapped)
                if (angleScore > 0.2) {
                    val area = quadrilateralArea(mapped)
                    val areaRatio = area / (origWidth * origHeight.toDouble())
                    val score = areaRatio * 2.0 + angleScore * 3.0
                    if (score > bestScore) {
                        bestScore = score
                        best = mapped
                    }
                }
            }
        }
        return best
    }

    /**
     * 候选四边形评分系统
     */
    private fun scoreCandidate(
        points: Array<Point>,
        area: Double,
        areaRatio: Double,
        imgWidth: Int,
        imgHeight: Int,
        contour: MatOfPoint,
        gray: Mat,
        grayMean: Double
    ): Double {
        var score = 0.0

        // 1. 面积分（放宽）
        val areaScore = when {
            areaRatio < 0.015 -> 0.0
            areaRatio < 0.04 -> areaRatio * 2.0
            areaRatio in 0.04..0.90 -> 1.0
            areaRatio > 0.98 -> 0.0
            else -> (1.0 - areaRatio) * 5.0
        }
        score += areaScore * 2.5

        // 2. 矩形度
        val rect = Imgproc.boundingRect(contour)
        val rectArea = rect.width.toDouble() * rect.height.toDouble()
        val rectangularity = if (rectArea > 0) area / rectArea else 0.0
        val rectScore = when {
            rectangularity > 0.80 -> 1.0
            rectangularity > 0.55 -> 0.7
            rectangularity > 0.35 -> 0.4
            else -> 0.1
        }
        score += rectScore * 1.5

        // 3. 角点质量分（不再 hard-zero，soft scoring）
        val angleScore = scoreCornerAngles(points)
        score += angleScore * 3.0

        // 4. 位置分
        val centerX = points.map { it.x }.average()
        val centerY = points.map { it.y }.average()
        val dx = abs(centerX - imgWidth / 2.0) / (imgWidth / 2.0)
        val dy = abs(centerY - imgHeight / 2.0) / (imgHeight / 2.0)
        val positionScore = 1.0 - (dx + dy) * 0.5
        score += positionScore * 0.8

        // 5. 宽高比得分
        // 🔴 原来给 0.7~1.5（接近正方形）最高分，对「投影幕 / 笔记本屏」是反的：
        // 屏幕普遍 16:9(1.78) / 16:10(1.6)，而黑板边框、纸张、键盘区这些干扰
        // 项反而更接近正方形。真机日志里被选中的候选 aspectRatio=0.98（正方），
        // 真正那块屏幕被压到 0.7 分。改为对 16:9/16:10 加权，同时保留竖屏
        // 屏幕（0.55~0.8）的合理分数。
        val sorted = orderPoints(points.map { Point(it.x, it.y) }.toTypedArray())
        val w = max(distance(sorted[0], sorted[1]), distance(sorted[2], sorted[3]))
        val h = max(distance(sorted[0], sorted[3]), distance(sorted[1], sorted[2]))
        val aspectRatio = if (h > 0) w / h else 0.0
        val aspectScore = when {
            aspectRatio in 1.3..2.2 -> 1.0   // 16:9 / 16:10 横屏幕
            aspectRatio in 1.0..1.3 || aspectRatio in 2.2..2.7 -> 0.75
            aspectRatio in 0.55..0.80 -> 0.6 // 竖屏屏幕
            aspectRatio in 0.80..1.0 -> 0.45 // 接近正方形：多为干扰项
            aspectRatio in 0.3..0.55 -> 0.25
            else -> 0.1
        }
        score += aspectScore * 1.8

        // 6. 边缘覆盖分
        val edgeCoverageScore = scoreEdgeCoverage(points, imgWidth, imgHeight)
        score += edgeCoverageScore * 0.8

        // 7. 透视畸变合理性
        val perspectiveScore = scorePerspectiveDistortion(points)
        score += perspectiveScore * 0.5

        // 8. 亮度先验：投影幕 / 笔记本屏普遍明显亮于环境（教室墙面、桌面、人）。
        //    这是最便宜也最有效的判别项 —— 真机里大量失败候选是墙缝、桌沿、键盘区，
        //    它们在几何上都能凑出四边形，但都比屏幕暗得多。
        if (grayMean > 1.0) {
            val inside = meanBrightnessInsideQuad(gray, sorted)
            val ratio = inside / grayMean
            val brightnessScore = ((ratio - 1.0) / 0.6).coerceIn(0.0, 1.0)
            score += brightnessScore * 1.2
        }

        return score
    }

    /**
     * 用四边形内部 6x6 采样点的平均灰度近似「这块区域有多亮」。
     *
     * 不走 `Core.mean(gray, mask)` 建掩膜：候选有几十个，每个都 fillPoly 一次太慢，
     * 而判断「亮 vs 不亮」这个量级用 25 个双线性采样点足够。
     *
     * @param sorted 已按 TL→TR→BR→BL 排序的四个角点
     */
    private fun meanBrightnessInsideQuad(gray: Mat, sorted: Array<Point>): Double {
        if (gray.empty() || sorted.size != 4) return 0.0
        var sum = 0.0
        var n = 0
        val steps = 6
        for (i in 1 until steps) {
            for (j in 1 until steps) {
                val u = i.toDouble() / steps
                val v = j.toDouble() / steps
                val x = (1 - u) * (1 - v) * sorted[0].x + u * (1 - v) * sorted[1].x +
                    u * v * sorted[2].x + (1 - u) * v * sorted[3].x
                val y = (1 - u) * (1 - v) * sorted[0].y + u * (1 - v) * sorted[1].y +
                    u * v * sorted[2].y + (1 - u) * v * sorted[3].y
                val px = x.toInt().coerceIn(0, gray.cols() - 1)
                val py = y.toInt().coerceIn(0, gray.rows() - 1)
                sum += gray.get(py, px)[0]
                n++
            }
        }
        return if (n > 0) sum / n else 0.0
    }

    /**
     * 检查四边形是否凸
     */
    private fun isConvexQuad(points: Array<Point>): Boolean {
        if (points.size != 4) return false
        val mat = MatOfPoint2f(*points)
        val result = Imgproc.isContourConvex(MatOfPoint(*points.map { org.opencv.core.Point(it.x, it.y) }.toTypedArray()))
        return result
    }

    /**
     * 角点质量评分（soft scoring，不会 hard-zero）
     */
    private fun scoreCornerAngles(points: Array<Point>): Double {
        val sorted = orderPoints(points.map { Point(it.x, it.y) }.toTypedArray())
        val angles = doubleArrayOf(
            computeAngle(sorted[0], sorted[1], sorted[3]),
            computeAngle(sorted[1], sorted[2], sorted[0]),
            computeAngle(sorted[2], sorted[3], sorted[1]),
            computeAngle(sorted[3], sorted[0], sorted[2])
        )

        var totalScore = 0.0
        for (angle in angles) {
            val angleDeg = Math.toDegrees(angle)
            // 使用 soft scoring：离 90° 越远分越低，但不直接拒绝
            val deviation = abs(angleDeg - 90.0) / 90.0
            val individualScore = (1.0 - deviation).coerceIn(0.0, 1.0)
            totalScore += individualScore
        }
        return totalScore / 4.0
    }

    private fun computeAngle(p1: Point, p2: Point, p3: Point): Double {
        val v1x = p1.x - p2.x
        val v1y = p1.y - p2.y
        val v2x = p3.x - p2.x
        val v2y = p3.y - p2.y
        val dot = v1x * v2x + v1y * v2y
        val mag1 = sqrt(v1x * v1x + v1y * v1y)
        val mag2 = sqrt(v2x * v2x + v2y * v2y)
        if (mag1 < 1e-6 || mag2 < 1e-6) return 0.0
        val cosAngle = (dot / (mag1 * mag2)).coerceIn(-1.0, 1.0)
        return Math.acos(cosAngle)
    }

    /**
     * 边缘覆盖评分（放宽，允许边缘靠近图像边界）
     */
    private fun scoreEdgeCoverage(points: Array<Point>, imgWidth: Int, imgHeight: Int): Double {
        val sorted = orderPoints(points.map { Point(it.x, it.y) }.toTypedArray())
        val margin = 5.0  // 放宽到 5px

        // 检查是否有点超出图像范围
        val allInsideOrNear = sorted.all { p ->
            p.x >= -margin && p.x <= imgWidth + margin &&
            p.y >= -margin && p.y <= imgHeight + margin
        }
        if (!allInsideOrNear) return 0.0

        val minX = sorted.minOf { it.x }.coerceAtLeast(0.0)
        val maxX = sorted.maxOf { it.x }.coerceAtMost(imgWidth.toDouble())
        val minY = sorted.minOf { it.y }.coerceAtLeast(0.0)
        val maxY = sorted.maxOf { it.y }.coerceAtMost(imgHeight.toDouble())
        val quadWidth = maxX - minX
        val quadHeight = maxY - minY

        val widthRatio = quadWidth / imgWidth
        val heightRatio = quadHeight / imgHeight

        return when {
            widthRatio > 0.25 && heightRatio > 0.15 -> 1.0
            widthRatio > 0.15 && heightRatio > 0.10 -> 0.6
            widthRatio > 0.08 && heightRatio > 0.05 -> 0.3
            else -> 0.1
        }
    }

    /**
     * 透视畸变合理性评分
     */
    private fun scorePerspectiveDistortion(points: Array<Point>): Double {
        val sorted = orderPoints(points.map { Point(it.x, it.y) }.toTypedArray())
        val topW = distance(sorted[0], sorted[1])
        val bottomW = distance(sorted[2], sorted[3])
        val leftH = distance(sorted[0], sorted[3])
        val rightH = distance(sorted[1], sorted[2])

        if (topW < 1 || bottomW < 1 || leftH < 1 || rightH < 1) return 0.0

        // 上下边比率（越接近 1 越好）
        val hRatio = if (topW > bottomW) bottomW / topW else topW / bottomW
        // 左右边比率
        val vRatio = if (leftH > rightH) rightH / leftH else leftH / rightH

        val avgRatio = (hRatio + vRatio) / 2.0
        return when {
            avgRatio > 0.85 -> 1.0
            avgRatio > 0.6 -> 0.7
            avgRatio > 0.4 -> 0.4
            else -> 0.1
        }
    }

    /**
     * 计算两条线段的交点
     */
    private fun intersectLines(l1: LineSegment, l2: LineSegment): Point {
        val x1 = l1.start.x; val y1 = l1.start.y
        val x2 = l1.end.x;   val y2 = l1.end.y
        val x3 = l2.start.x; val y3 = l2.start.y
        val x4 = l2.end.x;   val y4 = l2.end.y

        val denom = (x1 - x2) * (y3 - y4) - (y1 - y2) * (x3 - x4)
        if (abs(denom) < 1e-10) {
            // 平行线，取中点
            return Point((x1 + x2 + x3 + x4) / 4.0, (y1 + y2 + y3 + y4) / 4.0)
        }
        val px = ((x1 * y2 - y1 * x2) * (x3 - x4) - (x1 - x2) * (x3 * y4 - y3 * x4)) / denom
        val py = ((x1 * y2 - y1 * x2) * (y3 - y4) - (y1 - y2) * (x3 * y4 - y3 * x4)) / denom
        return Point(px, py)
    }

    /**
     * 计算四边形面积（使用 Shoelace 公式）
     */
    private fun quadrilateralArea(points: Array<Point>): Double {
        val sorted = orderPoints(points.map { Point(it.x, it.y) }.toTypedArray())
        var area = 0.0
        val n = sorted.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            area += sorted[i].x * sorted[j].y
            area -= sorted[j].x * sorted[i].y
        }
        return abs(area) / 2.0
    }

    private fun enhanceContrast(mat: Mat): Mat {
        try {
            val lab = Mat()
            Imgproc.cvtColor(mat, lab, Imgproc.COLOR_RGB2Lab)

            val channels = mutableListOf<Mat>()
            Core.split(lab, channels)

            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe.apply(channels[0], channels[0])

            Core.merge(channels, lab)

            val result = Mat()
            Imgproc.cvtColor(lab, result, Imgproc.COLOR_Lab2RGB)

            val sharpen = Mat()
            val kernel = Mat(3, 3, CvType.CV_32F).apply {
                put(0, 0, 0.0, -1.0, 0.0)
                put(1, 0, -1.0, 5.0, -1.0)
                put(2, 0, 0.0, -1.0, 0.0)
            }
            Imgproc.filter2D(result, sharpen, -1, kernel)

            lab.release()
            result.release()
            kernel.release()
            channels.forEach { it.release() }

            return sharpen
        } catch (e: Exception) {
            Log.w(TAG, "ENHANCE_FAILED: ${e.message}, returning original")
            return mat
        }
    }

    private fun orderPoints(pts: Array<Point>): Array<Point> {
        val sorted = pts.sortedBy { it.x + it.y }
        val topLeft = sorted[0]
        val bottomRight = sorted[3]
        val mid = pts.filter { it != topLeft && it != bottomRight }.sortedBy { it.x - it.y }
        return arrayOf(topLeft, mid[0], bottomRight, mid[1])
    }

    private fun distance(p1: Point, p2: Point): Double {
        return sqrt((p1.x - p2.x) * (p1.x - p2.x) + (p1.y - p2.y) * (p1.y - p2.y))
    }

    data class QuadCandidate(
        val points: Array<Point>,
        val area: Double,
        val score: Double,
        val areaRatio: Double,
        val contour: MatOfPoint,
        val scale: Double = 1.0,
        val kernelSize: Int = 5,
        val strategy: String = "canny",
        val aspectRatio: Double = 0.0,
        val rectangularity: Double = 0.0,
        val angleScore: Double = 0.0,
        val edgeScore: Double = 0.0
    )

    private data class LineSegment(
        val start: Point,
        val end: Point
    ) {
        fun angle(): Double {
            return Math.atan2(end.y - start.y, end.x - start.x)
        }

        fun length(): Double {
            return sqrt((end.x - start.x) * (end.x - start.x) + (end.y - start.y) * (end.y - start.y))
        }

        fun midX(): Double = (start.x + end.x) / 2.0
        fun midY(): Double = (start.y + end.y) / 2.0
    }
}