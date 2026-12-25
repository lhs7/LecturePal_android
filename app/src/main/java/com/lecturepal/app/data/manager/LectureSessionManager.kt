package com.lecturepal.app.data.manager

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.Result
import com.lecturepal.app.core.rethrowIfCancellation
import com.lecturepal.app.data.local.CameraXDataSource
import com.lecturepal.app.data.local.TimelineManager
import com.lecturepal.app.data.service.RecordForegroundService
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.DefaultLectureTitle
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus
import com.lecturepal.app.domain.model.LectureTimelineItem
import com.lecturepal.app.domain.model.RecordingRollbackStep
import com.lecturepal.app.domain.model.RecordingStartupPhase
import com.lecturepal.app.domain.model.rollbackSteps
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.worker.PptCorrectionWorker
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 讲座 Session 管理器
 *
 * 所有 start/stop 操作均为幂等。
 * 停止顺序：PPT scheduler → Video stop → Audio stop → verify → DB → WorkManager
 * Timeline 在 Worker 完成前不清空。
 */
@Singleton
class LectureSessionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cameraXDataSource: CameraXDataSource,
    private val audioRecordRepo: IAudioRecordRepo,
    private val captureImageRepo: ICaptureImageRepo,
    private val lectureRepo: ILectureRepo,
    private val timelineManager: TimelineManager
) {

    private val sessionScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    // 独立的 capture scope — 不被 stopRecording() 取消，允许已提交的拍照请求完成
    private val captureScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var captureTimerJob: Job? = null
    private var durationUpdateJob: Job? = null
    private val isRunning = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)
    private val sessionMutex = Mutex()

    private var currentLectureId: String = ""
    private var currentSession: LectureSession? = null
    private var captureIntervalMs: Long = 5000L
    private var sessionGeneration: Int = 0

    // Session 时钟：以 elapsedRealtime 为基准，避免 wall clock 跳变
    private var sessionStartElapsedRealtimeNanos: Long = 0L
    private var sessionStartElapsedRealtimeMillis: Long = 0L

    // 拍照互斥与状态守卫：防止同一时刻多次拍照、防止状态污染
    private val captureMutex = Mutex()
    private val currentCapture = AtomicReference<String?>(null)
    private var captureGeneration: Int = 0

    // CONFLATED 而非 UNLIMITED：定时截帧只关心"该拍一张"，不关心积压多少。
    // 若拍照耗时超过间隔，UNLIMITED 会无限堆积待处理任务（虽然 currentCapture 守卫
    // 会拒绝它们，但消息仍在 channel 里堆积、白白消耗 CPU 唤醒）。
    private val captureChannel = Channel<Unit>(Channel.CONFLATED)
    private var captureProcessorJob: Job? = null

    private var videoRecordingFailed: Boolean = false
    private var videoFilePath: String = ""

    private val _sessionState = MutableStateFlow(SessionState.IDLE)
    val sessionState: StateFlow<SessionState> = _sessionState

    private val _recordedDurationMs = MutableStateFlow(0L)
    val recordedDurationMs: StateFlow<Long> = _recordedDurationMs

    private val _imageCount = MutableStateFlow(0)
    val imageCount: StateFlow<Int> = _imageCount

    // 录制期的降级提示（例如视频录制未启动）。null 表示一切正常。
    // 单独一路而不是塞进 SessionState：状态机只表达生命周期，提示不改变状态。
    private val _recordingWarning = MutableStateFlow<String?>(null)
    val recordingWarning: StateFlow<String?> = _recordingWarning

    // 已处理的 captureId 集合，防止重复计数（拍照去重保护）
    private val processedCaptureIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * 录制会话状态机
     *
     * 设计原则：
     * - 此状态机仅管理【当前录制会话】的生命周期，不包含后台处理状态
     * - 后台处理（WorkManager/ASR/AI）属于具体 lectureId，不阻塞新 session 创建
     * - stopRecording() 完成后立即回到 IDLE，允许下一场录制立即开始
     */
    enum class SessionState {
        IDLE,                    // 初始 / 就绪，可接受新录制请求
        PREPARING,               // 正在准备
        STARTING_CAMERA,         // 正在初始化相机
        STARTING_RECORDING,      // 正在启动录制
        RECORDING,               // 录制中
        STOPPING_CAPTURE,        // 正在停止拍照
        STOPPING_VIDEO,          // 正在停止视频
        STOPPING_AUDIO,          // 正在停止音频
        FINALIZING_MEDIA,        // 正在验证媒体文件
        FAILED                   // 失败（记录失败点，需手动复位）
    }

    companion object {
        private const val WORKER_BACKOFF_DELAY_MS = 10_000L
        const val PPT_CORRECTION_WORK_NAME_PREFIX = "ppt_correction"
    }

    // ---- 开始录制 (幂等) ----

    suspend fun startRecording(
        lifecycleOwner: LifecycleOwner, previewView: PreviewView, intervalMs: Long = 5000L
    ): Result<LectureSession> {
        return sessionMutex.withLock {
            if (isRunning.get()) {
                LogTrack.lectureW(currentLectureId, "START_SKIPPED_ALREADY_RUNNING")
                return Result.failure(400, "已在录制中")
            }
            // 拒绝任何 STOPPING 状态下的启动请求（防止 start/stop 并发）
            // 注意：不再包含 ENQUEUING_PROCESSING / PROCESSING — 后台处理不阻塞新 session
            if (_sessionState.value == SessionState.STOPPING_CAPTURE ||
                _sessionState.value == SessionState.STOPPING_VIDEO ||
                _sessionState.value == SessionState.STOPPING_AUDIO ||
                _sessionState.value == SessionState.FINALIZING_MEDIA) {
                LogTrack.lectureW(currentLectureId, "START_SKIPPED_STOPPING_IN_PROGRESS",
                    "currentState=${_sessionState.value}")
                return Result.failure(400, "正在停止中，请稍后再试")
            }
            // FAILED 状态允许重试：先复位到 IDLE
            if (_sessionState.value == SessionState.FAILED) {
                LogTrack.lectureW(currentLectureId, "START_RESET_FROM_FAILED",
                    "resetting to IDLE")
                _sessionState.value = SessionState.IDLE
            }

            _sessionState.value = SessionState.PREPARING
            captureIntervalMs = intervalMs
            videoRecordingFailed = false
            videoFilePath = ""
            isStopping.set(false)
            sessionGeneration++
            captureGeneration++
            _imageCount.value = 0  // 新 session 重置拍照计数
            _recordingWarning.value = null
            processedCaptureIds.clear()  // 新 session 清空去重集合
            currentCapture.set(null)  // 新 session 重置拍照守卫

            // 初始化 Session 时钟
            sessionStartElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            sessionStartElapsedRealtimeMillis = SystemClock.elapsedRealtime()

            val lectureId = UUID.randomUUID().toString()
            currentLectureId = lectureId
            LogTrack.lectureI(lectureId, "SESSION_CREATE", "sessionId=$lectureId generation=$sessionGeneration")
            LogTrack.lectureI(lectureId, "SESSION_STATE", "old=IDLE new=PREPARING")

            val session = LectureSession(
                lectureId = lectureId, title = DefaultLectureTitle.of(), durationMs = 0,
                startTime = System.currentTimeMillis(), endTime = 0,
                audioPath = "", videoPath = null, imageCount = 0, summaryText = null,
                isCompleted = false, isVideoGenerated = false,
                processingStatus = ProcessingStatus.NONE, processingProgress = 0,
                processingStage = "SESSION_START", processingStageDetail = "讲座录制中",
                lastError = "", errorCode = 0, createTime = System.currentTimeMillis(),
                recordingState = LectureSession.RecordingState.RECORDING
            )
            val created = lectureRepo.saveSession(session)
            if (!created.isSuccess) {
                // 会话行没落库就继续录，收尾时所有定向更新都会静默落空，
                // 用户录完的讲座在列表里根本不存在。
                LogTrack.lectureE(lectureId, "SESSION_CREATE_FAILED", created.message)
                _sessionState.value = SessionState.FAILED
                return Result.failure(500, "会话创建失败: ${created.message}")
            }
            currentSession = session

            // phase 表示「可能已经建好的最后一个资源」，因此要在调用前推进：
            // 某一步失败时它自己也可能只完成了一半，回滚必须把它包含进来。
            var phase = RecordingStartupPhase.SESSION_CREATED
            try {
                // ---- 阶段 2：相机 ----
                _sessionState.value = SessionState.STARTING_CAMERA
                LogTrack.lectureI(lectureId, "LIFECYCLE", "oldState=PREPARING newState=STARTING_CAMERA sessionId=$lectureId generation=$sessionGeneration")
                cameraXDataSource.setGeneration(sessionGeneration)
                phase = RecordingStartupPhase.CAMERA_READY
                // 相机初始化失败必须中止启动。旧实现异常被 catch 后直接落到下一条语句，
                // 函数最终仍返回 Result.success —— 会话已入库、录音也会照常开启，
                // 但相机从未捕获画面，用户看到的是"录制成功却无视频"的假成功。
                cameraXDataSource.initializeCamera(lifecycleOwner, previewView)

                // ---- 阶段 3：录音 ----
                _sessionState.value = SessionState.STARTING_RECORDING
                LogTrack.lectureI(lectureId, "SESSION_STATE", "old=STARTING_CAMERA new=STARTING_RECORDING")
                LogTrack.lectureI(lectureId, "AUDIO_START")
                phase = RecordingStartupPhase.AUDIO_READY
                val audioPath = audioRecordRepo.startRecording(lectureId)
                val updatedSession = session.copy(audioPath = audioPath)
                currentSession = updatedSession
                val audioSaved = lectureRepo.saveSession(updatedSession)
                if (!audioSaved.isSuccess) {
                    // 录音已经在写盘，不能因为这一列没写成就中止：停止时会整行重写一次。
                    LogTrack.lectureW(lectureId, "AUDIO_PATH_SAVE_FAILED", audioSaved.message)
                }

                // ---- 阶段 4：前台服务 ----
                // 前台服务是录制期唯一的进程保活手段：没有它，切后台或锁屏后进程被回收，
                // 录音直接断掉。旧实现吞掉启动异常继续录制，用户以为在录、实际什么都没保住。
                phase = RecordingStartupPhase.FOREGROUND_READY
                if (!startForegroundService(lectureId)) {
                    // 主动中止：由下面的 catch 统一回滚，不在 try 内直接调回滚函数，
                    // 否则回滚里的取消异常会再落进同一个 catch，把回滚跑两遍。
                    throw IllegalStateException("后台录制服务启动失败")
                }

                timelineManager.initialize(lectureId, session.startTime)
                timelineManager.recordEvent(lectureId, LectureTimelineItem.TYPE_SESSION_START, "讲座开始")

                // ---- 阶段 5：视频录制 ----
                // 失败不回滚：音频已经可用，整体回滚会把用户的录音一起丢掉。
                // 但要明确告知「本次只有音频」，不能让用户录完才发现没有画面。
                phase = RecordingStartupPhase.VIDEO_READY
                cameraXDataSource.startVideoRecording(lectureId)
                if (!cameraXDataSource.isVideoRecording()) {
                    videoRecordingFailed = true
                    _recordingWarning.value = "视频未在录制，本次仅保存音频"
                    LogTrack.lectureW(lectureId, "VIDEO_START_DEGRADED",
                        "audioOnly=true videoRecording=false")
                    try {
                        lectureRepo.updateProcessingState(
                            lectureId,
                            stage = "VIDEO_START_FAILED",
                            stageDetail = "视频录制启动失败，本次仅保存音频"
                        )
                    } catch (e: Exception) {
                        // 状态写失败不能让已经开始的录制陪葬；取消仍要继续传播。
                        e.rethrowIfCancellation()
                        LogTrack.lectureE(lectureId, "VIDEO_START_STATE_SAVE_FAILED",
                            e.message ?: "", e)
                    }
                }

                isRunning.set(true)
                _sessionState.value = SessionState.RECORDING
                LogTrack.lectureI(lectureId, "SESSION_STATE", "old=STARTING_RECORDING new=RECORDING")
                startCaptureTimer()
                startCaptureProcessor()
                startDurationUpdate()

                // 必须返回带 audioPath 的会话：调用方用它显示与收尾，
                // 返回创建时的原始 session 会丢掉刚写入的录音路径。
                Result.success(updatedSession)
            } catch (e: Exception) {
                LogTrack.lectureE(lectureId, "STARTUP_FAILED",
                    "phase=$phase reason=${e.message}", e)
                return rollbackStartup(lectureId, phase, startupFailureMessage(phase, e), e, session)
            }
        }
    }

    /** 启动失败时展示给用户的提示，按失败阶段区分；异常信息只作补充。 */
    private fun startupFailureMessage(phase: RecordingStartupPhase, cause: Throwable): String {
        val detail = cause.message?.takeIf { it.isNotBlank() }
        return when (phase) {
            RecordingStartupPhase.SESSION_CREATED -> "会话创建失败"
            RecordingStartupPhase.CAMERA_READY ->
                detail?.let { "相机初始化失败: $it" } ?: "相机初始化失败"
            RecordingStartupPhase.AUDIO_READY ->
                detail?.let { "录音启动失败: $it" } ?: "录音启动失败"
            RecordingStartupPhase.FOREGROUND_READY -> "后台录制服务启动失败，录制已取消"
            RecordingStartupPhase.VIDEO_READY -> "录制启动失败"
        }
    }

    /**
     * 启动失败回滚：按 [rollbackSteps] 逆序释放已建立的资源，并终结会话行。
     *
     * 必须跑在 NonCancellable 里：启动被取消（用户退出录制页）时同样要释放相机、
     * 停掉已开的录音，否则下一场录制拿不到硬件，DB 里还会留下 RECORDING_IN_PROGRESS
     * 的孤儿会话。资源释放完毕后把取消异常重新抛出，取消不能变成「启动失败」。
     *
     * 单步失败只记日志不中断：回滚要尽力把剩下的资源也释放掉。
     */
    private suspend fun rollbackStartup(
        lectureId: String,
        failedAt: RecordingStartupPhase,
        reason: String,
        cause: Throwable?,
        session: LectureSession
    ): Result<LectureSession> = withContext(NonCancellable) {
        LogTrack.lectureE(lectureId, "STARTUP_ROLLBACK", "failedAt=$failedAt reason=$reason", cause)
        // 视频阶段默认按「仅录音」降级，只有取消这类主动中止才需要连视频一起停。
        val alsoStopVideo = failedAt == RecordingStartupPhase.VIDEO_READY
        rollbackSteps(failedAt, alsoStopVideo).forEach { step ->
            try {
                when (step) {
                    RecordingRollbackStep.STOP_VIDEO ->
                        if (cameraXDataSource.isVideoRecording()) cameraXDataSource.stopVideoRecording()
                    RecordingRollbackStep.STOP_FOREGROUND -> stopForegroundService()
                    RecordingRollbackStep.STOP_AUDIO ->
                        if (audioRecordRepo.isRecording()) audioRecordRepo.stopRecording()
                    RecordingRollbackStep.RELEASE_CAMERA -> cameraXDataSource.releaseCamera()
                    RecordingRollbackStep.FINALIZE_SESSION -> finalizeFailedStartup(session, reason)
                }
            } catch (e: Exception) {
                LogTrack.lectureE(lectureId, "STARTUP_ROLLBACK_STEP_FAILED",
                    "step=$step reason=${e.message}", e)
            }
        }
        isRunning.set(false)
        isStopping.set(false)
        _sessionState.value = SessionState.FAILED
        cause?.rethrowIfCancellation()
        Result.failure(500, reason)
    }

    /**
     * 终结一条启动失败的会话行。
     *
     * processingStatus 保持 NONE：什么都没产出，本来就没进入处理流程；写成
     * PROCESSING_FAILED 会被 getInterruptedSessions() 匹配上，对一场没有音频也没有
     * 视频的会话做无意义恢复。
     */
    private suspend fun finalizeFailedStartup(fallback: LectureSession, reason: String) {
        // currentSession 是启动过程中最新的快照（可能已带 audioPath），优先用它。
        val base = currentSession ?: fallback
        val failed = base.copy(
            isCompleted = true,
            endTime = System.currentTimeMillis(),
            recordingState = LectureSession.RecordingState.FAILED,
            processingStatus = ProcessingStatus.NONE,
            processingProgress = 0,
            processingStage = "STARTUP_FAILED",
            processingStageDetail = reason,
            lastError = reason
        )
        val saved = lectureRepo.saveSession(failed)
        currentSession = failed
        if (!saved.isSuccess) {
            LogTrack.lectureE(failed.lectureId, "STARTUP_FINALIZE_SAVE_FAILED", saved.message)
        }
    }

    // ---- 停止录制 (幂等) ----

    suspend fun stopRecording(): LectureSession {
        // 整个停止序列必须 NonCancellable。stopRecording 跑在 RecordViewModel 的
        // viewModelScope 里；点停止后 UI 导航离开录制页 → viewModelScope.cancel() →
        // 会把还在收尾的协程一并取消。实机复现：音频停了(AUDIO_FINALIZED)后直接抛
        // JobCancellationException，VIDEO_STOP_REQUESTED 从未打印 → stopVideoRecording()
        // 不执行 → CameraX 录像以 ERROR_SOURCE_INACTIVE 收尾、视频 0 字节损坏。
        // NonCancellable 保证一旦开始停止就跑完(音频+视频+相机释放)，不受 scope 取消影响。
        return withContext(NonCancellable) {
            sessionMutex.withLock { stopRecordingLocked() }
        }
    }

    /**
     * 停止序列本体（调用方 stopRecording 已持有 sessionMutex）。拆成独立函数是为了让
     * 内部 return 走普通函数返回——withContext 非 inline，若把函数体留在 withLock
     * lambda 里，return 无法穿越 withContext 边界（编译报 "'return' is prohibited here"）。
     */
    private suspend fun stopRecordingLocked(): LectureSession {
        // 已经正常停完的会话再来一次 stop，必须直接返回既有结果，不能重跑停止序列。
        // 实机复现（session 13f92c14）：悬浮面板的停止按钮点了之后面板自动收起，
        // 录制页的 Compose 停止按钮又露出来，用户再点一下 → 第二次 stop 进来时
        // activeRecording 已是 null → stopVideoRecording() 返回空串 → 判定
        // VIDEO_STOP_FAILED，把上一次 RECORDING_SUCCESS 的结果整个覆盖掉，
        // 连带 111MB 的原始录像被当成「没有视频」，合成退化成 PPT 图片幻灯片。
        if (!isRunning.get() && currentSession?.isCompleted == true) {
            LogTrack.lectureW(currentLectureId, "SESSION_STOP_IGNORED",
                "already completed — returning previous result state=${currentSession?.recordingState}")
            return currentSession!!
        }
        if (isStopping.get() || _sessionState.value == SessionState.STOPPING_CAPTURE ||
                _sessionState.value == SessionState.STOPPING_VIDEO ||
                _sessionState.value == SessionState.STOPPING_AUDIO ||
                _sessionState.value == SessionState.FINALIZING_MEDIA) {
                LogTrack.lectureW(currentLectureId, "SESSION_STOP_REQUESTED",
                    "already stopping — ignoring duplicate stop state=${_sessionState.value}")
                return currentSession ?: createFallbackSession("", null, LectureSession.RecordingState.FAILED)
            }

            isStopping.set(true)
            LogTrack.lectureI(currentLectureId, "SESSION_STOP_REQUESTED",
                "sessionId=$currentLectureId generation=$sessionGeneration")
            LogTrack.lectureI(currentLectureId, "RECORDING_STOPPING")
            LogTrack.lectureI(currentLectureId, "SESSION_STATE", "old=RECORDING new=STOPPING_CAPTURE")

            _sessionState.value = SessionState.STOPPING_CAPTURE
            stopCaptureTimer()
            stopCaptureProcessor()
            LogTrack.lectureI(currentLectureId, "LIFECYCLE", "oldState=RECORDING newState=STOPPING_CAPTURE sessionId=$currentLectureId generation=$sessionGeneration")

            // 1. 音频停止（先停止音频，确保 flush 完成后再处理视频）
            _sessionState.value = SessionState.STOPPING_AUDIO
            LogTrack.lectureI(currentLectureId, "LIFECYCLE", "oldState=STOPPING_CAPTURE newState=STOPPING_AUDIO sessionId=$currentLectureId generation=$sessionGeneration")
            val audioPath = withContext(Dispatchers.IO) {
                try { audioRecordRepo.stopRecording() }
                catch (e: Exception) {
                    LogTrack.lectureE(currentLectureId, "AUDIO_STOP_FAILED", e.message ?: "", e)
                    currentSession?.audioPath ?: ""
                }
            }
            LogTrack.lectureI(currentLectureId, "AUDIO_FINALIZED", audioPath)

            // 2. 视频停止（等待 Finalize 完成）
            _sessionState.value = SessionState.STOPPING_VIDEO
            LogTrack.lectureI(currentLectureId, "LIFECYCLE", "oldState=STOPPING_AUDIO newState=STOPPING_VIDEO sessionId=$currentLectureId generation=$sessionGeneration")
            LogTrack.lectureI(currentLectureId, "VIDEO_STOP_REQUESTED")
            var videoFinalizeError: String? = null
            val videoPath = try {
                val path = cameraXDataSource.stopVideoRecording()
                if (path.isNotEmpty()) {
                    videoFilePath = path
                    val integrityOk = cameraXDataSource.checkMp4Integrity(path)
                    if (integrityOk) {
                        videoRecordingFailed = false
                        LogTrack.lectureI(currentLectureId, "VIDEO_FINALIZED_OK", path)
                        LogTrack.lectureI(currentLectureId, "VIDEO_SOURCE_ORIGINAL", "path=$path")
                    } else {
                        videoRecordingFailed = true
                        videoFinalizeError = if (cameraXDataSource.isVideoRecordingSuccessful())
                            "VIDEO_INTEGRITY_FAILED" else "VIDEO_FINALIZE_FAILED"
                        LogTrack.lectureE(currentLectureId, videoFinalizeError!!, path)
                    }
                    path
                } else {
                    videoRecordingFailed = true
                    videoFinalizeError = "VIDEO_STOP_FAILED"
                    LogTrack.lectureE(currentLectureId, videoFinalizeError, "empty path")
                    null
                }
            } catch (e: Exception) {
                LogTrack.lectureE(currentLectureId, "VIDEO_STOP_FAILED", e.message ?: "", e)
                videoRecordingFailed = true
                videoFinalizeError = "VIDEO_STOP_FAILED"
                null
            }

            // 3. Camera 释放（确认 activeRecording 已清空后再释放）
            try {
                // 防御检查：确保 VideoRecording Finalize 已完成
                if (cameraXDataSource.isVideoRecording()) {
                    LogTrack.lectureW(currentLectureId, "CAMERA_RELEASE_WARNING", "activeRecording still present")
                }
                cameraXDataSource.releaseCamera()
            } catch (e: Exception) { LogTrack.lectureE(currentLectureId, "CAMERA_RELEASE_FAILED", e.message ?: "", e) }

            stopForegroundService()

            // 文件验证
            _sessionState.value = SessionState.FINALIZING_MEDIA
            LogTrack.lectureI(currentLectureId, "LIFECYCLE", "oldState=STOPPING_VIDEO newState=FINALIZING_MEDIA sessionId=$currentLectureId generation=$sessionGeneration")
            val videoFileOk = videoPath != null && File(videoPath).exists()
            val audioFileOk = audioPath.isNotEmpty() && File(audioPath).exists()
            LogTrack.lectureI(currentLectureId, "FILES_VERIFIED", "video=$videoFileOk audio=$audioFileOk")

            val endTime = System.currentTimeMillis()
            val durationMs = endTime - (currentSession?.startTime ?: endTime)

            // 细粒度状态判断
            val finalRecordingState = when {
                // 视频最终化失败
                !videoRecordingFailed && videoFileOk && audioFileOk ->
                    LectureSession.RecordingState.SUCCESS
                videoFinalizeError == "VIDEO_FINALIZE_FAILED" ->
                    LectureSession.RecordingState.VIDEO_FINALIZE_FAILED
                videoFinalizeError == "VIDEO_INTEGRITY_FAILED" ->
                    LectureSession.RecordingState.VIDEO_INTEGRITY_FAILED
                videoFinalizeError == "VIDEO_STOP_FAILED" ->
                    LectureSession.RecordingState.VIDEO_STOP_FAILED
                !audioFileOk ->
                    LectureSession.RecordingState.AUDIO_STOP_FAILED
                else ->
                    LectureSession.RecordingState.FAILED
            }

            // PPT 状态：如果 PPT 有失败但视频成功，保持 recordingState = SUCCESS，pptState 单独标记
            // PPT correction 失败不影响 recordingState
            val finalPptState = when {
                _imageCount.value > 0 -> LectureSession.ProcessingSubState.PENDING
                else -> LectureSession.ProcessingSubState.IDLE
            }

            val session = currentSession?.copy(
                endTime = endTime, durationMs = durationMs,
                audioPath = audioPath, videoPath = videoPath,
                imageCount = _imageCount.value, isCompleted = true,
                isVideoGenerated = !videoRecordingFailed && videoPath != null,
                processingStatus = ProcessingStatus.PENDING, processingProgress = 0,
                processingStage = ProcessingStatus.PENDING, processingStageDetail = "等待 Worker 处理",
                recordingState = finalRecordingState,
                transcriptionState = LectureSession.ProcessingSubState.PENDING,
                aiState = LectureSession.ProcessingSubState.PENDING,
                pptState = finalPptState
            ) ?: createFallbackSession(audioPath, videoPath, finalRecordingState)

            lectureRepo.saveSession(session)
            currentSession = session

            timelineManager.recordEvent(session.lectureId, LectureTimelineItem.TYPE_SESSION_STOP, "讲座结束")
            LogTrack.lectureI(currentLectureId, "RECORDING_COMPLETED", "state=$finalRecordingState videoErr=$videoFinalizeError")
            LogTrack.lectureI(currentLectureId, "SESSION_STOP_COMPLETED", "sessionId=$currentLectureId")

            // 录制会话生命周期结束 → 立即回到 IDLE，允许下一场录制开始
            // 后台处理（WorkManager/ASR/AI）属于具体 lectureId，不阻塞新 session
            _sessionState.value = SessionState.IDLE
            isRunning.set(false)
            isStopping.set(false)
            _recordingWarning.value = null
            LogTrack.lectureI(currentLectureId, "LIFECYCLE", "oldState=FINALIZING_MEDIA newState=IDLE sessionId=$currentLectureId generation=$sessionGeneration")
            LogTrack.lectureI(currentLectureId, "SESSION_READY_FOR_NEXT", "sessionId=$currentLectureId generation=$sessionGeneration")
            return session
    }

    // ---- PPT 拍照 ----

    /**
     * PPT 拍照核心逻辑
     *
     * 关键设计：
     *  - 使用 captureScope（独立于 sessionScope），stopRecording() 不会取消已提交的拍照
     *  - currentCapture 守卫防止重复请求
     *  - CancellationException 单独处理，不标记为 PPT_CAPTURE_FAILED
     *  - 拍照成功后立即调度 PPT correction（fire-and-forget）
     */
    suspend fun capturePptImage(lectureId: String): Result<CaptureImage> {
        // 快速路径：session 已停止或正在停止时拒绝新请求
        if (isStopping.get()) {
            LogTrack.lectureW(lectureId, "PPT_CAPTURE_REJECTED_SESSION_STOPPING",
                "isStopping=true")
            return Result.failure(400, "CAPTURE_REJECTED_SESSION_STOPPING")
        }
        if (!isRunning.get()) {
            LogTrack.lectureW(lectureId, "PPT_CAPTURE_REJECTED_NOT_RUNNING")
            return Result.failure(400, "Session is not running")
        }
        if (lectureId != currentLectureId) {
            LogTrack.lectureW(lectureId, "PPT_CAPTURE_REJECTED_OLD_SESSION")
            return Result.failure(400, "Old session")
        }

        // currentCapture 守卫：防止重复请求
        val captureId = UUID.randomUUID().toString()
        if (!currentCapture.compareAndSet(null, captureId)) {
            LogTrack.lectureCapture(lectureId, "CAPTURE_DUPLICATE_REQUEST", captureId,
                "ignored captureId=$captureId currentState=${_sessionState.value} existingCapture=${currentCapture.get()}")
            return Result.failure(400, "CAPTURE_ALREADY_IN_PROGRESS")
        }

        // PPT_CAPTURE_REQUEST: 拍照请求日志
        // 立即捕获时间戳 — 用户触发瞬间，不等相机操作完成
        val captureElapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val captureAudioTimestampUs = audioRecordRepo.getCurrentRecordingOffsetUs()
        val captureSessionRelativeMs = if (sessionStartElapsedRealtimeNanos > 0) {
            (captureElapsedRealtimeNanos - sessionStartElapsedRealtimeNanos) / 1_000_000
        } else 0L

        LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_REQUEST", captureId,
            "countBefore=${_imageCount.value} recordingState=${_sessionState.value} " +
            "cameraState=${cameraXDataSource.cameraState.value} " +
            "audioTimestampUs=${captureAudioTimestampUs} " +
            "sessionRelativeMs=${captureSessionRelativeMs}")

        val result: Result<CaptureImage> = try {
            captureMutex.withLock {
                // PPT_CAPTURE_START: 拍照开始
                LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_START", captureId)

                // Step 1: CameraX 拍照 → JPEG 写入
                val imagePath = cameraXDataSource.captureImage(lectureId)

                // Step 2: 验证 JPEG 文件完整性
                val imageFile = File(imagePath)
                if (!imageFile.exists()) {
                    LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_FAILED", captureId,
                        "reason=JPEG_FILE_NOT_FOUND path=$imagePath")
                    LogTrack.lectureI(lectureId, "PPT_COUNT", "count=${_imageCount.value} (unchanged)")
                    return@withLock Result.failure(500, "JPEG file not found")
                }
                val fileSize = imageFile.length()
                if (fileSize <= 0) {
                    LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_FAILED", captureId,
                        "reason=JPEG_FILE_EMPTY path=$imagePath")
                    LogTrack.lectureI(lectureId, "PPT_COUNT", "count=${_imageCount.value} (unchanged)")
                    return@withLock Result.failure(500, "JPEG file empty")
                }

                // Step 3: 创建 CaptureImage 记录并持久化（使用预先捕获的时间戳）
                val existingCount = captureImageRepo.countImagesByLectureId(lectureId)
                val captureImage = CaptureImage(
                    captureId = captureId, lectureId = lectureId,
                    imagePath = imagePath, audioTimestampUs = captureAudioTimestampUs,
                    correctedImagePath = null, orderIndex = existingCount,
                    createTime = System.currentTimeMillis(),
                    sessionRelativeMs = captureSessionRelativeMs
                )
                captureImageRepo.saveImage(captureImage)
                LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_SUCCESS", captureId,
                    "path=$imagePath size=$fileSize countAfter=${_imageCount.value + 1}")
                timelineManager.recordEvent(lectureId, LectureTimelineItem.TYPE_PPT_CAPTURE, imagePath)

                // Step 4: 去重保护 — 每个 captureId 只允许计数一次
                val isNewCapture = processedCaptureIds.add(captureId)
                if (!isNewCapture) {
                    LogTrack.lectureW(lectureId, "PPT_CAPTURE_DUPLICATE", "captureId=$captureId already processed")
                    return@withLock Result.success(captureImage)
                }

                // Step 5: 拍照计数 +1
                val oldCount = _imageCount.value
                _imageCount.value = oldCount + 1
                LogTrack.lectureI(lectureId, "PPT_COUNT_UPDATED", "oldCount=$oldCount newCount=${_imageCount.value}")
                LogTrack.lectureI(lectureId, "PPT_COUNT", "count=${_imageCount.value}")

                // Step 6: 同步更新 currentSession
                currentSession = currentSession?.copy(imageCount = _imageCount.value)

                // Step 7: 调度 PPT 透视矫正
                try {
                    schedulePptCorrection(lectureId, captureId, imagePath)
                } catch (e: Exception) {
                    LogTrack.lectureE(lectureId, "PPT_CORRECTION_SCHEDULE_FAILED", e.message ?: "", e)
                }

                Result.success(captureImage)
            }
        } catch (e: CancellationException) {
            LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_CANCELLED", captureId,
                "reason=session_stop")
            throw e
        } catch (e: Exception) {
            LogTrack.lectureCapture(lectureId, "PPT_CAPTURE_FAILED", captureId,
                "reason=${e.message ?: "unknown"}")
            LogTrack.lectureI(lectureId, "PPT_COUNT", "count=${_imageCount.value} (unchanged)")
            Result.failure(500, e.message ?: "抓拍失败")
        } finally {
            currentCapture.set(null)
            LogTrack.lectureCapture(lectureId, "CAPTURE_STATE", captureId,
                "old=IN_PROGRESS new=IDLE captureId=$captureId")
        }

        return result
    }

    fun getCurrentRecordingOffsetUs(): Long = audioRecordRepo.getCurrentRecordingOffsetUs()
    suspend fun rebindPreviewSurface(previewView: PreviewView? = null) =
        cameraXDataSource.rebindPreviewSurface(previewView)
    fun isVideoRecording(): Boolean = cameraXDataSource.isVideoRecording()
    fun isRecording(): Boolean = isRunning.get()
    fun getCurrentSession(): LectureSession? = currentSession
    fun getTimelineManager(): TimelineManager = timelineManager

    /**
     * 释放录制会话资源（用户录课中途退出 App 时由 ViewModel.onCleared 触发）。
     *
     * 与 stopRecording() 的区别：这里不关心产物完整性，只保证硬件资源一定被回收。
     */
    fun release() {
        if (isStopping.get() && isRunning.get()) return
        isStopping.set(true)
        isRunning.set(false)
        _recordingWarning.value = null
        sessionScope.launch {
            stopCaptureTimer(); stopCaptureProcessor(); stopDurationUpdate()
            try { cameraXDataSource.releaseCamera() } catch (_: Exception) { }
            // 必须停音频。旧实现这里漏了 stopRecording()，导致用户录课中途退出后
            // AudioRecord / MediaCodec / MediaMuxer 继续写盘，而前台通知已经消失。
            if (audioRecordRepo.isRecording()) {
                try { audioRecordRepo.stopRecording() } catch (_: Exception) { }
            }
            try { stopForegroundService() } catch (_: Exception) { }
        }
        // 只取消"当前正在等待的拍照请求"，不要取消 captureScope 本身：
        // captureScope 是 Singleton 持有的 SupervisorJob，一旦 cancel 整个 scope 永久失效，
        // 第二场录制的自动截帧会静默停摆且无任何日志。
        captureProcessorJob?.cancel()
        captureProcessorJob = null
    }

    // ---- 内部方法 ----

    private fun startCaptureTimer() {
        captureTimerJob?.cancel(); captureTimerJob = null
        val myGen = sessionGeneration
        captureTimerJob = sessionScope.launch {
            while (isActive && isRunning.get() && !isStopping.get()) {
                delay(captureIntervalMs)
                if (sessionGeneration != myGen) return@launch
                if (isRunning.get() && !isStopping.get() && currentLectureId.isNotEmpty())
                    captureChannel.trySend(Unit)
            }
        }
    }

    private fun stopCaptureTimer() { captureTimerJob?.cancel(); captureTimerJob = null }
    private fun startCaptureProcessor() {
        captureProcessorJob?.cancel(); captureProcessorJob = null
        val myGen = sessionGeneration
        // 使用 captureScope（独立于 sessionScope），确保 stopRecording() 不会取消已提交的拍照
        captureProcessorJob = captureScope.launch {
            try {
                for (msg in captureChannel) {
                    if (sessionGeneration != myGen) {
                        LogTrack.lectureI(currentLectureId, "STALE_CALLBACK_IGNORED",
                            "callbackGeneration=$myGen currentGeneration=$sessionGeneration type=CaptureProcessor")
                        return@launch
                    }
                    if (isStopping.get()) continue
                    if (isRunning.get() && currentLectureId.isNotEmpty()) {
                        try {
                            capturePptImage(currentLectureId)
                        } catch (e: CancellationException) {
                            // captureScope 被取消 → 正常退出
                            return@launch
                        } catch (_: Exception) {
                            // 单个拍照失败不影响后续定时拍照
                        }
                    }
                }
            } catch (e: CancellationException) {
                // captureProcessorJob 被 cancel → for 循环的 channel.receive() 抛出 CancellationException
                // 这是正常停止流程，不是错误
                LogTrack.lectureI(currentLectureId, "CAPTURE_CANCELLED",
                    "processor cancelled, generation=$myGen")
            }
        }
    }
    private fun stopCaptureProcessor() {
        // 只取消 processor job（停止新请求），不取消 captureScope（允许已提交的拍照完成）
        captureProcessorJob?.cancel()
        captureProcessorJob = null
        while (captureChannel.tryReceive().isSuccess) { }
    }
    private fun startDurationUpdate() {
        durationUpdateJob?.cancel(); durationUpdateJob = null
        val myGen = sessionGeneration
        durationUpdateJob = sessionScope.launch {
            while (isActive && isRunning.get() && sessionGeneration == myGen) {
                _recordedDurationMs.value = audioRecordRepo.getCurrentRecordingOffsetUs() / 1000
                delay(100)
            }
        }
    }
    private fun stopDurationUpdate() { durationUpdateJob?.cancel(); durationUpdateJob = null }

    private fun schedulePptCorrection(lectureId: String, captureId: String, imagePath: String) {
        val inputData = workDataOf(
            PptCorrectionWorker.KEY_LECTURE_ID to lectureId,
            PptCorrectionWorker.KEY_CAPTURE_ID to captureId,
            PptCorrectionWorker.KEY_IMAGE_PATH to imagePath
        )
        val workRequest = OneTimeWorkRequest.Builder(PptCorrectionWorker::class.java)
            .setInputData(inputData)
            .setBackoffCriteria(BackoffPolicy.LINEAR, WORKER_BACKOFF_DELAY_MS, TimeUnit.MILLISECONDS)
            .addTag("ppt_correction_${captureId}")
            .build()

        val workName = "${PPT_CORRECTION_WORK_NAME_PREFIX}_${captureId}"
        LogTrack.lectureCapture(lectureId, "PPT_CORRECTION_ENQUEUED", captureId)

        val workManager = WorkManager.getInstance(context)
        workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.KEEP, workRequest)

        // 直接更新状态为 ENQUEUED（Worker 内部会更新为 SUCCEEDED/FAILED）
        // 不使用 observeForever — 避免 LiveData 后台线程错误
        sessionScope.launch {
            try {
                captureImageRepo.updateCorrectionStatus(captureId, CaptureImage.CorrectionStatus.ENQUEUED)
            } catch (_: Exception) { }
        }
    }

    /**
     * 启动录制前台服务。
     *
     * @return false 表示服务没起来。调用方必须中止录制：没有前台服务就没有进程保活，
     *   切后台后录音会被系统回收，而用户完全看不出来。
     */
    private fun startForegroundService(lectureId: String): Boolean {
        return try {
            val intent = Intent(context, RecordForegroundService::class.java).apply {
                putExtra(RecordForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            context.startForegroundService(intent)
            true
        } catch (e: Exception) {
            LogTrack.lectureE(lectureId, "FOREGROUND_SERVICE_START_FAILED", e.message ?: "", e)
            false
        }
    }

    /**
     * 停止录制前台服务。
     *
     * 用 stopService 而不是再发一次 startForegroundService：停止流程与启动回滚都可能
     * 发生在应用退到后台之后，此时启动前台服务会被 Android 12+ 拒绝
     * （ForegroundServiceStartNotAllowedException），服务永远停不掉。
     */
    private fun stopForegroundService() {
        try {
            context.stopService(Intent(context, RecordForegroundService::class.java))
        } catch (e: Exception) {
            LogTrack.lectureE(currentLectureId, "FOREGROUND_SERVICE_STOP_FAILED", e.message ?: "", e)
        }
    }

    private fun createFallbackSession(
        audioPath: String, videoPath: String?, recordingState: String
    ): LectureSession = LectureSession(
        lectureId = currentLectureId.ifEmpty { UUID.randomUUID().toString() },
        title = DefaultLectureTitle.of(), durationMs = 0,
        startTime = System.currentTimeMillis(), endTime = System.currentTimeMillis(),
        audioPath = audioPath, videoPath = videoPath,
        imageCount = _imageCount.value, summaryText = null,
        isCompleted = true, isVideoGenerated = false,
        // 不能写 PROCESSING_COMPLETED。fallback 代表"录制结束但没拿到正常 session 对象"，
        // 音频/视频可能仍然存在且尚未后处理；标成 COMPLETED 会让它被所有 PENDING/IN_PROGRESS
        // 查询漏掉，成为永不恢复的孤儿会话。
        processingStatus = ProcessingStatus.PENDING, processingProgress = 0,
        processingStage = ProcessingStatus.PENDING, processingStageDetail = "等待 Worker 处理",
        lastError = "", errorCode = 0, createTime = System.currentTimeMillis(),
        recordingState = recordingState
    )
}