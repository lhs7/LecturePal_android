package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.AudioSliceEntity

@Dao
interface AudioSliceDao {

    @Query("SELECT * FROM audio_slices WHERE lectureId = :lectureId ORDER BY startTimeUs")
    suspend fun getSlicesByLectureId(lectureId: String): List<AudioSliceEntity>

    @Upsert
    suspend fun upsertSlice(slice: AudioSliceEntity)

    @Upsert
    suspend fun upsertSlices(slices: List<AudioSliceEntity>)

    @Query("DELETE FROM audio_slices WHERE sliceId = :id")
    suspend fun deleteSliceById(id: String)

    @Query("DELETE FROM audio_slices WHERE lectureId = :lectureId")
    suspend fun deleteSlicesByLectureId(lectureId: String)
}