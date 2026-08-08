package com.lecturepal.app.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.annotation.RequiresApi
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

@RequiresApi(Build.VERSION_CODES.Q)
class ImagePerspectiveUtil {

    private val TAG = "LecturePal_Perspective"

    fun correctPerspective(inputPath: String, outputPath: String): Boolean {
        return try {
            android.util.Log.d(TAG, "Starting perspective correction: $inputPath")
            
            val srcMat = Imgcodecs.imread(inputPath)
            if (srcMat.empty()) {
                android.util.Log.e(TAG, "Failed to read input image")
                return false
            }

            val gray = Mat()
            val blurred = Mat()
            val edges = Mat()
            
            Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_BGR2GRAY)
            Imgproc.GaussianBlur(gray, blurred, org.opencv.core.Size(5.0, 5.0), 0.0)
            Imgproc.Canny(blurred, edges, 50.0, 150.0)

            val contours = mutableListOf<MatOfPoint>()
            val hierarchy = Mat()
            Imgproc.findContours(edges, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            if (contours.isEmpty()) {
                android.util.Log.w(TAG, "No contours found, using default perspective")
                Imgcodecs.imwrite(outputPath, srcMat)
                return true
            }

            val sortedContours = contours.sortedByDescending { Imgproc.contourArea(it) }
            val largestContour = sortedContours[0]

            val approx = MatOfPoint2f()
            val contourFloat = MatOfPoint2f()
            largestContour.convertTo(contourFloat, CvType.CV_32F)
            
            val epsilon = 0.02 * Imgproc.arcLength(contourFloat, true)
            Imgproc.approxPolyDP(contourFloat, approx, epsilon, true)

            val corners = approx.toArray()
            if (corners.size != 4) {
                android.util.Log.w(TAG, "Detected ${corners.size} corners, expected 4. Using default perspective")
                Imgcodecs.imwrite(outputPath, srcMat)
                return true
            }

            val sortedCorners = sortCorners(corners)
            val dstCorners = calculateDestinationCorners(sortedCorners)

            val srcPoints = MatOfPoint2f(*sortedCorners)
            val dstPoints = MatOfPoint2f(*dstCorners)

            val transformMatrix = Imgproc.getPerspectiveTransform(srcPoints, dstPoints)

            val outputWidth = dstCorners[2].x - dstCorners[0].x
            val outputHeight = dstCorners[2].y - dstCorners[0].y
            val outputMat = Mat(outputHeight.toInt(), outputWidth.toInt(), CvType.CV_8UC3)

            Imgproc.warpPerspective(srcMat, outputMat, transformMatrix, outputMat.size())

            Imgcodecs.imwrite(outputPath, outputMat)
            android.util.Log.d(TAG, "Perspective correction completed: $outputPath")

            srcMat.release()
            gray.release()
            blurred.release()
            edges.release()
            hierarchy.release()
            approx.release()
            contourFloat.release()
            outputMat.release()

            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Perspective correction failed: ${e.message}", e)
            false
        }
    }

    private fun sortCorners(corners: Array<Point>): Array<Point> {
        val sorted = corners.sortedBy { it.x + it.y }
        
        val topLeft = sorted[0]
        val bottomRight = sorted[3]
        
        val remaining = sorted.subList(1, 3).sortedBy { it.x }
        val topRight = remaining[1]
        val bottomLeft = remaining[0]
        
        return arrayOf(topLeft, topRight, bottomRight, bottomLeft)
    }

    private fun calculateDestinationCorners(corners: Array<Point>): Array<Point> {
        val widthTop = distance(corners[0], corners[1])
        val widthBottom = distance(corners[3], corners[2])
        val heightLeft = distance(corners[0], corners[3])
        val heightRight = distance(corners[1], corners[2])

        val maxWidth = maxOf(widthTop, widthBottom)
        val maxHeight = maxOf(heightLeft, heightRight)

        return arrayOf(
            Point(0.0, 0.0),
            Point(maxWidth, 0.0),
            Point(maxWidth, maxHeight),
            Point(0.0, maxHeight)
        )
    }

    private fun distance(p1: Point, p2: Point): Double {
        val dx = p1.x - p2.x
        val dy = p1.y - p2.y
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    fun createBlackPlaceholder(width: Int, height: Int, outputPath: String): Boolean {
        return try {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLACK)

            val outputFile = File(outputPath)
            outputFile.outputStream().use { outputStream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, outputStream)
            }

            bitmap.recycle()
            true
        } catch (e: Exception) {
            LogTrack.e("Failed to create black placeholder", e)
            false
        }
    }

    fun scaleBitmapToFit(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height

        val widthRatio = maxWidth.toFloat() / width
        val heightRatio = maxHeight.toFloat() / height
        val ratio = minOf(widthRatio, heightRatio)

        if (ratio >= 1f) {
            return bitmap
        }

        val newWidth = (width * ratio).toInt()
        val newHeight = (height * ratio).toInt()

        val scaledBitmap = Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        if (scaledBitmap !== bitmap) {
            bitmap.recycle()
        }

        return scaledBitmap
    }

    fun decodeSampledBitmap(path: String, reqWidth: Int, reqHeight: Int): Bitmap {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(path, options)

        options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
        options.inJustDecodeBounds = false

        return BitmapFactory.decodeFile(path, options)
    }

    private fun calculateInSampleSize(
        options: BitmapFactory.Options,
        reqWidth: Int,
        reqHeight: Int
    ): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2

            while ((halfHeight / inSampleSize) >= reqHeight &&
                (halfWidth / inSampleSize) >= reqWidth
            ) {
                inSampleSize *= 2
            }
        }

        return inSampleSize
    }

    fun enhanceDocumentImage(inputPath: String, outputPath: String): Boolean {
        return try {
            android.util.Log.d(TAG, "Enhancing document image: $inputPath")
            
            val srcMat = Imgcodecs.imread(inputPath)
            if (srcMat.empty()) {
                android.util.Log.e(TAG, "Failed to read input image")
                return false
            }

            val gray = Mat()
            Imgproc.cvtColor(srcMat, gray, Imgproc.COLOR_BGR2GRAY)

            val enhanced = Mat()
            Imgproc.equalizeHist(gray, enhanced)

            Imgcodecs.imwrite(outputPath, enhanced)

            srcMat.release()
            gray.release()
            enhanced.release()

            android.util.Log.d(TAG, "Document enhancement completed: $outputPath")
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Document enhancement failed: ${e.message}", e)
            false
        }
    }
}