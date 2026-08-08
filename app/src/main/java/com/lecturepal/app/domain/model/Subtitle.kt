package com.lecturepal.app.domain.model

data class Subtitle(
    val subtitleId: String,
    val lectureId: String,
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val confidence: Float,
    val orderIndex: Int,
    val createTime: Long
)