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

    @Upsert
    suspend fun upsertSession(session: LectureSessionEntity)

    @Upsert
    suspend fun upsertSessions(sessions: List<LectureSessionEntity>)

    @Query("DELETE FROM lecture_sessions WHERE lectureId = :id")
    suspend fun deleteSessionById(id: String)

    @Query("DELETE FROM lecture_sessions")
    suspend fun deleteAllSessions()

    @Query("UPDATE lecture_sessions SET videoPath = :videoPath, isVideoGenerated = 1 WHERE lectureId = :id")
    suspend fun updateVideoPath(id: String, videoPath: String)

    @Query("UPDATE lecture_sessions SET summaryText = :summaryText, isCompleted = 1 WHERE lectureId = :id")
    suspend fun updateSummary(id: String, summaryText: String)

    @Query("UPDATE lecture_sessions SET processingStatus = :status, lastError = :error, errorCode = :errorCode WHERE lectureId = :id")
    suspend fun updateProcessingStatus(id: String, status: String, error: String = "", errorCode: Int = 0)

    @Query("UPDATE lecture_sessions SET processingProgress = :progress, processingStage = :stage, processingStageDetail = :detail WHERE lectureId = :id")
    suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String = "")

    @Query("SELECT * FROM lecture_sessions WHERE processingStatus = 'PROCESSING_IN_PROGRESS'")
    suspend fun getProcessingSessions(): List<LectureSessionEntity>

    @Query("SELECT * FROM lecture_sessions WHERE processingStatus = 'PROCESSING_FAILED'")
    suspend fun getFailedSessions(): List<LectureSessionEntity>

    @Query("SELECT * FROM lecture_sessions WHERE processingStatus IN ('PROCESSING_IN_PROGRESS', 'PROCESSING_FAILED') AND isCompleted = 0")
    suspend fun getInterruptedSessions(): List<LectureSessionEntity>

    @Query("UPDATE lecture_sessions SET processingStatus = 'PROCESSING_NONE' WHERE lectureId = :id")
    suspend fun resetProcessingStatus(id: String)

    @Query("UPDATE lecture_sessions SET isCompleted = :completed WHERE lectureId = :id")
    suspend fun updateCompletedStatus(id: String, completed: Boolean)

    @Query("SELECT COUNT(*) FROM lecture_sessions")
    suspend fun countSessions(): Int

    @Query("SELECT * FROM lecture_sessions WHERE isVideoGenerated = 1 ORDER BY createTime DESC")
    fun getCompletedSessions(): Flow<List<LectureSessionEntity>>
}