package com.lecturepal.app.domain.model

data class CaptureImage(
    val captureId: String,
    val lectureId: String,
    val imagePath: String,
    val audioTimestampUs: Long,
    val correctedImagePath: String?,
    val orderIndex: Int,
    val createTime: Long
)