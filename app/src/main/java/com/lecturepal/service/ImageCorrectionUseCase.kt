package com.lecturepal.service

import android.graphics.Bitmap
import com.lecturepal.model.CorrectedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 图片矫正 UseCase
 *
 * 封装 ImageCorrectionService，提供协程支持的异步调用。
 * 所有 OpenCV 密集计算在 Dispatchers.Default 线程池中执行，
 * 不阻塞 UI 线程。
 */
@Singleton
class ImageCorrectionUseCase @Inject constructor(
    private val correctionService: ImageCorrectionService
) {

    /**
     * 在后台线程执行完整图片矫正流程
     *
     * @param bitmap 原始 Bitmap
     * @return CorrectedImage 矫正结果
     */
    suspend fun execute(bitmap: Bitmap): CorrectedImage = withContext(Dispatchers.Default) {
        correctionService.correct(bitmap)
    }

    /**
     * 在后台线程从文件加载并矫正
     *
     * @param imagePath 图片路径
     * @param maxDimension 最大尺寸限制
     * @return CorrectedImage? 失败返回 null
     */
    suspend fun executeFromFile(
        imagePath: String,
        maxDimension: Int = 1920
    ): CorrectedImage? = withContext(Dispatchers.Default) {
        correctionService.correctFromFile(imagePath, maxDimension)
    }

    /**
     * 仅执行边缘检测（后台线程）
     */
    suspend fun detectDocument(bitmap: Bitmap) = withContext(Dispatchers.Default) {
        correctionService.detectDocument(bitmap)
    }

    /**
     * 仅执行角点检测（后台线程）
     */
    suspend fun findCorners(edgeMat: org.opencv.core.Mat) = withContext(Dispatchers.Default) {
        correctionService.findCorners(edgeMat)
    }

    /**
     * 仅执行透视变换（后台线程）
     */
    suspend fun perspectiveTransform(bitmap: Bitmap, corners: List<org.opencv.core.Point>) =
        withContext(Dispatchers.Default) {
            correctionService.perspectiveTransform(bitmap, corners)
        }

    /**
     * 仅执行图像增强（后台线程）
     */
    suspend fun enhanceImage(bitmap: Bitmap) = withContext(Dispatchers.Default) {
        correctionService.enhanceImage(bitmap)
    }
}