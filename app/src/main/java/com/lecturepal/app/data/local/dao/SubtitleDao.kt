package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.SubtitleEntity

/** 字幕搜索结果行：字幕本体 + 所属讲座的标题/开始时间（避免 N+1 查询）。 */
data class SubtitleSearchRow(
    val subtitleId: String,
    val lectureId: String,
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val confidence: Float,
    val orderIndex: Int,
    val createTime: Long,
    val speakerLabel: String,
    val lectureTitle: String,
    val lectureStartTime: Long
)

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

    @Query("DELETE FROM subtitles WHERE lectureId = :lectureId")
    suspend fun deleteSubtitlesByLectureId(lectureId: String)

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

    /**
     * 跨讲座搜索字幕文本。
     *
     * `ESCAPE '\'` 配合调用方对 `%` / `_` / `\` 的转义：用户搜「50%」时
     * `%` 必须当普通字符，否则会命中任意内容。中文没有大小写，SQLite LIKE
     * 对 ASCII 不区分大小写，正好符合「搜英文术语」的预期。
     */
    @Query(
        """
        SELECT s.subtitleId, s.lectureId, s.text, s.startTimeMs, s.endTimeMs,
               s.confidence, s.orderIndex, s.createTime, s.speakerLabel,
               l.title AS lectureTitle, l.startTime AS lectureStartTime
        FROM subtitles s
        INNER JOIN lecture_sessions l ON l.lectureId = s.lectureId
        WHERE s.text LIKE '%' || :escapedQuery || '%' ESCAPE '\'
        ORDER BY l.startTime DESC, s.startTimeMs ASC
        LIMIT :limit
        """
    )
    suspend fun searchSubtitles(escapedQuery: String, limit: Int): List<SubtitleSearchRow>
}