package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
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

    /**
     * 原子替换某场讲座的全部字幕。
     *
     * Worker 每轮都会生成全新的 subtitleId，删除与插入若不在同一事务，
     * 插入中途异常会留下半空字幕，且旧字幕已丢。
     */
    @Transaction
    suspend fun replaceSubtitlesByLectureId(
        lectureId: String,
        subtitles: List<SubtitleEntity>
    ) {
        deleteSubtitlesByLectureId(lectureId)
        upsertSubtitles(subtitles)
    }
}