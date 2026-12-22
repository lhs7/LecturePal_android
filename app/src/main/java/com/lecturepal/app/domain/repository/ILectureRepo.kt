package com.lecturepal.app.domain.repository

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.LectureSession
import kotlinx.coroutines.flow.Flow

interface ILectureRepo {
    fun getAllSessions(): Flow<List<LectureSession>>
    suspend fun getSessionById(id: String): Result<LectureSession>

    /** 按标题搜索讲座（跨讲座搜索页用；转义由实现层负责）。 */
    suspend fun searchSessionsByTitle(query: String, limit: Int = 50): List<LectureSession>
    suspend fun saveSession(session: LectureSession): Result<Unit>
    /**
     * 定向改名（原子 UPDATE，只动 title 一列）。
     *
     * 不要用「getSessionById → copy(title) → saveSession」代替：整行写回会与
     * 并发写入的合成结果/处理进度互相覆盖（last-writer-wins）。
     */
    suspend fun updateTitle(id: String, title: String): Result<LectureSession>
    suspend fun deleteSession(id: String): Result<Unit>

    /**
     * 状态自愈：把「AI 分析失败但 aiState 已 SUCCESS」的会话改回 COMPLETED。
     *
     * 背景见 `LectureSessionDao.healProcessingStatus`。启动期跑一次，幂等，
     * 返回受影响行数。
     */
    suspend fun healPartialAiStatus(): Result<Int>
    suspend fun deleteSessionWithFiles(id: String): Result<Unit>
    suspend fun updateVideoPath(id: String, videoPath: String): Result<Unit>
    suspend fun updateSummary(id: String, summaryText: String): Result<Unit>
    suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String = ""): Result<Unit>

    /**
     * 定向更新处理状态（原子 UPDATE，null 表示保持原值）。
     * 用于替代整行 read-modify-write，避免并发写入时相互覆盖。
     */
    suspend fun updateProcessingState(
        id: String,
        status: String? = null,
        progress: Int? = null,
        stage: String? = null,
        stageDetail: String? = null,
        transcriptionState: String? = null,
        aiState: String? = null
    ): Result<Unit>

    /** 定向更新字幕产物路径（原子 UPDATE） */
    suspend fun updateSubtitleFiles(
        id: String,
        srtPath: String,
        vttPath: String,
        cueCount: Int
    ): Result<Unit>
    suspend fun getProcessingSessions(): Result<List<LectureSession>>
    suspend fun getFailedSessions(): Result<List<LectureSession>>
    suspend fun getInterruptedSessions(): Result<List<LectureSession>>
}