package com.lecturepal.app.domain.model

data class LectureFullData(
    val session: LectureSession,
    val images: List<CaptureImage>,
    val audioSlices: List<AudioSlice>,
    val subtitles: List<Subtitle>
)