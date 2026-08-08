package com.lecturepal.app.data.local

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class PerspectiveCorrector {

    private val TAG = "LecturePal_Perspective"

    // OpenCV 已在 LectureApplication.initOpenCV() 中初始化
    // 此处不再重复初始化，避免 init 块中抛出 IllegalStateException

    fun correctPerspective(bitmap: Bitmap): Bitmap {
        android.util.Log.d(TAG, "Starting perspective correction")

        val srcMat = Mat()
        Utils.bitmapToMat(bitmap, srcMat)

        val srcMatGray = Mat()
        Imgproc.cvtColor(srcMat, srcMatGray, Imgproc.COLOR_RGBA2GRAY)

        val edges = Mat()
        Imgproc.Canny(srcMatGray, edges, 50.0, 150.0)

        val contours = mutableListOf<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(edges, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

        val quadPoints = contours.maxByOrNull { Imgproc.contourArea(it) }
            ?.let { cnt ->
                val approx = MatOfPoint2f()
                val cnt2f = MatOfPoint2f(*cnt.toArray())
                Imgproc.approxPolyDP(cnt2f, approx, 0.02 * Imgproc.arcLength(cnt2f, true), true)
                if (approx.total() == 4L) {
                    approx.toArray()
                } else null
            }

        if (quadPoints == null || quadPoints.size < 4) {
            android.util.Log.d(TAG, "No quadrilateral found, returning original")
            srcMat.release()
            srcMatGray.release()
            edges.release()
            hierarchy.release()
            return bitmap
        }

        val sortedPoints = orderPoints(quadPoints.map { Point(it.x, it.y) }.toTypedArray())

        val width = maxOf(
            distance(sortedPoints[0], sortedPoints[1]),
            distance(sortedPoints[2], sortedPoints[3])
        ).toInt()
        val height = maxOf(
            distance(sortedPoints[0], sortedPoints[3]),
            distance(sortedPoints[1], sortedPoints[2])
        ).toInt()

        val dstPoints = arrayOf(
            Point(0.0, 0.0),
            Point(width.toDouble(), 0.0),
            Point(width.toDouble(), height.toDouble()),
            Point(0.0, height.toDouble())
        )

        val srcMatOfPoint = MatOfPoint2f(*sortedPoints)
        val dstMatOfPoint = MatOfPoint2f(*dstPoints)
        val transform = Imgproc.getPerspectiveTransform(srcMatOfPoint, dstMatOfPoint)

        val resultMat = Mat()
        Imgproc.warpPerspective(srcMat, resultMat, transform, Size(width.toDouble(), height.toDouble()))

        val resultBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(resultMat, resultBitmap)

        srcMat.release()
        srcMatGray.release()
        edges.release()
        hierarchy.release()
        resultMat.release()
        srcMatOfPoint.release()
        dstMatOfPoint.release()

        android.util.Log.d(TAG, "Perspective correction completed: ${width}x${height}")
        return resultBitmap
    }

    private fun orderPoints(pts: Array<Point>): Array<Point> {
        val sorted = pts.sortedBy { it.x + it.y }
        val topLeft = sorted[0]
        val bottomRight = sorted[3]
        val mid = pts.filter { it != topLeft && it != bottomRight }.sortedBy { it.x - it.y }
        return arrayOf(topLeft, mid[0], bottomRight, mid[1])
    }

    private fun distance(p1: Point, p2: Point): Double {
        return Math.sqrt((p1.x - p2.x) * (p1.x - p2.x) + (p1.y - p2.y) * (p1.y - p2.y))
    }
}
