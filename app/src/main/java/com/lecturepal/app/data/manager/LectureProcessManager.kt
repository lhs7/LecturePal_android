package com.lecturepal.app.data.manager

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.service.ComposeForegroundService
import com.lecturepal.app.data.service.RecordForegroundService
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.ILectureRepo
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

@RequiresApi(Build.VERSION_CODES.Q)
class LectureProcessManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val lectureRepo: ILectureRepo,
    private val database: LectureDatabase
) {

    private val coroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val composeQueue = ConcurrentLinkedQueue<String>()
    private val isComposing = AtomicBoolean(false)
    private var recordingSession: LectureSession? = null
    private var progressTimer: android.os.Handler? = null

    companion object {
        private const val PROGRESS_SAVE_INTERVAL_MS = 100L
    }

    fun startRecording(lectureId: String) {
        coroutineScope.launch {
            val result = lectureRepo.getSessionById(lectureId)
            if (result.isSuccess && result.data != null) {
                recordingSession = result.data
                startProgressPersistence(result.data.lectureId)
            }

            val intent = Intent(context, RecordForegroundService::class.java).apply {
                putExtra(RecordForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            context.startForegroundService(intent)
        }
    }

    fun stopRecording() {
        stopProgressPersistence()

        val intent = Intent(context, RecordForegroundService::class.java).apply {
            action = RecordForegroundService.ACTION_STOP_RECORDING
        }
        context.startForegroundService(intent)

        coroutineScope.launch {
            recordingSession?.let { session ->
                val updatedSession = session.copy(isCompleted = true)
                lectureRepo.saveSession(updatedSession)
            }
            recordingSession = null
        }
    }

    fun queueCompose(lectureId: String) {
        composeQueue.add(lectureId)
        processNextCompose()
    }

    private fun processNextCompose() {
        if (isComposing.compareAndSet(false, true)) {
            val lectureId = composeQueue.poll()
            if (lectureId != null) {
                startComposeForegroundService(lectureId)
            } else {
                isComposing.set(false)
            }
        }
    }

    private fun startComposeForegroundService(lectureId: String) {
        coroutineScope.launch {
            val result = lectureRepo.getSessionById(lectureId)
            if (result.isSuccess && result.data != null) {
                startProgressPersistence(result.data.lectureId)
            }

            val intent = Intent(context, ComposeForegroundService::class.java).apply {
                action = ComposeForegroundService.ACTION_START_COMPOSE
                putExtra(ComposeForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            context.startForegroundService(intent)
        }
    }

    fun onComposeComplete(lectureId: String, success: Boolean) {
        stopProgressPersistence()

        coroutineScope.launch {
            val result = lectureRepo.getSessionById(lectureId)
            result.data?.let { existingSession ->
                val updatedSession = existingSession.copy(
                    isVideoGenerated = success,
                    processingStatus = if (success) "PROCESSING_COMPLETED" else "PROCESSING_FAILED"
                )
                lectureRepo.saveSession(updatedSession)
            }
        }

        isComposing.set(false)
        processNextCompose()
    }

    fun cancelCompose() {
        val intent = Intent(context, ComposeForegroundService::class.java).apply {
            action = ComposeForegroundService.ACTION_CANCEL_COMPOSE
        }
        context.startForegroundService(intent)

        stopProgressPersistence()
        isComposing.set(false)
    }

    suspend fun getPendingSessions(): List<LectureSession> {
        return withContext(Dispatchers.IO) {
            val processingResult = lectureRepo.getProcessingSessions()
            val failedResult = lectureRepo.getFailedSessions()
            val processing = processingResult.data ?: emptyList()
            val failed = failedResult.data ?: emptyList()
            (processing + failed).filter { !it.isVideoGenerated }
        }
    }

    suspend fun resumeSession(lectureId: String) {
        withContext(Dispatchers.IO) {
            val result = lectureRepo.getSessionById(lectureId)
            result.data?.let {
                if (it.processingStatus == "PROCESSING_IN_PROGRESS") {
                    queueCompose(lectureId)
                }
            }
        }
    }

    private fun startProgressPersistence(lectureId: String) {
        progressTimer = android.os.Handler(android.os.Looper.getMainLooper())
        progressTimer?.postDelayed(object : Runnable {
            override fun run() {
                coroutineScope.launch {
                    try {
                        val result = lectureRepo.getSessionById(lectureId)
                        result.data?.let { session ->
                            database.lectureSessionDao().upsertSession(
                                com.lecturepal.app.data.local.entity.LectureSessionEntity(
                                    lectureId = session.lectureId,
                                    title = session.title,
                                    durationMs = session.durationMs,
                                    startTime = session.startTime,
                                    endTime = session.endTime,
                                    audioPath = session.audioPath,
                                    videoPath = session.videoPath,
                                    imageCount = session.imageCount,
                                    summaryText = session.summaryText,
                                    isCompleted = session.isCompleted,
                                    isVideoGenerated = session.isVideoGenerated,
                                    processingStatus = session.processingStatus,
                                    processingProgress = session.processingProgress,
                                    processingStage = session.processingStage,
                                    processingStageDetail = session.processingStageDetail,
                                    lastError = session.lastError,
                                    errorCode = session.errorCode,
                                    createTime = session.createTime
                                )
                            )
                        }
                    } catch (e: Exception) {
                        LogTrack.e("Progress persistence failed", e, lectureId)
                    }
                }
                progressTimer?.postDelayed(this, PROGRESS_SAVE_INTERVAL_MS)
            }
        }, PROGRESS_SAVE_INTERVAL_MS)
    }

    private fun stopProgressPersistence() {
        progressTimer?.removeCallbacksAndMessages(null)
        progressTimer = null
    }

    fun onAppRestart() {
        coroutineScope.launch {
            val pendingSessions = getPendingSessions()
            LogTrack.d("Found ${pendingSessions.size} pending sessions on restart", "", "RESTART")

            pendingSessions.forEach { session ->
                LogTrack.d("Pending session: ${session.lectureId} - ${session.processingStatus}", session.lectureId, "RESTART")
            }
        }
    }
}