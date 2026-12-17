package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.AiResultEntity
import kotlinx.coroutines.flow.Flow

/**
 * 搜索命中的 AI 笔记行（JOIN 出讲座标题与时间，避免逐条回查）。
 *
 * 摘要与重点都以 JSON/纯文本存在同一张表里，LIKE 直接扫这两列；
 * 关键词是 JSON 数组，同样能被 LIKE 命中（`["矩阵","秩"]`）。
 */
data class AiSearchRow(
    val resultId: String,
    val lectureId: String,
    val summaryText: String,
    val keyPointsJson: String,
    val keywordsJson: String,
    val lectureTitle: String,
    val lectureStartTime: Long,
    val createTime: Long
)

@Dao
interface AiResultDao {

    @Query("SELECT * FROM ai_results WHERE lectureId = :lectureId ORDER BY createTime DESC")
    fun getResultsByLectureId(lectureId: String): Flow<List<AiResultEntity>>

    @Query("SELECT * FROM ai_results WHERE lectureId = :lectureId ORDER BY createTime DESC LIMIT 1")
    suspend fun getLatestResultByLectureId(lectureId: String): AiResultEntity?

    @Upsert
    suspend fun upsertResult(result: AiResultEntity)

    @Query("DELETE FROM ai_results WHERE lectureId = :lectureId")
    suspend fun deleteResultsByLectureId(lectureId: String)

    /**
     * 搜 AI 摘要 / 重点 / 关键词。
     *
     * `ORDER BY l.startTime DESC, a.createTime DESC` 保证同一场讲座的多次分析里
     * 最新的一条排在最前，调用方用 `distinctBy(lectureId)` 即可只留最新。
     */
    @Query(
        """
        SELECT a.resultId, a.lectureId, a.summaryText, a.keyPointsJson, a.keywordsJson,
               l.title AS lectureTitle, l.startTime AS lectureStartTime, a.createTime
        FROM ai_results a
        INNER JOIN lecture_sessions l ON l.lectureId = a.lectureId
        WHERE a.summaryText LIKE '%' || :escapedQuery || '%' ESCAPE '\'
           OR a.keyPointsJson LIKE '%' || :escapedQuery || '%' ESCAPE '\'
           OR a.keywordsJson LIKE '%' || :escapedQuery || '%' ESCAPE '\'
        ORDER BY l.startTime DESC, a.createTime DESC
        LIMIT :limit
        """
    )
    suspend fun searchAiResults(escapedQuery: String, limit: Int): List<AiSearchRow>
}