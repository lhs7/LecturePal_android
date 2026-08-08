package com.lecturepal.model

/**
 * 讲座会话数据模型
 */
data class LectureSession(
    val id: String,
    val title: String,
    val createTime: Long,
    val duration: Long = 0L,
    val audioPath: String = "",
    val videoPath: String? = null,
    val summary: String? = null,
    val status: LectureStatus = LectureStatus.PENDING
)