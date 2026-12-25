package com.lecturepal.app.data.repository

import android.content.Context
import com.lecturepal.app.core.DispatcherProvider
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.escapeLike
import com.lecturepal.app.data.local.entity.LectureSessionEntity
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.ILectureRepo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * LectureSession 仓储实现。
 *
 * 取消语义：所有挂起方法的 CancellationException 一律透传。取消只表示调用方
 * 不再需要这次读写（页面退出、Worker 被停），不是数据库错误；包装成
 * Result.failure 会让上层把「被取消」显示成「查询失败 / 保存失败」。
 */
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

    override suspend fun getSessionById(id: String): Result<LectureSession> {
        return try {
            withContext(dispatcherProvider.io) {
                val entity = database.lectureSessionDao().getSessionById(id)
                entity?.let {
                    Result.success(it.toDomain(), "查询成功")
                } ?: Result.failure(404, "会话不存在")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("getSessionById error: ${e.message}", e)
            Result.failure(500, "数据库查询失败: ${e.message}")
        }
    }

    override suspend fun searchSessionsByTitle(query: String, limit: Int): List<LectureSession> {
        return withContext(dispatcherProvider.io) {
            val escaped = escapeLike(query)
            database.lectureSessionDao().searchByTitle(escaped, limit).map { it.toDomain() }
        }
    }

    override suspend fun saveSession(session: LectureSession): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().upsertSession(session.toEntity())
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("saveSession error: ${e.message}", e)
            Result.failure(500, "保存失败: ${e.message}")
        }
    }

    /**
     * 删除讲座（含磁盘产物）。
     *
     * 必须连文件一起删。旧实现这里只调 `deleteSessionById`，而真正删目录的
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("updateTitle error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun deleteSession(id: String): Result<Unit> = deleteSessionWithFiles(id)

    override suspend fun healPartialAiStatus(): Result<Int> {
        return try {
            withContext(dispatcherProvider.io) {
                val affected = database.lectureSessionDao().healProcessingStatus(
                    fromStatus = LectureSession.ProcessingStatus.PARTIAL_AI_FAILED,
                    newStatus = LectureSession.ProcessingStatus.COMPLETED,
                    aiState = LectureSession.ProcessingSubState.SUCCESS
                )
                if (affected > 0) {
                    LogTrack.i("healPartialAiStatus: $affected 条会话从「AI 分析失败」改回「已完成」")
                }
                Result.success(affected)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("healPartialAiStatus error: ${e.message}", e)
            Result.failure(500, "状态自愈失败: ${e.message}")
        }
    }

    override suspend fun deleteSessionWithFiles(id: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                val sessionDir = File(context.filesDir, "lecture/$id")
                // 老会话的字幕文件可能仍指向共享目录 files/subtitles/（新版已固定落
                // 会话目录，历史数据由 LegacySubtitleDirMigration 搬迁）。删目录清不到
                // 它们 —— 这里按 DB 里记的绝对路径补删一次，搬迁没跑成也不会漏文件。
                deleteSubtitleFilesOutsideSessionDir(id, sessionDir)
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
        } catch (e: CancellationException) {
            // 取消不包装成删除失败。已删掉的文件不回滚，DB 行仍在，
            // 用户可再删一次；「行在、文件没了」由 MediaFiles.isMediaFileMissing 兜住
            throw e
        } catch (e: Exception) {
            LogTrack.e("deleteSessionWithFiles error: ${e.message}", e)
            Result.failure(500, "删除失败: ${e.message}")
        }
    }

    /**
     * 删掉落在会话目录之外的字幕文件（历史 `files/subtitles/` 布局）。
     *
     * 会话目录内的文件随 `deleteRecursively()` 一起走，重复删只会是空操作，
     * 所以这里只补刀外部的；顺手把清空了的旧共享目录一起删掉。
     */
    private suspend fun deleteSubtitleFilesOutsideSessionDir(lectureId: String, sessionDir: File) {
        val session = database.lectureSessionDao().getSessionById(lectureId) ?: return
        val sessionPrefix = sessionDir.absolutePath + File.separator
        var touchedLegacyDir = false

        listOfNotNull(session.subtitleSrtPath, session.subtitleVttPath)
            .map(::File)
            .filter { !it.absolutePath.startsWith(sessionPrefix) }
            .forEach { file ->
                runCatching {
                    if (file.exists() && file.delete()) touchedLegacyDir = true
                }.onFailure {
                    LogTrack.e("deleteSessionWithFiles: 字幕文件删除失败 path=${file.absolutePath}")
                }
            }

        if (touchedLegacyDir) {
            // 旧共享目录空了就删，避免留下一个永远不用的空壳
            File(context.filesDir, "subtitles").takeIf { it.isDirectory && it.listFiles().isNullOrEmpty() }
                ?.delete()
        }
    }

    override suspend fun updateVideoPath(id: String, videoPath: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateVideoPath(id, videoPath)
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("updateSummary error: ${e.message}", e)
            Result.failure(500, "更新失败: ${e.message}")
        }
    }

    override suspend fun updateProcessingProgress(id: String, progress: Int, stage: String, detail: String): Result<Unit> {
        return try {
            withContext(dispatcherProvider.io) {
                database.lectureSessionDao().updateProcessingProgress(id, progress, stage, detail)
                Result.success()
            }
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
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
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.e("getInterruptedSessions error: ${e.message}", e)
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
}