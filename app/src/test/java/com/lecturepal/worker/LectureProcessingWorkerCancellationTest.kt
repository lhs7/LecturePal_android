package com.lecturepal.worker

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lecturepal.app.core.Result as CoreResult
import com.lecturepal.app.core.ProcessingNotificationFactory
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SherpaSubtitleDataSource
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.spyk
import io.mockk.verify
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 锁定 LectureProcessingWorker 的取消语义。
 *
 * 取消（WorkManager 停止任务 / 用户取消）与业务失败必须分开：
 *   - 业务异常 → 写 PROCESSING_FAILED + 返回 Result.failure
 *   - 协程取消 → CancellationException 原样抛出，不写任何终态、不触发自动合成
 *
 * 测试用真实的协程取消（launch + cancel），不是构造一个假的 CancellationException：
 * 只有真正的取消才能验证「异常从 ASR / AI 的挂起点一路抛到 doWork 外层 catch」。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LectureProcessingWorkerCancellationTest {

    private lateinit var context: Context
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var sherpa: SherpaSubtitleDataSource
    private lateinit var aiUseCase: AiAnalysisUseCase
    private lateinit var storage: ScopedStorageDataSource
    private lateinit var notificationFactory: ProcessingNotificationFactory

    /** updateProcessingState 的调用记录：[id, status, progress, stage, stageDetail, transcriptionState, aiState] */
    private val stateUpdates = mutableListOf<List<Any?>>()

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        lectureRepo = mockk(relaxed = true)
        subtitleRepo = mockk(relaxed = true)
        sherpa = mockk(relaxed = true)
        aiUseCase = mockk(relaxed = true)
        storage = mockk(relaxed = true)
        notificationFactory = mockk(relaxed = true)

        coEvery {
            lectureRepo.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } answers {
            stateUpdates += args.toList()
            CoreResult.success<Unit>()
        }
        // 前台通知要显示讲座标题，Worker 启动时会读一次会话行
        coEvery { lectureRepo.getSessionById(any()) } returns CoreResult.success(session())
    }

    private fun session() = LectureSession(
        lectureId = LECTURE_ID,
        title = LECTURE_TITLE,
        durationMs = 0L,
        startTime = 0L,
        endTime = 0L,
        audioPath = "audio.m4a",
        videoPath = null,
        imageCount = 0,
        summaryText = null,
        isCompleted = false,
        isVideoGenerated = false,
        processingStatus = LectureSession.ProcessingStatus.IN_PROGRESS,
        processingProgress = 0,
        processingStage = "",
        processingStageDetail = "",
        lastError = "",
        errorCode = 0,
        createTime = 0L
    )

    private fun newWorker(videoUri: String = ""): LectureProcessingWorker {
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.id } returns UUID.randomUUID()
        every { params.inputData } returns workDataOf(
            LectureProcessingWorker.KEY_LECTURE_ID to LECTURE_ID,
            LectureProcessingWorker.KEY_AUDIO_URI to "audio.m4a",
            LectureProcessingWorker.KEY_VIDEO_URI to videoUri
        )
        val worker = LectureProcessingWorker(
            context, params, lectureRepo, subtitleRepo, sherpa, aiUseCase, storage,
            notificationFactory
        )
        // JVM 单测里 WorkManager 没有初始化，Worker.setProgress / setForeground 会抛异常；
        // 进度与前台通知不是取消语义的关注点，用 spy 挡掉，其余方法仍走真实实现。
        val spy = spyk(worker)
        coEvery { spy.setProgress(any()) } just Runs
        coEvery { spy.setForeground(any()) } just Runs
        return spy
    }

    private fun audioRecord(): SherpaSubtitleDataSource.SubtitleResult =
        SherpaSubtitleDataSource.SubtitleResult("第一句", 0L, 1_000L, 0.9f)

    @Test
    fun businessException_writesFailedStateAndReturnsFailure() = runTest {
        coEvery { sherpa.recognizeAudio(any()) } returns listOf(audioRecord())
        coEvery { subtitleRepo.replaceSubtitles(any(), any()) } throws IOException("db down")

        val result = newWorker().doWork()

        assertTrue("业务异常必须返回 failure", result is ListenableWorker.Result.Failure)
        assertTrue(
            "业务异常必须写 PROCESSING_FAILED + stage=FAILED，实际: $stateUpdates",
            stateUpdates.any {
                it[1] == LectureSession.ProcessingStatus.FAILED && it[3] == "FAILED"
            }
        )
        assertTrue(
            "失败原因必须来自真实业务异常，实际: $stateUpdates",
            stateUpdates.any { (it[4] as? String)?.contains("db down") == true }
        )
    }

    @Test
    fun cancellationDuringAsr_propagatesWithoutWritingFailure() = runTest {
        coEvery { sherpa.recognizeAudio(any()) } coAnswers { awaitCancellation() }

        val worker = newWorker()
        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        assertNoFailureWritten()
        assertAutoComposeNotStarted()
    }

    @Test
    fun cancellationDuringAi_keepsCompletedSubtaskStates() = runTest {
        // ASR 与字幕都成功，取消发生在 AI 请求中途
        coEvery { sherpa.recognizeAudio(any()) } returns listOf(audioRecord())
        every { storage.createSubtitleFile(any(), any()) } answers {
            File.createTempFile("subtitle", "." + secondArg<String>()).apply { deleteOnExit() }
        }
        every { aiUseCase.isAnyProviderConfigured() } returns true
        coEvery { aiUseCase.analyzeLecture(any()) } coAnswers { awaitCancellation() }

        val worker = newWorker()
        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        assertTrue(
            "取消前已完成的转录状态必须保留，实际: $stateUpdates",
            stateUpdates.any { it[5] == LectureSession.ProcessingSubState.SUCCESS }
        )
        assertNoFailureWritten()
        assertAutoComposeNotStarted()
    }

    @Test
    fun cancellation_progressIsNotForcedToDone() = runTest {
        coEvery { sherpa.recognizeAudio(any()) } coAnswers { awaitCancellation() }

        val worker = newWorker()
        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        // 取消不得把进度写成 100（那是「处理完成」的语义）
        assertTrue(
            "取消不得写 progress=100，实际: $stateUpdates",
            stateUpdates.none { it[2] == LectureProcessingWorker.PROGRESS_DONE }
        )
    }

    @Test
    fun cancellationDuringInitProgress_propagatesWithoutTouchingSession() = runTest {
        val worker = newWorker()
        // 初始化第一步是进度上报，让它在真实挂起点上等待取消
        coEvery { worker.setProgress(any()) } coAnswers { awaitCancellation() }

        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        assertTrue(
            "初始化阶段取消时不得写任何会话状态，实际: $stateUpdates",
            stateUpdates.isEmpty()
        )
        assertAutoComposeNotStarted()
    }

    @Test
    fun cancellationDuringInitialDbWrite_propagatesWithoutFailure() = runTest {
        // 首次写 PROCESSING_IN_PROGRESS 就是挂起点：写库途中被取消
        coEvery {
            lectureRepo.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            stateUpdates += args.toList()
            awaitCancellation()
        }

        val worker = newWorker()
        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        assertNoFailureWritten()
        assertTrue(
            "取消不得写 progress=100，实际: $stateUpdates",
            stateUpdates.none { it[2] == LectureProcessingWorker.PROGRESS_DONE }
        )
    }

    @Test
    fun cancellationBeforeVideoValidation_doesNotMarkVideoInvalid() = runTest {
        val videoFile = File.createTempFile("lecture-video", ".mp4").apply {
            writeBytes(ByteArray(64))
            deleteOnExit()
        }
        // 首次写库返回后立即取消：视频校验与 ASR 都不该再继续。
        // 取消在 validateVideoSource 的 withContext 边界上抛出，若被转成
        // VideoValidationResult.Invalid，流程会继续去跑 ASR。
        lateinit var job: Job
        coEvery {
            lectureRepo.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            stateUpdates += args.toList()
            job.cancel()
            CoreResult.success<Unit>()
        }

        val worker = newWorker(videoUri = videoFile.absolutePath)
        job = launch { worker.doWork() }
        advanceUntilIdle()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        assertNoFailureWritten()
        coVerify(exactly = 0) { sherpa.recognizeAudio(any()) }
    }

    @Test
    fun foregroundPromotion_usesDataSyncType() = runTest {
        val infos = mutableListOf<ForegroundInfo>()
        val worker = newWorker()
        coEvery { worker.setForeground(any()) } coAnswers { infos += firstArg<ForegroundInfo>() }
        coEvery { sherpa.recognizeAudio(any()) } coAnswers { awaitCancellation() }

        val job = launch { worker.doWork() }
        advanceUntilIdle()
        job.cancel()
        job.join()

        assertTrue("处理开始前必须提升为前台任务", infos.isNotEmpty())
        assertEquals(
            "前台服务类型必须是 dataSync，否则 Android 14+ 启动即抛异常",
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            infos.first().foregroundServiceType
        )
        verify { notificationFactory.build(LECTURE_TITLE, any()) }
    }

    private fun assertNoFailureWritten() {
        assertTrue(
            "取消不得写 PROCESSING_FAILED，实际: $stateUpdates",
            stateUpdates.none { it[1] == LectureSession.ProcessingStatus.FAILED }
        )
        assertTrue(
            "取消不得写 transcriptionState=FAILED，实际: $stateUpdates",
            stateUpdates.none { it[5] == LectureSession.ProcessingSubState.FAILED }
        )
        assertTrue(
            "取消不得写 aiState=FAILED，实际: $stateUpdates",
            stateUpdates.none { it[6] == LectureSession.ProcessingSubState.FAILED }
        )
    }

    private fun assertAutoComposeNotStarted() {
        verify(exactly = 0) { context.startService(any()) }
        verify(exactly = 0) { context.startForegroundService(any()) }
    }

    private companion object {
        const val LECTURE_ID = "lecture-cancel-test"
        const val LECTURE_TITLE = "12月25日 10:00 的讲座"
    }
}
