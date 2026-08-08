package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.SubtitleEntity

@Dao
interface SubtitleDao {

    @Query("SELECT * FROM subtitles WHERE lectureId = :lectureId ORDER BY startTimeMs")
    suspend fun getSubtitlesByLectureId(lectureId: String): List<SubtitleEntity>

    @Query("SELECT * FROM subtitles WHERE subtitleId = :id")
    suspend fun getSubtitleById(id: String): SubtitleEntity?

    @Upsert
    suspend fun upsertSubtitle(subtitle: SubtitleEntity)

    @Upsert
    suspend fun upsertSubtitles(subtitles: List<SubtitleEntity>)

    @Query("DELETE FROM subtitles WHERE subtitleId = :id")
    suspend fun deleteSubtitleById(id: String)

    @Query("DELETE FROM subtitles WHERE lectureId = :lectureId")
    suspend fun deleteSubtitlesByLectureId(lectureId: String)

    @Query("SELECT COUNT(*) FROM subtitles WHERE lectureId = :lectureId")
    suspend fun countSubtitlesByLectureId(lectureId: String): Int
}