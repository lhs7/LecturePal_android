package com.lecturepal.model

import android.graphics.Bitmap

/**
 * 透视矫正后的图片结果
 */
data class CorrectedImage(
    /** 矫正后的 Bitmap */
    val bitmap: Bitmap,
    /** 原始图片宽度 */
    val originalWidth: Int,
    /** 原始图片高度 */
    val originalHeight: Int,
    /** 矫正后的图片宽度 */
    val correctedWidth: Int,
    /** 矫正后的图片高度 */
    val correctedHeight: Int,
    /** 是否成功检测到文档区域 */
    val documentDetected: Boolean,
    /** 处理耗时 (ms) */
    val processingTimeMs: Long
) {
    /** 保存路径，后续由调用方设置 */
    var savedPath: String? = null
}