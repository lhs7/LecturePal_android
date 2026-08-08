package com.lecturepal.model

/**
 * 音频段落数据模型
 * 用于时间轴关联和字幕生成
 */
data class AudioSegment(
    val id: String,
    val lectureId: String,
    val startTime: Long,
    val endTime: Long,
    val filePath: String
)