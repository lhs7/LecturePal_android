package com.lecturepal.app.domain.repository

interface IAudioRecordRepo {
    suspend fun startRecording(lectureId: String): String
    suspend fun stopRecording(): String
    suspend fun pauseRecording()
    suspend fun resumeRecording()
    fun isRecording(): Boolean
    fun getCurrentRecordingOffsetUs(): Long
    fun addTimestampAnchor(imagePath: String? = null): String
    fun hasAudioPermission(): Boolean
}