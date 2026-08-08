package com.lecturepal.app.domain.repository

import com.lecturepal.app.domain.model.AudioSlice

interface IAudioSliceRepo {
    suspend fun sliceAudio(inputAudioPath: String, lectureId: String, startTimeMs: Long, endTimeMs: Long): AudioSlice
    suspend fun sliceAudioIntoSegments(inputAudioPath: String, lectureId: String, segmentDurationMs: Long): List<AudioSlice>
    suspend fun getSlicesByLectureId(lectureId: String): List<AudioSlice>
    suspend fun getSliceById(id: String): AudioSlice?
    suspend fun saveSlice(slice: AudioSlice)
    suspend fun deleteSlice(id: String)
    suspend fun deleteSlicesByLectureId(lectureId: String)
    suspend fun updateProcessedStatus(id: String, processed: Boolean)
    suspend fun countSlicesByLectureId(lectureId: String): Int
}