package com.lecturepal.app.domain.model

/**
 * 录制启动阶段。
 *
 * 启动按固定顺序推进：建会话 → 相机 → 录音 → 前台服务 → 视频录制。任一阶段失败后
 * 只能回滚该阶段及其之前的资源，且必须逆序执行（后建的后释放）。旧实现按调用点
 * 各写一份清理：录音启动失败只把状态机置 FAILED，相机没释放、DB 行也没终结，
 * 于是下一次录制拿不到硬件，列表里还留着一条永远「录制中」的孤儿会话。
 */
enum class RecordingStartupPhase {
    SESSION_CREATED,
    CAMERA_READY,
    AUDIO_READY,
    FOREGROUND_READY,
    VIDEO_READY;

    /** 该阶段失败是否需要整体回滚。视频失败按「仅录音」降级继续，不回滚。 */
    val rollbackOnFailure: Boolean get() = this != VIDEO_READY
}

/** 回滚动作。执行顺序由 [rollbackSteps] 给出，调用方逐条执行并吞掉单步失败。 */
enum class RecordingRollbackStep {
    STOP_VIDEO,
    STOP_FOREGROUND,
    STOP_AUDIO,
    RELEASE_CAMERA,

    /** 终结会话行：置 isCompleted 并写入失败原因，避免留下 RECORDING_IN_PROGRESS 孤儿行。 */
    FINALIZE_SESSION
}

/**
 * [failedAt] 阶段失败时需要执行的回滚动作，按执行顺序排列。
 *
 * 语义是「失败发生在该阶段」，因此该阶段自己的资源也可能只建了一半，清理要包含它。
 * 视频阶段默认返回空列表：此时音频已经可用，整体回滚会把用户的录音一起丢掉，
 * 调用方改为降级继续并提示用户。
 *
 * @param alsoStopVideo 取消发生在视频录制启动途中时置 true：此时视频可能已经开录，
 *   必须一并停掉，不能按「视频失败」降级。
 */
fun rollbackSteps(
    failedAt: RecordingStartupPhase,
    alsoStopVideo: Boolean = false
): List<RecordingRollbackStep> {
    if (!failedAt.rollbackOnFailure && !alsoStopVideo) return emptyList()

    val reached = RecordingStartupPhase.entries.takeWhile { it != failedAt } + failedAt
    val steps = reached.asReversed().mapNotNull { phase ->
        when (phase) {
            RecordingStartupPhase.SESSION_CREATED -> null
            RecordingStartupPhase.CAMERA_READY -> RecordingRollbackStep.RELEASE_CAMERA
            RecordingStartupPhase.AUDIO_READY -> RecordingRollbackStep.STOP_AUDIO
            RecordingStartupPhase.FOREGROUND_READY -> RecordingRollbackStep.STOP_FOREGROUND
            RecordingStartupPhase.VIDEO_READY -> RecordingRollbackStep.STOP_VIDEO
        }
    }
    return steps + RecordingRollbackStep.FINALIZE_SESSION
}
