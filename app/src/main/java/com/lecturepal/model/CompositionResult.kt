package com.lecturepal.model

/**
 * 视频合成结果
 */
data class CompositionResult(
    val videoPath: String,
    val durationMs: Long,
    val success: Boolean,
    val errorMessage: String? = null
)