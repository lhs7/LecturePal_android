package com.lecturepal.model

/**
 * PPT幻灯片记录数据模型
 * 关联到音频时间轴
 */
data class SlideRecord(
    val id: String,
    val lectureId: String,
    val imagePath: String,
    val captureTime: Long,
    val audioTimestamp: Long
)