package com.lecturepal.app.domain.model

data class LectureSession(
    val lectureId: String,
    val title: String,
    val durationMs: Long,
    val startTime: Long,
    val endTime: Long,
    val audioPath: String,
    val videoPath: String?,
    val imageCount: Int,
    val summaryText: String?,
    val isCompleted: Boolean,
    val isVideoGenerated: Boolean,
    val processingStatus: String,
    val processingProgress: Int,
    val processingStage: String,
    val processingStageDetail: String,
    val lastError: String,
    val errorCode: Int,
    val createTime: Long
)