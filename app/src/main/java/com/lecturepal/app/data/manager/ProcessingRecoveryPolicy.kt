package com.lecturepal.app.data.manager

import androidx.work.WorkInfo
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus

/**
 * 冷启动恢复策略：数据库说「处理中」的会话，要不要重新入队处理任务。
 *
 * 判据只用两处已有信息，不新增数据库字段：会话的 processingStatus 和同名 unique work
 * 的 WorkInfo 状态。WorkInfo 由 WorkManager 自己持久化，进程被杀、设备重启后仍然有效，
 * 足以区分「任务还在排队/正在跑」与「任务已经结束」。
 *
 * 决策表：
 * | 数据库状态 | WorkInfo | 动作 |
 * |---|---|---|
 * | 非 PENDING / IN_PROGRESS | 任意 | SKIP_NOT_RECOVERABLE（失败不无限重试） |
 * | PENDING / IN_PROGRESS | 含 ENQUEUED / RUNNING / BLOCKED | SKIP_ALREADY_SCHEDULED |
 * | PENDING / IN_PROGRESS | 无记录（被清理或从未建过） | ENQUEUE（补漏） |
 * | PENDING / IN_PROGRESS | 全是终态 | SKIP_TERMINAL |
 *
 * 「全是终态」里的 CANCELLED 视为用户或外部主动取消，不再自动重跑；
 * SUCCEEDED / FAILED 说明任务已经跑完，重跑只会变成每次启动都重算一遍。
 */
object ProcessingRecoveryPolicy {

    /** 恢复动作。只有 [ENQUEUE] 会创建新的处理任务。 */
    enum class Action {
        ENQUEUE,
        SKIP_NOT_RECOVERABLE,
        SKIP_ALREADY_SCHEDULED,
        SKIP_TERMINAL,
    }

    /** 尚未到达终态、需要恢复的处理状态 */
    private val RECOVERABLE_STATUSES = listOf(
        ProcessingStatus.PENDING,
        ProcessingStatus.IN_PROGRESS
    )

    /**
     * @param dbStatus 数据库里的 processingStatus
     * @param workStates 同名 unique work 的全部 WorkInfo 状态（可能为空）
     */
    fun decide(dbStatus: String?, workStates: List<WorkInfo.State>): Action {
        if (dbStatus !in RECOVERABLE_STATUSES) return Action.SKIP_NOT_RECOVERABLE

        val hasPending = workStates.any { it in PENDING_STATES }
        if (hasPending) return Action.SKIP_ALREADY_SCHEDULED

        // 没有任何任务记录：WorkManager 侧已无对应任务（进程被杀后任务未落盘、
        // 或终态任务被清理），数据库却说还在处理中 —— 只能补一次
        if (workStates.isEmpty()) return Action.ENQUEUE

        return Action.SKIP_TERMINAL
    }

    private val PENDING_STATES = listOf(
        WorkInfo.State.ENQUEUED,
        WorkInfo.State.RUNNING,
        WorkInfo.State.BLOCKED
    )
}
