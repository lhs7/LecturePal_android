package com.lecturepal.app.data.repository

import com.lecturepal.app.data.local.AudioRecordDataSource
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import javax.inject.Inject

class AudioRecordRepoImpl @Inject constructor(
    private val audioRecordDataSource: AudioRecordDataSource
) : IAudioRecordRepo {

    override suspend fun startRecording(lectureId: String): String {
        return audioRecordDataSource.startRecording(lectureId)
    }

    override suspend fun stopRecording(): String {
        return audioRecordDataSource.stopRecording()
    }

    override suspend fun pauseRecording() {
        audioRecordDataSource.pauseRecording()
    }

    override suspend fun resumeRecording() {
        audioRecordDataSource.resumeRecording()
    }

    override fun isRecording(): Boolean {
        return audioRecordDataSource.isRecording()
    }

    override fun getCurrentRecordingOffsetUs(): Long {
        return audioRecordDataSource.getCurrentRecordingOffsetUs()
    }

    override fun addTimestampAnchor(imagePath: String?): String {
        return audioRecordDataSource.addTimestampAnchor(imagePath)
    }

    override fun hasAudioPermission(): Boolean {
        return audioRecordDataSource.hasAudioPermission()
    }
}