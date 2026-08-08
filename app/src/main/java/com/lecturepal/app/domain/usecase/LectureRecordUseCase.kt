package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class LectureRecordUseCase @Inject constructor(
    private val audioRecordRepo: IAudioRecordRepo,
    private val lectureRepo: ILectureRepo
) {

    suspend fun startRecording(): Result<LectureSession> {
        return withContext(Dispatchers.IO) {
            try {
                val lectureId = UUID.randomUUID().toString()
                val audioPath = audioRecordRepo.startRecording(lectureId)
                val session = LectureSession(
                    lectureId = lectureId,
                    title = "未命名讲座",
                    durationMs = 0,
                    startTime = System.currentTimeMillis(),
                    endTime = 0,
                    audioPath = audioPath,
                    videoPath = null,
                    imageCount = 0,
                    summaryText = null,
                    isCompleted = false,
                    isVideoGenerated = false,
                    processingStatus = "RECORDING",
                    processingProgress = 0,
                    processingStage = "",
                    processingStageDetail = "",
                    lastError = "",
                    errorCode = 0,
                    createTime = System.currentTimeMillis()
                )
                lectureRepo.saveSession(session)
                Result.success(session)
            } catch (e: Exception) {
                android.util.Log.e("LectureRecordUseCase", "Start recording failed: ${e.message}", e)
                Result.failure(500, e.message ?: "录制启动失败")
            }
        }
    }

    suspend fun stopRecording(lectureId: String): Result<LectureSession> {
        return withContext(Dispatchers.IO) {
            try {
                val audioPath = audioRecordRepo.stopRecording()
                val result = lectureRepo.getSessionById(lectureId)
                result.data?.let { session ->
                    val endTime = System.currentTimeMillis()
                    val durationMs = endTime - session.startTime
                    val updatedSession = session.copy(
                        endTime = endTime,
                        durationMs = durationMs,
                        audioPath = audioPath,
                        isCompleted = true,
                        processingStatus = "PROCESSING_NONE"
                    )
                    lectureRepo.saveSession(updatedSession)
                    Result.success(updatedSession)
                } ?: Result.failure(404, "会话不存在")
            } catch (e: Exception) {
                android.util.Log.e("LectureRecordUseCase", "Stop recording failed: ${e.message}", e)
                Result.failure(500, e.message ?: "录制停止失败")
            }
        }
    }

    fun isRecording(): Boolean {
        return audioRecordRepo.isRecording()
    }

    fun getCurrentRecordingOffsetUs(): Long {
        return audioRecordRepo.getCurrentRecordingOffsetUs()
    }

    fun hasAudioPermission(): Boolean {
        return audioRecordRepo.hasAudioPermission()
    }
}