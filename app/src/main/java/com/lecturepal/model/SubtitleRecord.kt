package com.lecturepal.model

/**
 * 字幕记录数据模型
 */
data class SubtitleRecord(
    val id: String,
    val lectureId: String,
    val text: String,
    val startTime: Long,
    val endTime: Long
)