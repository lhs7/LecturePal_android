package com.lecturepal.app.data.manager

import android.content.Context
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.lecturepal.app.core.Result as CoreResult
import com.lecturepal.app.data.local.CameraXDataSource
import com.lecturepal.app.data.local.TimelineManager
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 锁定录制启动失败的回滚语义。
 *
 * 启动链路上任一环节失败，都必须释放已经建好的资源并把会话行终结，不能只把状态机
 * 置 FAILED：旧实现里录音启动失败既不释放相机、也不终结会话，下一次录制拿不到硬件，
 * 列表里还留着一条永远「录制中」的孤儿会话。视频是唯一例外——失败按「仅录音」降级，
 * 但必须提示用户，不能让人录完才发现没有画面。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LectureSessionManagerStartupRollbackTest {

    private lateinit var context: Context
    private lateinit var camera: CameraXDataSource
    private lateinit var audio: IAudioRecordRepo
    private lateinit var captureRepo: ICaptureImageRepo
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var timeline: TimelineManager
    private lateinit var manager: LectureSessionManager

    private lateinit var lifecycleOwner: LifecycleOwner
    private lateinit var previewView: PreviewView

    /** saveSession 的调用记录 */
    private val savedSessions = mutableListOf<LectureSession>()

    /** updateProcessingState 的调用记录：[id, status, progress, stage, stageDetail, transcriptionState, aiState] */
    private val stateUpdates = mutableListOf<List<Any?>>()

    @Before
    fun setUp() {
        context = mockk(relaxed = true)
        camera = mockk(relaxed = true)
        audio = mockk(relaxed = true)
        captureRepo = mockk(relaxed = true)
        lectureRepo = mockk(relaxed = true)
        timeline = mockk(relaxed = true)
        lifecycleOwner = mockk(relaxed = true)
        previewView = mockk(relaxed = true)

        coEvery { lectureRepo.saveSession(any()) } coAnswers {
            savedSessions += firstArg<LectureSession>()
            CoreResult.success(Unit)
        }
        coEvery {
            lectureRepo.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            stateUpdates += args.toList()
            CoreResult.success<Unit>()
        }
        coEvery { audio.startRecording(any()) } returns AUDIO_PATH
        // 默认视频正常开录；降级用例单独覆盖
        every { camera.isVideoRecording() } returns true

        manager = LectureSessionManager(
            context, camera, audio, captureRepo, lectureRepo, timeline
        )
    }

    @Test
    fun initialSaveFailure_doesNotStartCamera() = runTest {
        coEvery { lectureRepo.saveSession(any()) } returns CoreResult.failure(500, "db locked")

        val result = manager.startRecording(lifecycleOwner, previewView)

        assertFalse("会话行没落库就不能开始录制", result.isSuccess)
        assertEquals("会话创建失败: db locked", result.message)
        coVerify(exactly = 0) { camera.initializeCamera(any(), any()) }
    }

    @Test
    fun cameraFailure_releasesCameraAndFinalizesSession() = runTest {
        coEvery { camera.initializeCamera(any(), any()) } throws IllegalStateException("camera busy")

        val result = manager.startRecording(lifecycleOwner, previewView)

        assertFalse(result.isSuccess)
        assertEquals("相机初始化失败: camera busy", result.message)
        coVerify { camera.releaseCamera() }
        coVerify(exactly = 0) { audio.startRecording(any()) }
        assertFinalizedFailed()
    }

    @Test
    fun audioFailure_releasesCameraAndFinalizesSession() = runTest {
        coEvery { audio.startRecording(any()) } throws IOException("mic busy")

        val result = manager.startRecording(lifecycleOwner, previewView)

        assertFalse(result.isSuccess)
        assertEquals("录音启动失败: mic busy", result.message)
        coVerify { camera.releaseCamera() }
        coVerify(exactly = 0) { context.startForegroundService(any()) }
        assertFinalizedFailed()
    }

    @Test
    fun foregroundServiceFailure_rollsBackEverythingStartedBeforeIt() = runTest {
        every { context.startForegroundService(any()) } throws IllegalStateException("denied")
        every { audio.isRecording() } returns true

        val result = manager.startRecording(lifecycleOwner, previewView)

        assertFalse("没有进程保活就不能算录制成功", result.isSuccess)
        assertEquals("后台录制服务启动失败，录制已取消", result.message)
        coVerify { audio.stopRecording() }
        coVerify { camera.releaseCamera() }
        verify { context.stopService(any()) }
        assertFinalizedFailed()
    }

    @Test
    fun videoStartFailure_degradesToAudioOnlyWithoutRollback() = runTest {
        every { camera.isVideoRecording() } returns false

        val result = manager.startRecording(lifecycleOwner, previewView)

        assertTrue("视频失败必须按降级继续，不能整场回滚", result.isSuccess)
        assertEquals("返回的会话必须带 audioPath", AUDIO_PATH, result.data?.audioPath)
        assertEquals("视频未在录制，本次仅保存音频", manager.recordingWarning.value)
        assertTrue(
            "降级必须写进会话行，否则详情页看不出来，实际: $stateUpdates",
            stateUpdates.any { it[3] == "VIDEO_START_FAILED" }
        )
        coVerify(exactly = 0) { camera.releaseCamera() }
        manager.release()
    }

    @Test
    fun cancellationDuringCameraInit_releasesCameraAndFinalizes() = runTest {
        lateinit var job: Job
        coEvery { camera.initializeCamera(any(), any()) } coAnswers {
            job.cancel()
            awaitCancellation()
        }

        job = launch { manager.startRecording(lifecycleOwner, previewView) }
        advanceUntilIdle()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        coVerify { camera.releaseCamera() }
        coVerify(exactly = 0) { audio.startRecording(any()) }
        assertFinalizedFailed()
    }

    @Test
    fun cancellationDuringAudioStart_rollsBackAndRethrows() = runTest {
        lateinit var job: Job
        every { audio.isRecording() } returns false
        coEvery { audio.startRecording(any()) } coAnswers {
            job.cancel()
            awaitCancellation()
        }

        job = launch { manager.startRecording(lifecycleOwner, previewView) }
        advanceUntilIdle()
        job.join()

        assertTrue("取消必须向上传播", job.isCancelled)
        coVerify { camera.releaseCamera() }
        assertFinalizedFailed()
        assertFalse("取消不得留下 isRunning", manager.isRecording())
    }

    /** 失败必须把会话行终结成 FAILED，且不能写成会被中断恢复捞走的状态。 */
    private fun assertFinalizedFailed() {
        val failed = savedSessions.lastOrNull()
        assertTrue("必须写一条终结后的会话行", failed != null)
        assertTrue("isCompleted 必须置 true", failed!!.isCompleted)
        assertEquals(
            LectureSession.RecordingState.FAILED,
            failed.recordingState
        )
        assertEquals(
            "processingStatus 必须保持 NONE，否则会被 getInterruptedSessions() 当成待恢复",
            ProcessingStatus.NONE,
            failed.processingStatus
        )
        assertEquals(
            LectureSessionManager.SessionState.FAILED,
            manager.sessionState.value
        )
    }

    private companion object {
        const val AUDIO_PATH = "/data/user/0/com.lecturepal.app/files/lecture/x/audio.aac"
    }
}
