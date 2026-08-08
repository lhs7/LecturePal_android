package com.lecturepal.app.domain.model

data class AudioSlice(
    val sliceId: String,
    val lectureId: String,
    val slicePath: String,
    val startTimeUs: Long,
    val endTimeUs: Long,
    val durationUs: Long,
    val isProcessed: Boolean,
    val createTime: Long
)