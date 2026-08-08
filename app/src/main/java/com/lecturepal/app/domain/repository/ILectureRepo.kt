package com.lecturepal.app.domain.repository

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureFullData
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import kotlinx.coroutines.flow.Flow

interface ILectureRepo {
    fun getAllSessions(): Flow<List<LectureSession>>
    fun getCompletedSessions(): Flow<List<LectureSession>>
    suspend fun getSessionById(id: String): Result<LectureSession>
    suspend fun getFullSessionData(sessionId: String): Result<LectureFullData>
    suspend fun saveSession(session: LectureSession): Result<Unit>
    suspend fun deleteSession(id: String): Result<Unit>
    suspend fun deleteSessionWithFiles(id: String): Result<Unit>
    suspend fun updateVideoPath(id: String, videoPath: String): Result<Unit>
    suspend fun updateSummary(id: String, summaryText: String): Result<Unit>
    suspend fun updateProcessingStatus(id: String, status: String, error: String = "", errorCode: Int = 0): Result<Unit>
    suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String = ""): Result<Unit>
    suspend fun getProcessingSessions(): Result<List<LectureSession>>
    suspend fun getFailedSessions(): Result<List<LectureSession>>
    suspend fun getInterruptedSessions(): Result<List<LectureSession>>
    suspend fun insertCaptureImages(images: List<CaptureImage>): Result<Unit>
    suspend fun insertSubtitles(subtitles: List<Subtitle>): Result<Unit>
    suspend fun updateCaptureImageCorrectedPath(captureId: String, correctedPath: String): Result<Unit>
    suspend fun getCaptureImages(sessionId: String): Result<List<CaptureImage>>
    suspend fun getSubtitles(sessionId: String): Result<List<Subtitle>>
}