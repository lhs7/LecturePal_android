package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.AudioSliceEntity

@Dao
interface AudioSliceDao {

    @Query("SELECT * FROM audio_slices WHERE lectureId = :lectureId ORDER BY startTimeUs")
    suspend fun getSlicesByLectureId(lectureId: String): List<AudioSliceEntity>

    @Query("SELECT * FROM audio_slices WHERE sliceId = :id")
    suspend fun getSliceById(id: String): AudioSliceEntity?

    @Upsert
    suspend fun upsertSlice(slice: AudioSliceEntity)

    @Upsert
    suspend fun upsertSlices(slices: List<AudioSliceEntity>)

    @Query("DELETE FROM audio_slices WHERE sliceId = :id")
    suspend fun deleteSliceById(id: String)

    @Query("DELETE FROM audio_slices WHERE lectureId = :lectureId")
    suspend fun deleteSlicesByLectureId(lectureId: String)

    @Query("UPDATE audio_slices SET isProcessed = :processed WHERE sliceId = :id")
    suspend fun updateProcessedStatus(id: String, processed: Boolean)

    @Query("UPDATE audio_slices SET isProcessed = :processed WHERE lectureId = :lectureId")
    suspend fun updateAllProcessedStatus(lectureId: String, processed: Boolean)

    @Query("SELECT COUNT(*) FROM audio_slices WHERE lectureId = :lectureId")
    suspend fun countSlicesByLectureId(lectureId: String): Int

    @Query("SELECT * FROM audio_slices WHERE lectureId = :lectureId AND isProcessed = 0 ORDER BY startTimeUs")
    suspend fun getUnprocessedSlicesByLectureId(lectureId: String): List<AudioSliceEntity>
}