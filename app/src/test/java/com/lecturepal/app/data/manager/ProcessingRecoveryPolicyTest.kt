package com.lecturepal.app.data.manager

import androidx.work.WorkInfo
import com.lecturepal.app.data.manager.ProcessingRecoveryPolicy.Action
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 锁定冷启动恢复的决策表：用户主动取消不自动重跑，系统中断能补漏，
 * 已经有任务在排队时不得重复创建（旧实现的 REPLACE 会取消正在跑的任务）。
 */
class ProcessingRecoveryPolicyTest {

    @Test
    fun `没有任务记录时补漏入队`() {
        assertEquals(Action.ENQUEUE, decide(ProcessingStatus.PENDING, emptyList()))
        assertEquals(Action.ENQUEUE, decide(ProcessingStatus.IN_PROGRESS, emptyList()))
    }

    @Test
    fun `已有排队或正在跑的任务不重复创建`() {
        listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)
            .forEach { state ->
                assertEquals(
                    "state=$state 时必须交给已有任务跑完",
                    Action.SKIP_ALREADY_SCHEDULED,
                    decide(ProcessingStatus.IN_PROGRESS, listOf(state))
                )
            }
    }

    @Test
    fun `用户取消的任务不自动恢复`() {
        assertEquals(
            Action.SKIP_TERMINAL,
            decide(ProcessingStatus.IN_PROGRESS, listOf(WorkInfo.State.CANCELLED))
        )
    }

    @Test
    fun `已成功或已失败的任务不自动重跑`() {
        assertEquals(
            Action.SKIP_TERMINAL,
            decide(ProcessingStatus.IN_PROGRESS, listOf(WorkInfo.State.SUCCEEDED))
        )
        assertEquals(
            Action.SKIP_TERMINAL,
            decide(ProcessingStatus.IN_PROGRESS, listOf(WorkInfo.State.FAILED))
        )
    }

    @Test
    fun `失败会话不自动恢复`() {
        // 否则每次冷启动都给失败会话加一次尝试，变成无限重试
        assertEquals(
            Action.SKIP_NOT_RECOVERABLE,
            decide(ProcessingStatus.FAILED, emptyList())
        )
        assertEquals(
            Action.SKIP_NOT_RECOVERABLE,
            decide(ProcessingStatus.COMPLETED, emptyList())
        )
    }

    @Test
    fun `同名任务有多条记录时以是否存在未完成记录为准`() {
        // 同一 unique work 多次入队会留下多条 WorkInfo：旧的一条已取消，
        // 新的一条还在排队，此时不能再入队
        assertEquals(
            Action.SKIP_ALREADY_SCHEDULED,
            decide(
                ProcessingStatus.IN_PROGRESS,
                listOf(WorkInfo.State.CANCELLED, WorkInfo.State.ENQUEUED)
            )
        )
        assertEquals(
            Action.SKIP_TERMINAL,
            decide(
                ProcessingStatus.IN_PROGRESS,
                listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED)
            )
        )
    }

    private fun decide(dbStatus: String, states: List<WorkInfo.State>) =
        ProcessingRecoveryPolicy.decide(dbStatus, states)
}
