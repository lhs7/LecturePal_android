package com.lecturepal.app.domain.model

data class Subtitle(
    val subtitleId: String,
    val lectureId: String,
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val confidence: Float,
    val orderIndex: Int,
    val createTime: Long,
    /** 说话人标签（离线 diarization 产出，如 "speaker_0"；未分析时为空串）。 */
    val speakerLabel: String = ""
)
