package com.lecturepal.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定录制启动的回滚顺序：后建的资源后释放，会话行永远最后终结。 */
class RecordingStartupTest {

    @Test
    fun cameraFailure_releasesCameraAndFinalizesSession() {
        assertEquals(
            listOf(
                RecordingRollbackStep.RELEASE_CAMERA,
                RecordingRollbackStep.FINALIZE_SESSION
            ),
            rollbackSteps(RecordingStartupPhase.CAMERA_READY)
        )
    }

    @Test
    fun audioFailure_alsoReleasesCamera() {
        // 录音启动失败时相机已经绑好了，必须一并释放，否则下一场录制拿不到相机。
        assertEquals(
            listOf(
                RecordingRollbackStep.STOP_AUDIO,
                RecordingRollbackStep.RELEASE_CAMERA,
                RecordingRollbackStep.FINALIZE_SESSION
            ),
            rollbackSteps(RecordingStartupPhase.AUDIO_READY)
        )
    }

    @Test
    fun foregroundFailure_stopsEverythingStartedBeforeIt() {
        assertEquals(
            listOf(
                RecordingRollbackStep.STOP_FOREGROUND,
                RecordingRollbackStep.STOP_AUDIO,
                RecordingRollbackStep.RELEASE_CAMERA,
                RecordingRollbackStep.FINALIZE_SESSION
            ),
            rollbackSteps(RecordingStartupPhase.FOREGROUND_READY)
        )
    }

    @Test
    fun videoFailure_keepsAudioRecording() {
        // 视频失败是降级，不是回滚：用户的录音不能因为没画面被删掉。
        assertTrue(rollbackSteps(RecordingStartupPhase.VIDEO_READY).isEmpty())
        assertFalse(RecordingStartupPhase.VIDEO_READY.rollbackOnFailure)
    }

    @Test
    fun cancellationDuringVideoStart_stopsVideoToo() {
        // 取消发生在视频启动途中时视频可能已经开录，必须停掉，不能按降级继续。
        assertEquals(
            listOf(
                RecordingRollbackStep.STOP_VIDEO,
                RecordingRollbackStep.STOP_FOREGROUND,
                RecordingRollbackStep.STOP_AUDIO,
                RecordingRollbackStep.RELEASE_CAMERA,
                RecordingRollbackStep.FINALIZE_SESSION
            ),
            rollbackSteps(RecordingStartupPhase.VIDEO_READY, alsoStopVideo = true)
        )
    }

    @Test
    fun sessionFailure_hasNothingToRollBack() {
        assertEquals(
            listOf(RecordingRollbackStep.FINALIZE_SESSION),
            rollbackSteps(RecordingStartupPhase.SESSION_CREATED)
        )
    }

    @Test
    fun sessionFinalizeIsAlwaysLast() {
        RecordingStartupPhase.entries
            .filter { it.rollbackOnFailure }
            .forEach { phase ->
                assertEquals(
                    "$phase 的回滚必须以终结会话收尾",
                    RecordingRollbackStep.FINALIZE_SESSION,
                    rollbackSteps(phase).last()
                )
            }
    }
}
