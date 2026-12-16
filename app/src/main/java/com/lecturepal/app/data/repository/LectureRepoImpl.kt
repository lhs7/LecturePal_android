package com.lecturepal.app.data.repository

import android.content.Context
import com.lecturepal.app.core.DispatcherProvider
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.entity.AudioSliceEntity
import com.lecturepal.app.data.local.entity.CaptureImageEntity
import com.lecturepal.app.data.local.entity.LectureSessionEntity
import com.lecturepal.app.data.local.entity.SubtitleEntity
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureFullData
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ILectureRepo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

class LectureRepoImpl @Inject constructor(
    private val database: LectureDatabase,
    private val dispatcherProvider: DispatcherProvider,
    @ApplicationContext private val context: Context
) : ILectureRepo {

    override fun getAllSessions(): Flow<List<LectureSession>> {
        return database.lectureSessionDao().getAllSessions().map { list ->
            list.map { it.toDomain() }
        }
    }

    override fun getCompletedSessions(): Flow<List<LectureSession>> {
        return database.lectureSessionDao().getCompletedSessions().map { list ->
            list.map { it.toDomain() }
        }
    }

    override suspend fun getSessionById(id: String): Result<LectureSession> {
        return try {
            withContext(dispatcherProvider.io) {
                val entity = database.lectureSessionDao().getSessionById(id)
                entity?.let {
                    Result.success(it.toDomain(), "查询成功")
                } ?: Result.failure(404, "会话不存在")
            }
        } catch (e: Exception) {
            LogTrack.e("getSessionById error: ${e.message}", e)
            Result.failure(500, "数据库查询失败: ${e.message}")
        }
    }

    override suspend fun getFullSessionData(sessionId: String): Result<LectureFullData> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessionEntity = database.lectureSessionDao().getSessionById(sessionId)
                sessionEntity?.let { session ->
                    val images = database.captureImageDao().getImagesByLectureId(sessionId).map { it.toDomain() }
                    val audioSlices = database.audioSliceDao().getSlicesByLectureId(sessionId).map { it.toDomain() }
                    val subtitles = database.subtitleDao().getSubtitlesByLectureId(sessionId).map { it.toDomain() }
                    Result.success(
                        LectureFullData(
                            session = session.toDomain(),
                            images = images,
                            audioSlices = audioSlices,
                            subtitles = subtitles
                        ),
                        "查询成功"
                    )
                } ?: Result.failure(404, "会话不存在")
            }
        } catch (e: Exception) {
            LogTrack.e("getFullSessionData error: ${e.message}", e)
            Result.failure(500, "数据库查询失败: ${e.message}")
        }
    }

    override suspend fun saveSession(session: LectureSession): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().upsertSession(session.toEntity())
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("saveSession error: ${e.message}", e)
            Result.failure(500, "保存失败: ${e.message}")
        }
    }

    /**
     * 删除讲座（含磁盘产物）。
     *
     * 🔴 必须连文件一起删。此前这里只调 `deleteSessionById`，而真正删目录的
     * [deleteSessionWithFiles] 全仓零调用方 —— 每删一场讲座，`files/lecture/{id}/`
     * 下的原片 + 成片 + 矫正图（实测数百 MB）原样留在磁盘上，存储只增不减，
     * 用户只能「清除 App 数据」才能回收。
     */
    override suspend fun updateTitle(id: String, title: String): Result<LectureSession> {
        return try {
            withContext(dispatcherProvider.io) {
                val affected = database.lectureSessionDao().updateTitle(id, title)
                if (affected <= 0) {
                    Result.failure(404, "会话不存在")
                } else {
                    val entity = database.lectureSessionDao().getSessionById(id)
                        ?: return@withContext Result.failure(404, "会话不存在")
                    Result.success(entity.toDomain(), "更新成功")
                }
            }
        } catch (e: Exception) {
            LogTrack.e("updateTitle error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun deleteSession(id: String): Result<Unit> = deleteSessionWithFiles(id)

    override suspend fun deleteSessionWithFiles(id: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessionDir = File(context.filesDir, "lecture/$id")
                if (sessionDir.exists() && !sessionDir.deleteRecursively()) {
                    // 文件删不掉不阻塞 DB 删除：否则用户会看到「删除失败」但目录还在。
                    LogTrack.e("deleteSessionWithFiles: 目录删除失败 id=$id path=${sessionDir.absolutePath}")
                }
                // ai_results 没有 FK 约束（capture_images / audio_slices / subtitles 都有
                // ON DELETE CASCADE），必须显式清理，否则删完课 AI 结果行永久残留。
                database.aiResultDao().deleteResultsByLectureId(id)
                database.lectureSessionDao().deleteSessionById(id)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("deleteSessionWithFiles error: ${e.message}", e)
            Result.failure(500, "删除失败: ${e.message}")
        }
    }

    override suspend fun updateVideoPath(id: String, videoPath: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateVideoPath(id, videoPath)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateVideoPath error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateSummary(id: String, summaryText: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateSummary(id, summaryText)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateSummary error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateProcessingStatus(id: String, status: String, error: String, errorCode: Int): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateProcessingStatus(id, status, error, errorCode)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateProcessingStatus error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateProcessingProgress(id, progress, stage, detail)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateProcessingProgress error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateProcessingState(
        id: String,
        status: String?,
        progress: Int?,
        stage: String?,
        stageDetail: String?,
        transcriptionState: String?,
        aiState: String?
    ): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateProcessingState(
                    id, status, progress, stage, stageDetail, transcriptionState, aiState
                )
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateProcessingState error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateSubtitleFiles(
        id: String,
        srtPath: String,
        vttPath: String,
        cueCount: Int
    ): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateSubtitleFiles(id, srtPath, vttPath, cueCount)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateSubtitleFiles error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun getProcessingSessions(): Result<List<LectureSession>> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessions = database.lectureSessionDao().getProcessingSessions().map { it.toDomain() }
                Result.success(sessions, "查询成功")
            }
        } catch (e: Exception) {
            LogTrack.e("getProcessingSessions error: ${e.message}", e)
            Result.failure(500, "查询失败: ${e.message}")
        }
    }

    override suspend fun getFailedSessions(): Result<List<LectureSession>> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessions = database.lectureSessionDao().getFailedSessions().map { it.toDomain() }
                Result.success(sessions, "查询成功")
            }
        } catch (e: Exception) {
            LogTrack.e("getFailedSessions error: ${e.message}", e)
            Result.failure(500, "查询失败: ${e.message}")
        }
    }

    override suspend fun getInterruptedSessions(): Result<List<LectureSession>> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessions = database.lectureSessionDao().getInterruptedSessions().map { it.toDomain() }
                Result.success(sessions, "查询成功")
            }
        } catch (e: Exception) {
            LogTrack.e("getInterruptedSessions error: ${e.message}", e)
            Result.failure(500, "查询失败: ${e.message}")
        }
    }

    override suspend fun insertCaptureImages(images: List<CaptureImage>): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                val entities = images.map { it.toEntity() }
                database.captureImageDao().upsertImages(entities)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("insertCaptureImages error: ${e.message}", e)
            Result.failure(500, "保存失败: ${e.message}")
        }
    }

    override suspend fun insertSubtitles(subtitles: List<Subtitle>): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                val entities = subtitles.map { it.toEntity() }
                database.subtitleDao().upsertSubtitles(entities)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("insertSubtitles error: ${e.message}", e)
            Result.failure(500, "保存失败: ${e.message}")
        }
    }

    override suspend fun updateCaptureImageCorrectedPath(captureId: String, correctedPath: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.captureImageDao().updateCorrectedPath(captureId, correctedPath)
                Result.success()
            }
        } catch (e: Exception) {
            LogTrack.e("updateCaptureImageCorrectedPath error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun getCaptureImages(sessionId: String): Result<List<CaptureImage>> {
        return try {
            withContext(dispatcherProvider.io) {
                val images = database.captureImageDao().getImagesByLectureId(sessionId).map { it.toDomain() }
                Result.success(images, "查询成功")
            }
        } catch (e: Exception) {
            LogTrack.e("getCaptureImages error: ${e.message}", e)
            Result.failure(500, "查询失败: ${e.message}")
        }
    }

    override suspend fun getSubtitles(sessionId: String): Result<List<Subtitle>> {
        return try {
            withContext(dispatcherProvider.io) {
                val subtitles = database.subtitleDao().getSubtitlesByLectureId(sessionId).map { it.toDomain() }
                Result.success(subtitles, "查询成功")
            }
        } catch (e: Exception) {
            LogTrack.e("getSubtitles error: ${e.message}", e)
            Result.failure(500, "查询失败: ${e.message}")
        }
    }

    private fun LectureSessionEntity.toDomain(): LectureSession {
        return LectureSession(
            lectureId = lectureId,
            title = title,
            durationMs = durationMs,
            startTime = startTime,
            endTime = endTime,
            audioPath = audioPath,
            videoPath = videoPath,
            imageCount = imageCount,
            summaryText = summaryText,
            isCompleted = isCompleted,
            isVideoGenerated = isVideoGenerated,
            processingStatus = processingStatus,
            processingProgress = processingProgress,
            processingStage = processingStage,
            processingStageDetail = processingStageDetail,
            lastError = lastError,
            errorCode = errorCode,
            createTime = createTime,
            recordingState = recordingState,
            pptState = pptState,
            transcriptionState = transcriptionState,
            aiState = aiState,
            subtitleSrtPath = subtitleSrtPath,
            subtitleVttPath = subtitleVttPath,
            subtitleCueCount = subtitleCueCount
        )
    }

    private fun LectureSession.toEntity(): LectureSessionEntity {
        return LectureSessionEntity(
            lectureId = lectureId,
            title = title,
            durationMs = durationMs,
            startTime = startTime,
            endTime = endTime,
            audioPath = audioPath,
            videoPath = videoPath,
            imageCount = imageCount,
            summaryText = summaryText,
            isCompleted = isCompleted,
            isVideoGenerated = isVideoGenerated,
            processingStatus = processingStatus,
            processingProgress = processingProgress,
            processingStage = processingStage,
            processingStageDetail = processingStageDetail,
            lastError = lastError,
            errorCode = errorCode,
            createTime = createTime,
            recordingState = recordingState,
            pptState = pptState,
            transcriptionState = transcriptionState,
            aiState = aiState,
            subtitleSrtPath = subtitleSrtPath,
            subtitleVttPath = subtitleVttPath,
            subtitleCueCount = subtitleCueCount
        )
    }

    private fun CaptureImageEntity.toDomain(): CaptureImage {
        return CaptureImage(
            captureId = captureId,
            lectureId = lectureId,
            imagePath = imagePath,
            audioTimestampUs = audioTimestampUs,
            correctedImagePath = correctedImagePath,
            orderIndex = orderIndex,
            createTime = createTime,
            correctionStatus = correctionStatus,
            correctionMode = correctionMode,
            sessionRelativeMs = sessionRelativeMs,
            galleryUri = galleryUri
        )
    }

    private fun CaptureImage.toEntity(): CaptureImageEntity {
        return CaptureImageEntity(
            captureId = captureId,
            lectureId = lectureId,
            imagePath = imagePath,
            audioTimestampUs = audioTimestampUs,
            correctedImagePath = correctedImagePath,
            orderIndex = orderIndex,
            createTime = createTime,
            correctionStatus = correctionStatus,
            correctionMode = correctionMode,
            sessionRelativeMs = sessionRelativeMs,
            galleryUri = galleryUri
        )
    }

    private fun AudioSliceEntity.toDomain(): AudioSlice {
        return AudioSlice(
            sliceId = sliceId,
            lectureId = lectureId,
            slicePath = slicePath,
            startTimeUs = startTimeUs,
            endTimeUs = endTimeUs,
            durationUs = durationUs,
            isProcessed = isProcessed,
            createTime = createTime
        )
    }

    private fun SubtitleEntity.toDomain(): Subtitle {
        return Subtitle(
            subtitleId = subtitleId,
            lectureId = lectureId,
            text = text,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            confidence = confidence,
            orderIndex = orderIndex,
            createTime = createTime
        )
    }

    private fun Subtitle.toEntity(): SubtitleEntity {
        return SubtitleEntity(
            subtitleId = subtitleId,
            lectureId = lectureId,
            text = text,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            confidence = confidence,
            orderIndex = orderIndex,
            createTime = createTime
        )
    }
}