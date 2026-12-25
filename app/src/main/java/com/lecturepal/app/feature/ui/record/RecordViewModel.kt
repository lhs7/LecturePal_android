package com.lecturepal.app.feature.ui.record

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.lifecycle.Observer
import com.lecturepal.app.data.manager.LectureSessionManager
import com.lecturepal.app.data.service.RecordFloatButtonService
import com.lecturepal.app.domain.model.DefaultLectureTitle
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.rethrowIfCancellation
import com.lecturepal.worker.LectureProcessingWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject

// ---- 统一录制 UI 状态 ----

data class LectureRecordingUiState(
    val isRecording: Boolean = false,
    val pptCaptureCount: Int = 0,
    val isCapturingPpt: Boolean = false,
    val lastPptCaptureResult: PptCaptureResult = PptCaptureResult.IDLE,
    val videoState: VideoState = VideoState.IDLE,
    val processingState: ProcessingState = ProcessingState.IDLE
)

enum class PptCaptureResult {
    IDLE,       // 未触发拍照
    CAPTURING,  // 拍照进行中
    SUCCESS,    // 拍照成功
    FAILED      // 拍照失败
}

enum class VideoState {
    IDLE,       // 未开始
    RECORDING,  // 录制中
    STOPPING,   // 停止中
    FINALIZED,  // 已完成
    FAILED      // 失败
}

enum class ProcessingState {
    IDLE,        // 未处理
    PROCESSING,  // 处理中
    COMPLETED,   // 完成
    FAILED       // 失败
}

@HiltViewModel
class RecordViewModel @Inject constructor(
    private val lectureSessionManager: LectureSessionManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    companion object {
        private const val BACKOFF_DELAY_MS = 10_000L // 10秒重试延迟
    }

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState

    private val _recordedDuration = MutableStateFlow(0L)
    val recordedDuration: StateFlow<Long> = _recordedDuration

    // 拍照计数统一由 LectureSessionManager 管理，ViewModel 只做透传
    val imageCount: StateFlow<Int> = lectureSessionManager.imageCount

    /** 录制期降级提示（如视频未启动）。由 manager 维护，这里只做透传。 */
    val recordingWarning: StateFlow<String?> = lectureSessionManager.recordingWarning

    // 处理阶段进度
    private val _processingProgress = MutableStateFlow(0)
    val processingProgress: StateFlow<Int> = _processingProgress

    private val _processingStage = MutableStateFlow("")
    val processingStage: StateFlow<String> = _processingStage

    // 拍照 UX 状态
    private val _isCapturingPpt = MutableStateFlow(false)
    val isCapturingPpt: StateFlow<Boolean> = _isCapturingPpt

    private val _lastPptCaptureResult = MutableStateFlow(PptCaptureResult.IDLE)
    val lastPptCaptureResult: StateFlow<PptCaptureResult> = _lastPptCaptureResult

    private var currentSession: LectureSession? = null

    /** 已经收过尾的 lectureId —— 防止「ViewModel 停止」与「sessionState 观察者」重复调度。 */
    private var finalizedLectureId: String? = null

    init {
        // 悬浮面板（ControlPanelService）直接调 LectureSessionManager.stopRecording()，
        // 完全绕过本 ViewModel —— 停止后 _uiState 永远停在 Recording：预览冻结、计时冻结、
        // 抓拍每次都失败；而 Compose 停止按钮又因 overlay 已授权被隐藏 → 用户卡死，
        // 只能退出页面重进。这是录制期唯一的正常停止入口，必现。
        // 这里订阅 manager 的状态机作为统一兜底：它回到 IDLE 而 UI 还在「录制中」，
        // 就按同一套收尾逻辑（落 Completed + 调度 Worker）结束。
        viewModelScope.launch {
            lectureSessionManager.sessionState.collect { state ->
                if (state == LectureSessionManager.SessionState.IDLE &&
                    _uiState.value is UiState.Recording
                ) {
                    val session = lectureSessionManager.getCurrentSession()
                    if (session != null && session.isCompleted) {
                        android.util.Log.d("RecordViewModel",
                            "SESSION_STOPPED_EXTERNALLY session=${session.lectureId}")
                        finishSession(session)
                    }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        lectureSessionManager.release()
    }

    sealed class UiState {
        object Idle : UiState()
        object Preparing : UiState()
        object Recording : UiState()
        data class Completed(val session: LectureSession) : UiState()
        data class Failed(val message: String) : UiState()
        object PermissionDenied : UiState()
    }

    fun startRecording() {
        // 检查 LectureSessionManager 是否处于可启动状态
        val sessionState = lectureSessionManager.sessionState.value
        if (sessionState != LectureSessionManager.SessionState.IDLE) {
            android.util.Log.w("RecordViewModel", "RECORD_START_REJECTED sessionState=$sessionState")
            _uiState.value = UiState.Failed("请等待当前操作完成后再开始录制")
            return
        }
        _uiState.value = UiState.Preparing
        android.util.Log.d("RecordViewModel", "RECORD_START_REQUESTED → Preparing")
    }

    /**
     * CameraPreview 就绪后，通过 LectureSessionManager 启动完整录课流程
     */
    fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        // 幂等守卫：manager 已经不在 IDLE 时直接返回。
        // 旧实现没有任何守卫，重复调用会走 manager 的「已在录制中」失败分支 →
        // uiState 变成 Failed → RecordScreen 退出录制界面 → onDispose/onCleared
        // 释放相机 → 正在进行的录制被它自己的第二次调用打断。
        // 实机复现（21:34:30）：先 SESSION_START_FAILED: 已在录制中，紧接着
        // VIDEO_FINALIZE_ERROR error=4 (SOURCE_INACTIVE)，会话卡在
        // RECORDING_IN_PROGRESS，用户看到的就是「突然录不了了」。
        val managerState = lectureSessionManager.sessionState.value
        if (managerState != LectureSessionManager.SessionState.IDLE) {
            // 已经在录了，不要再启一次会话 —— 但必须把预览重新绑到新的
            // PreviewView 上，否则旋转重建后画面全黑（见 CameraXDataSource
            // .rebindPreviewSurface 的注释）。
            android.util.Log.d("RecordViewModel",
                "INITIALIZE_CAMERA_REBIND_ONLY — manager already in $managerState")
            viewModelScope.launch {
                try {
                    lectureSessionManager.rebindPreviewSurface(previewView)
                } catch (e: Exception) {
                    android.util.Log.e("RecordViewModel",
                        "REBIND_ON_REINIT_FAILED: ${e.message}", e)
                }
            }
            return
        }
        viewModelScope.launch(Dispatchers.Main) {
            try {
                android.util.Log.d("RecordViewModel", "SESSION_START via LectureSessionManager")
                val result = withContext(Dispatchers.IO) {
                    lectureSessionManager.startRecording(
                        lifecycleOwner = lifecycleOwner,
                        previewView = previewView,
                        intervalMs = 5000L
                    )
                }

                if (result.isSuccess && result.data != null) {
                    currentSession = result.data
                    android.util.Log.d("RecordViewModel", "SESSION_START_SUCCESS session=${result.data.lectureId}")
                    _uiState.value = UiState.Recording
                    // 先把悬浮按钮服务拉起来,再刷新时长 —— 顺序不能反。
                    // overlay 授权后 RecordScreen 会隐藏自己的 Compose 停止按钮,
                    // 悬浮小按钮(→控制面板)是录制期间唯一的停止入口。
                    startOverlayButtonService()
                    // startDurationObserving() 是 while(录制中){delay(100)} 的循环,
                    // 直到停止录制才返回。旧实现在这里直接调用,导致它后面的
                    // startOverlayButtonService() 永远执行不到 —— 悬浮窗从未显示,
                    // 而 Compose 停止按钮又因 overlayGranted=true 被隐藏,
                    // 用户录制中完全无法停止。必须丢进独立协程。
                    viewModelScope.launch { startDurationObserving() }
                } else {
                    android.util.Log.e("RecordViewModel", "SESSION_START_FAILED: ${result.message}")
                    _uiState.value = UiState.Failed("录制启动失败: ${result.message}")
                }
            } catch (e: Exception) {
                // 页面退出导致的取消不是「启动失败」，不能显示错误页。
                e.rethrowIfCancellation()
                android.util.Log.e("RecordViewModel", "SESSION_START_EXCEPTION: ${e.message}", e)
                _uiState.value = UiState.Failed("录制启动失败: ${e.message}")
            }
        }
    }

    fun onPermissionsDenied() {
        _uiState.value = UiState.PermissionDenied
    }

    /**
     * Compose 重建 PreviewView 时重新绑定 SurfaceProvider
     */
    fun rebindPreviewSurface(previewView: PreviewView? = null) {
        viewModelScope.launch {
            try {
                lectureSessionManager.rebindPreviewSurface(previewView)
                android.util.Log.d("RecordViewModel", "PREVIEW_SURFACE_REBOUND")
            } catch (e: Exception) {
                android.util.Log.e("RecordViewModel", "PREVIEW_SURFACE_REBIND_FAILED: ${e.message}")
            }
        }
    }

    /**
     * 启动录制悬浮「停止」小按钮服务(系统级 overlay)。
     *
     * 该服务在录制期间显示可拖动的停止按钮,点击展开控制面板,录制结束自动消失。
     * 未授予 SYSTEM_ALERT_WINDOW 权限时不启动 —— RecordScreen 已做权限引导,
     * 这里兜底防御,避免服务内 addView 抛异常。
     */
    private fun startOverlayButtonService() {
        if (!Settings.canDrawOverlays(context)) {
            android.util.Log.w("RecordViewModel", "OVERLAY_PERMISSION_MISSING — float button disabled")
            return
        }
        try {
            context.startService(Intent(context, RecordFloatButtonService::class.java))
            android.util.Log.d("RecordViewModel", "OVERLAY_BUTTON_SERVICE_STARTED")
        } catch (e: Exception) {
            android.util.Log.e("RecordViewModel", "OVERLAY_BUTTON_START_FAILED: ${e.message}", e)
        }
    }

    /**
     * 手动拍照
     *
     * UX 状态机：
     *   IDLE → CAPTURING → SUCCESS / FAILED → IDLE (短暂显示结果后恢复)
     * 拍照失败只记录日志，不中断录音
     */
    fun captureImage() {
        if (_isCapturingPpt.value) {
            android.util.Log.w("PPT_CAPTURE", "CAPTURE_ALREADY_IN_PROGRESS — ignoring duplicate request")
            return
        }
        viewModelScope.launch {
            currentSession?.let { session ->
                _isCapturingPpt.value = true
                _lastPptCaptureResult.value = PptCaptureResult.CAPTURING
                try {
                    var result = lectureSessionManager.capturePptImage(session.lectureId)
                    // 周期自动拍照约 2s 一张，手动按下时若正在自动拍照，manager 层
                    // currentCapture 守卫会拒绝（CAPTURE_ALREADY_IN_PROGRESS）。
                    // 旧实现直接报"拍照失败，请重试"，用户以为坏了；实际等自动拍完再试即成功。
                    // 忙等时延迟重试一次（拍照全程 ~500ms，800ms 后大概率已释放）。
                    if (!result.isSuccess && result.message == "CAPTURE_ALREADY_IN_PROGRESS") {
                        kotlinx.coroutines.delay(800)
                        result = lectureSessionManager.capturePptImage(session.lectureId)
                    }
                    if (result.isSuccess) {
                        _lastPptCaptureResult.value = PptCaptureResult.SUCCESS
                        android.util.Log.d("PPT_CAPTURE", "MANUAL_CAPTURE_SUCCESS count=${lectureSessionManager.imageCount.value}")
                    } else {
                        _lastPptCaptureResult.value = PptCaptureResult.FAILED
                        android.util.Log.e("PPT_CAPTURE", "MANUAL_CAPTURE_FAILED: ${result.message}")
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // 用户结束录制导致的取消 → 不标记为失败，静默处理
                    android.util.Log.d("PPT_CAPTURE", "MANUAL_CAPTURE_CANCELLED_BY_SESSION_STOP")
                    // 不更新 _lastPptCaptureResult，保持 CAPTURING 直到 finally 重置
                } catch (e: Exception) {
                    _lastPptCaptureResult.value = PptCaptureResult.FAILED
                    android.util.Log.e("PPT_CAPTURE", "MANUAL_CAPTURE_EXCEPTION: ${e.message}", e)
                } finally {
                    _isCapturingPpt.value = false
                }
            }
        }
    }

    fun stopRecording() {
        viewModelScope.launch {
            _processingProgress.value = 0
            _processingStage.value = "正在停止录制..."

            try {
                val session = withContext(Dispatchers.IO) {
                    lectureSessionManager.stopRecording()
                }
                android.util.Log.d("RecordViewModel", "SESSION_STOP_SUCCESS session=${session.lectureId} recordingState=${session.recordingState}")
                finishSession(session)
            } catch (e: Exception) {
                android.util.Log.e("RecordViewModel", "SESSION_STOP_FAILED: ${e.message}", e)
                val fallbackSession = currentSession ?: LectureSession(
                    lectureId = "", title = DefaultLectureTitle.of(),
                    durationMs = _recordedDuration.value,
                    startTime = System.currentTimeMillis(), endTime = System.currentTimeMillis(),
                    audioPath = "", videoPath = null, imageCount = lectureSessionManager.imageCount.value,
                    summaryText = null, isCompleted = true, isVideoGenerated = false,
                    processingStatus = "PROCESSING_NONE", processingProgress = 0,
                    processingStage = "", processingStageDetail = "",
                    lastError = "", errorCode = 0, createTime = System.currentTimeMillis()
                )
                _uiState.value = UiState.Completed(fallbackSession)
            }
        }
    }

    /**
     * 停止后的统一收尾：调度 Worker + 落 Completed。
     *
     * [stopRecording]（用户点停止）与悬浮面板停止（sessionState 观察者）共用这一条路径，
     * 保证不管从哪个入口停下，结果完全一致。用 [finalizedLectureId] 去重。
     */
    private suspend fun finishSession(session: LectureSession) {
        if (finalizedLectureId == session.lectureId) {
            // 已经收过尾（两条路径同时到达）→ 只补一次 UI，不重复调度 Worker
            if (_uiState.value !is UiState.Completed) _uiState.value = UiState.Completed(session)
            return
        }
        finalizedLectureId = session.lectureId
        currentSession = session
        _processingProgress.value = 10
        _processingStage.value = "正在生成讲座资料..."

        // 调度门槛是「音频可用」而不是「视频成功」。
        // Worker 的第一步就是用 session.audioPath 做 ASR（不从视频抽音轨），
        // 视频失败只影响画面，字幕/AI 摘要都还能出。旧实现只对 SUCCESS 调度，
        // 导致 VIDEO_STOP_FAILED 的会话永久停在「处理中」——实机 646c1c39
        // 就是这样卡住的（视频路径为空但 13KB 音频完好）。
        val audioUsable = session.audioPath.isNotEmpty() &&
            File(session.audioPath).exists()
        when {
            audioUsable -> {
                if (session.recordingState != LectureSession.RecordingState.SUCCESS) {
                    android.util.Log.w("RecordViewModel",
                        "PARTIAL state=${session.recordingState} — scheduling Worker with audio fallback")
                }
                scheduleProcessingWorker(session)
            }
            else -> {
                android.util.Log.w("RecordViewModel",
                    "NO_AUDIO state=${session.recordingState} audio=${session.audioPath} — skipping Worker")
                _processingStage.value = "音频录制失败: ${session.recordingState}"
            }
        }

        // 立即显示完成状态 — 不等待 Worker 完成
        _uiState.value = UiState.Completed(session)
    }

    /**
     * 重置 UI 到 Idle 状态，允许开始新录制
     * 在用户点击"新建录制"或导航离开 Completed 页面时调用
     */
    fun resetToIdle() {
        _uiState.value = UiState.Idle
        _processingProgress.value = 0
        _processingStage.value = ""
        currentSession = null
        finalizedLectureId = null
    }

    /**
     * 调度 WorkManager 后台处理任务
     *
     * 状态链：SCHEDULE_REQUESTED → WORK_ENQUEUED → WORK_RUNNING → WORK_SUCCESS / WORK_FAILED
     * 通过 WorkInfo 观察实际执行结果，仅更新 progress/stage，不修改主 UI 状态
     * 主 UI 状态已在 stopRecording() 中设为 Completed
     */
    private fun scheduleProcessingWorker(session: LectureSession) {
        val inputData = workDataOf(
            LectureProcessingWorker.KEY_LECTURE_ID to session.lectureId,
            LectureProcessingWorker.KEY_VIDEO_URI to (session.videoPath ?: ""),
            LectureProcessingWorker.KEY_AUDIO_URI to session.audioPath
        )

        val workRequest = OneTimeWorkRequest.Builder(LectureProcessingWorker::class.java)
            .setInputData(inputData)
            .setBackoffCriteria(
                BackoffPolicy.LINEAR,
                BACKOFF_DELAY_MS,
                TimeUnit.MILLISECONDS
            )
            .addTag("lecture_processing_${session.lectureId}")
            .build()

        android.util.Log.d("RecordViewModel", "WORKER_SCHEDULE_REQUESTED for session=${session.lectureId}")
        LogTrack.lectureWorker(session.lectureId, "PROCESS_WORK_ENQUEUED", "lecture_processing")
        LogTrack.lectureI(session.lectureId, "PROCESSING_ENQUEUED", "sessionId=${session.lectureId}")

        val workManager = WorkManager.getInstance(context)

        // 使用 callbackFlow 包装 LiveData，消除 observeForever 直接调用
        val uniqueWorkName = "lecture_processing_${session.lectureId}"
        viewModelScope.launch {
            callbackFlow<WorkInfo?> {
                val observer = Observer<WorkInfo?> { workInfo -> trySend(workInfo) }
                val liveData = workManager.getWorkInfoByIdLiveData(workRequest.id)
                liveData.observeForever(observer)
                awaitClose {
                    liveData.removeObserver(observer)
                }
            }.collect { workInfo ->
                if (workInfo == null) return@collect
                val progress = workInfo.progress.getInt("progress", 0)
                val stage = workInfo.progress.getString("stage") ?: ""
                _processingProgress.value = progress

                when (workInfo.state) {
                    WorkInfo.State.ENQUEUED -> {
                        _processingStage.value = "准备处理..."
                        android.util.Log.d("RecordViewModel", "WORK_ENQUEUED for session=${session.lectureId}")
                    }
                    WorkInfo.State.RUNNING -> {
                        _processingStage.value = when (stage) {
                            "WORKER_START" -> "准备处理..."
                            "AUDIO_EXTRACTED" -> "音频提取完成"
                            "ASR_STARTED" -> "语音识别中..."
                            "ASR_FINISHED" -> "语音识别完成"
                            "SUBTITLE_GENERATED" -> "字幕生成完成"
                            else -> "正在生成讲座资料..."
                        }
                        android.util.Log.d("RecordViewModel", "WORK_RUNNING for session=${session.lectureId} stage=$stage")
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        _processingProgress.value = 100
                        _processingStage.value = "处理完成！"
                        android.util.Log.d("RecordViewModel", "WORK_SUCCESS for session=${session.lectureId}")
                    }
                    WorkInfo.State.FAILED -> {
                        _processingStage.value = "处理失败，请重试"
                        android.util.Log.e("RecordViewModel", "WORK_FAILED for session=${session.lectureId}")
                    }
                    WorkInfo.State.CANCELLED -> {
                        _processingStage.value = "处理已取消"
                        android.util.Log.w("RecordViewModel", "WORK_CANCELLED for session=${session.lectureId}")
                    }
                    else -> {}
                }
            }
        }

        workManager.enqueueUniqueWork(
            uniqueWorkName,
            ExistingWorkPolicy.KEEP,
            workRequest
        )
    }

    private suspend fun startDurationObserving() {
        while (lectureSessionManager.isRecording()) {
            _recordedDuration.value = lectureSessionManager.getCurrentRecordingOffsetUs() / 1000
            kotlinx.coroutines.delay(100)
        }
    }
}