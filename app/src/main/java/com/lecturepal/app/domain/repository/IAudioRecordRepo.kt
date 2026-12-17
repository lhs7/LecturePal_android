package com.lecturepal.app.domain.repository

interface IAudioRecordRepo {
    suspend fun startRecording(lectureId: String): String
    suspend fun stopRecording(): String
    fun isRecording(): Boolean
    fun getCurrentRecordingOffsetUs(): Long
}
