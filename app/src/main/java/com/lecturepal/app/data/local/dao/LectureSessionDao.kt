package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.LectureSessionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LectureSessionDao {

    @Query("SELECT * FROM lecture_sessions ORDER BY createTime DESC")
    fun getAllSessions(): Flow<List<LectureSessionEntity>>

    @Query("SELECT * FROM lecture_sessions WHERE lectureId = :id")
    suspend fun getSessionById(id: String): LectureSessionEntity?

    /**
     * 按标题搜索讲座（跨讲座搜索页用）。
     *
     * 转义规则与 [SubtitleDao.searchSubtitles] 一致：`%` / `_` / `\` 必须当普通
     * 字符处理。个人 App 的讲座量级下 `LIKE '%q%'` 全表扫描足够快，不为此引入 FTS 表
     * （那要额外的触发器 + 迁移，收益不成比例）。
     */
    @Query(
        """
        SELECT * FROM lecture_sessions
        WHERE title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
        ORDER BY startTime DESC
        LIMIT :limit
        """
    )
    suspend fun searchByTitle(escapedQuery: String, limit: Int): List<LectureSessionEntity>

    @Upsert
    suspend fun upsertSession(session: LectureSessionEntity)

    @Query("DELETE FROM lecture_sessions WHERE lectureId = :id")
    suspend fun deleteSessionById(id: String)

    // 视频合成完成后回写：不仅更新路径，还标记 isVideoGenerated=1、isCompleted=1，
    // 这样播放页的"播放视频"按钮和完成判定都能立即生效。
    @Query("UPDATE lecture_sessions SET videoPath = :videoPath, isVideoGenerated = 1, isCompleted = 1 WHERE lectureId = :id")
    suspend fun updateVideoPath(id: String, videoPath: String)

    @Query("UPDATE lecture_sessions SET summaryText = :summaryText, isCompleted = 1 WHERE lectureId = :id")
    suspend fun updateSummary(id: String, summaryText: String)

    /**
     * 定向改名 —— 只动 title 一列。
     *
     * 旧实现改名走「getSessionById → copy(title) → upsertSession」的整行写回：
     * 若此时合成服务正在回写 videoPath / 进度字段，改名会用读到的旧值把对方刚写入的
     * 结果冲掉（last-writer-wins），用户看到「合成完成了却没有视频」。
     * 返回受影响行数，0 表示会话不存在。
     */
    @Query("UPDATE lecture_sessions SET title = :title WHERE lectureId = :id")
    suspend fun updateTitle(id: String, title: String): Int

    /**
     * 只更新字幕产物路径，不动 subtitleCueCount。
     *
     * 用于 [com.lecturepal.app.data.local.LegacySubtitleDirMigration] 搬迁老字幕文件：
     * 那种场景下字幕条数没变，重写 cueCount 反而要先把整行读出来。
     */
    @Query("UPDATE lecture_sessions SET subtitleSrtPath = :srtPath, subtitleVttPath = :vttPath WHERE lectureId = :id")
    suspend fun updateSubtitlePaths(id: String, srtPath: String?, vttPath: String?)

    /**
     * 状态自愈：AI 后来分析成功了，但整场状态还停在「AI 分析失败」。
     *
     * Worker 那一步 AI 失败会写 `PROCESSING_PARTIAL_AI_FAILED`；用户在分析页点
     * 「重新分析」成功后只改了 `aiState`，整场状态没人回写，于是首页写「部分完成」、
     * 详情页状态卡写「AI 分析 已完成」，两句话互相打脸（实机 40e1f5a6）。
     * 只动「状态是 AI 失败 且 aiState 是 SUCCESS」的行，幂等，启动时跑一次即可。
     */
    @Query(
        "UPDATE lecture_sessions SET processingStatus = :newStatus, processingProgress = 100, " +
            "processingStage = 'COMPLETED', processingStageDetail = '处理完成' " +
            "WHERE processingStatus = :fromStatus AND aiState = :aiState"
    )
    suspend fun healProcessingStatus(fromStatus: String, newStatus: String, aiState: String): Int

    /**
     * 字幕文件仍指向旧共享目录（`files/subtitles/`）的会话。
     *
     * 旧 Worker 把 SRT/VTT 写在共享目录、文件名只带 lectureId 前 8 位，删课清不掉。
     * 新写入早已落在会话目录，这里只负责把历史数据搬过去。
     */
    @Query(
        """
        SELECT * FROM lecture_sessions
        WHERE subtitleSrtPath LIKE '%/files/subtitles/%'
           OR subtitleVttPath LIKE '%/files/subtitles/%'
        """
    )
    suspend fun getSessionsWithLegacySubtitlePaths(): List<LectureSessionEntity>

    /** 全部会话 id —— 孤儿目录清理用（判断 `files/lecture/{id}/` 是否还有主人）。 */
    @Query("SELECT lectureId FROM lecture_sessions")
    suspend fun getAllSessionIds(): List<String>

    @Query("UPDATE lecture_sessions SET processingProgress = :progress, processingStage = :stage, processingStageDetail = :detail WHERE lectureId = :id")
    suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String = "")

    /**
     * 定向更新处理状态 —— 单条原子 UPDATE，替代"读整行 → copy → 整行写回"。
     *
     * 之前的实现在 Worker 里 getSessionById → copy → upsertSession，会把整行覆盖，
     * 与 RecordViewModel 的 WorkInfo 观察者并发写 processingProgress/processingStage 时
     * 发生 last-writer-wins 覆盖，把对方刚写入的值冲掉。
     *
     * 传 null 表示该字段保持原值不变（由 COALESCE 处理）。
     */
    @Query(
        "UPDATE lecture_sessions SET " +
            "processingStatus = COALESCE(:status, processingStatus), " +
            "processingProgress = COALESCE(:progress, processingProgress), " +
            "processingStage = COALESCE(:stage, processingStage), " +
            "processingStageDetail = COALESCE(:stageDetail, processingStageDetail), " +
            "transcriptionState = COALESCE(:transcriptionState, transcriptionState), " +
            "aiState = COALESCE(:aiState, aiState) " +
            "WHERE lectureId = :id"
    )
    suspend fun updateProcessingState(
        id: String,
        status: String?,
        progress: Int?,
        stage: String?,
        stageDetail: String?,
        transcriptionState: String?,
        aiState: String?
    )

    /** 定向更新字幕产物路径 —— 单条原子 UPDATE，避免整行覆盖。 */
    @Query(
        "UPDATE lecture_sessions SET " +
            "subtitleSrtPath = :srtPath, subtitleVttPath = :vttPath, subtitleCueCount = :cueCount " +
            "WHERE lectureId = :id"
    )
    suspend fun updateSubtitleFiles(
        id: String,
        srtPath: String,
        vttPath: String,
        cueCount: Int
    )

    // 这些 SQL 字面量必须与 LectureSession.ProcessingStatus 常量保持一致。
    // 原实现只查 'PROCESSING_IN_PROGRESS'，但代码里从未写入过该值（实际写入的是
    // 'PROCESSING_PENDING'），导致这两个查询恒为空、中断恢复流程失效。

    /** 尚未处理完成的会话（等待 Worker 或正在处理） */
    @Query("SELECT * FROM lecture_sessions WHERE processingStatus IN ('PROCESSING_PENDING', 'PROCESSING_IN_PROGRESS')")
    suspend fun getProcessingSessions(): List<LectureSessionEntity>

    @Query("SELECT * FROM lecture_sessions WHERE processingStatus = 'PROCESSING_FAILED'")
    suspend fun getFailedSessions(): List<LectureSessionEntity>

    /**
     * 被中断、需要重试的会话（崩溃时留在非终态，或上次处理失败）。
     * 对应 [LectureSession.ProcessingStatus.RECOVERABLE]。
     *
     * 移除了原实现的 `AND isCompleted = 0`：stopRecording() 在写入 PROCESSING_PENDING
     * 的同时就置 isCompleted = 1（isCompleted 表示"录制已结束"，不是"处理已完成"），
     * 于是这个查询永远返回空集，中断恢复路径完全失效 —— 会话中途被杀后永不重试。
     */
    @Query("SELECT * FROM lecture_sessions WHERE processingStatus IN ('PROCESSING_PENDING', 'PROCESSING_IN_PROGRESS', 'PROCESSING_FAILED')")
    suspend fun getInterruptedSessions(): List<LectureSessionEntity>
}