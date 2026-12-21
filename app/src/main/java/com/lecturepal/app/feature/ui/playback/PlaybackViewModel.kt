package com.lecturepal.app.feature.ui.playback

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.Media3ComposeDataSource
import androidx.media3.common.util.UnstableApi
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.service.ComposeForegroundService
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.model.isMediaFileMissing
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import com.lecturepal.app.domain.usecase.AudioSliceUseCase
import com.lecturepal.app.domain.usecase.CapturePptUseCase
import com.lecturepal.app.domain.usecase.ExportNotesUseCase
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import com.lecturepal.app.domain.usecase.LocalAiSummaryUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import javax.inject.Inject

@HiltViewModel
class PlaybackViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase,
    private val localAiSummaryUseCase: LocalAiSummaryUseCase,
    private val aiAnalysisUseCase: AiAnalysisUseCase,
    private val audioSliceUseCase: AudioSliceUseCase,
    private val capturePptUseCase: CapturePptUseCase,
    private val exportNotesUseCase: ExportNotesUseCase,
    private val media3ComposeDataSource: Media3ComposeDataSource,
    private val scopedStorageDataSource: ScopedStorageDataSource,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState

    private val _rebuildProgress = MutableStateFlow(0)
    val rebuildProgress: StateFlow<Int> = _rebuildProgress

    private val _subtitles = MutableStateFlow<List<Subtitle>>(emptyList())
    val subtitles: StateFlow<List<Subtitle>> = _subtitles

    private val _audioSlices = MutableStateFlow<List<AudioSlice>>(emptyList())
    val audioSlices: StateFlow<List<AudioSlice>> = _audioSlices

    private val _captureImages = MutableStateFlow<List<CaptureImage>>(emptyList())
    val captureImages: StateFlow<List<CaptureImage>> = _captureImages

    /** 一次性提示（导出成功路径、字幕保存失败等），UI 消费后调 [consumeMessage]。 */
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    fun consumeMessage() {
        _message.value = null
    }

    /** 用户拒绝了「读相册视频」权限：说清楚为什么找不回，别只留一个没反应的按钮。 */
    fun onAlbumPermissionDenied() {
        _message.value = "没有相册权限，无法从《讲忆》相册里找回这段视频"
    }

    /** 笔记导出进行中，UI 用来禁用入口、防止连点导出多份文件。 */
    private val _exportingNotes = MutableStateFlow(false)
    val exportingNotes: StateFlow<Boolean> = _exportingNotes

    /**
     * 已经自动触发过合成的会话。防止「合成失败 → 刷新页面 → 再触发」的死循环：
     * 同一个 ViewModel 实例内每场讲座只自动补一次，之后只留手动按钮。
     */
    private val autoComposeAttempted = mutableSetOf<String>()

    /** 这些处理终态代表「抓拍图 + 音频已经就绪」，可以拿去合成。 */
    private val composableStates = setOf(
        LectureSession.ProcessingStatus.COMPLETED,
        LectureSession.ProcessingStatus.PARTIAL_AI_FAILED,
        LectureSession.ProcessingStatus.PARTIAL_SUBTITLE_FAILED
    )

    sealed class UiState {
        object Loading : UiState()
        data class Loaded(
            val session: LectureSession,
            /**
             * 原始摄像头录像路径（`video_*.mp4`）。
             *
             * 合成成功后 [LectureSession.videoPath] 会被改写成 `final_*.mp4`，
             * 原片路径就不再出现在库表里；用户要求「合成版为主、原片也保留可看」，
             * 所以由 ViewModel 单独反查并随状态一起下发。
             */
            val rawVideoPath: String? = null,
            /**
             * 真正能播的地址（#52，2026-12-19）：DB 里 [LectureSession.videoPath]
             * 指向的文件还在就用它，不在就去相册反查 `Movies/讲忆` 里的成片。
             *
             * 可能是文件绝对路径，也可能是 `content://media/...`——播放器两种都认。
             * 为 null 表示「既没有内部文件、相册里也没有」，UI 不给播放入口。
             */
            val videoSource: String? = null,
            /** [videoSource] 是否来自相册兜底（UI 上要说明「内部文件已丢失」）。 */
            val videoFromAlbum: Boolean = false,
            /**
             * 会话标记了已合成，但 DB 里记的视频文件已经不在磁盘上（#52）。
             * 为 true 且 [videoSource] 为空时，UI 给「从相册找回视频」的入口。
             */
            val videoFileMissing: Boolean = false,
            /**
             * 库表记了 [LectureSession.audioPath]，但磁盘上找不到这个文件。
             *
             * 🔴 「字段非空」不等于「文件还在」（2026-12-21 真机，会话 c7952653）：
             * 那场 24 分钟的讲座恢复后只剩字幕和抓拍图，音频 / 录像都没回来，而
             * DB 里两列路径都在。状态卡只判字段非空，于是写着「音频 已生成」，
             * 旁边视频写「待合成」——用户看到的是一个根本不存在的音频和一个
             * 暗示「还有原片可合成」的视频，两边都在说假话。
             */
            val audioFileMissing: Boolean = false
        ) : UiState()
        object Rebuilding : UiState()
        data class Failed(val message: String) : UiState()
        object SliceAudio : UiState()
        object GenerateSubtitles : UiState()
        object CorrectImages : UiState()
        object Composing : UiState()
    }

    fun loadSession(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getSessionById(lectureId)
            if (result.isSuccess && result.data != null) {
                val resolved = resolveVideoSource(result.data)
                _uiState.value = UiState.Loaded(
                    session = result.data,
                    rawVideoPath = scopedStorageDataSource.findRawVideoPath(lectureId),
                    videoSource = resolved.source,
                    videoFromAlbum = resolved.fromAlbum,
                    videoFileMissing = resolved.fileMissing,
                    audioFileMissing = isRecordedFileMissing(result.data.audioPath)
                )
                loadSubtitles(lectureId)
                loadAudioSlices(lectureId)
                loadCaptureImages(lectureId)
                autoComposeIfNeeded(result.data)
                watchUntilTerminal(lectureId, result.data.processingStatus)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    /** 正在持续观察的讲座 id，防止重复订阅 */
    private var sessionWatchJob: Job? = null

    /**
     * 决定播放页用哪个视频源（#52，2026-12-19）。
     *
     * 顺序：DB 里记的路径文件存在且非空 → 直接用；否则去相册找这场讲座的成片。
     * 第二条是给「卸载重装 / `connectedAndroidTest` 清空私有目录」兜底的：
     * 内部文件没了，但相册副本还在，用户不该看到「视频文件无效」。
     *
     * 相册查询需要读媒体权限（见 AndroidManifest 的说明），没授权时查不到——
     * 所以这里同时回报「文件缺失」，UI 才能给出申请权限的入口。
     */
    /**
     * 库表里记了路径，但磁盘上找不到文件（或只剩 0 字节空壳）。
     *
     * 空路径返回 false——那是「从没录到」，和「录过但丢了」是两回事，状态卡分开显示。
     * 判据本体在 domain（`isMediaFileMissing`），首页列表用的是同一个函数。
     */
    private fun isRecordedFileMissing(path: String?): Boolean = isMediaFileMissing(path)

    private data class VideoResolution(
        val source: String?,
        val fromAlbum: Boolean,
        val fileMissing: Boolean
    )

    private suspend fun resolveVideoSource(session: LectureSession): VideoResolution {
        val path = session.videoPath?.takeIf { it.isNotBlank() }
        if (path != null) {
            val file = File(path)
            if (file.exists() && file.length() > 0L) {
                return VideoResolution(source = path, fromAlbum = false, fileMissing = false)
            }
        }
        val albumUri = scopedStorageDataSource.findAlbumVideoUri(session.lectureId)
        return VideoResolution(
            source = albumUri?.toString(),
            fromAlbum = albumUri != null,
            // 只有「本来该有文件却没了」才算缺失；从没合成过的会话不该弹恢复入口
            fileMissing = path != null
        )
    }

    /**
     * 用户刚授予「读相册视频」权限后重新解析视频源。
     *
     * 只改 [UiState.Loaded]，不触发整页重载：用户可能正停在「字幕」Tab 上。
     */
    fun refreshVideoSource() {
        viewModelScope.launch(Dispatchers.IO) {
            val current = _uiState.value as? UiState.Loaded ?: return@launch
            val resolved = resolveVideoSource(current.session)
            _uiState.value = current.copy(
                videoSource = resolved.source,
                videoFromAlbum = resolved.fromAlbum,
                videoFileMissing = resolved.fileMissing
            )
        }
    }

    /**
     * 处理还没到终态时，持续订阅这场讲座的 DB 行。
     *
     * 🔴 `getSessionById` 是一次性查询，页面打开后 DB 再变化不会反映到 UI：
     * 录完立刻点进详情页 →「字幕 暂无 / AI 待处理」；几分钟后 ASR 跑完，
     * 首页胶囊已经变成「待合成」，而这个页面依旧显示「暂无」，只能返回再进。
     * 此时点「合成视频」还会合成出一个没有烧录字幕的视频。
     *
     * 复用 `getAllSessions()` 的 Flow 过滤出本条（纯查询，不需要新增 DAO 方法，
     * 也就不需要 Room 迁移）。
     */
    private fun watchUntilTerminal(lectureId: String, initialStatus: String) {
        sessionWatchJob?.cancel()
        if (LectureSession.ProcessingStatus.isTerminal(initialStatus)) return
        sessionWatchJob = viewModelScope.launch(Dispatchers.IO) {
            lectureManageUseCase.getAllSessions()
                .map { list -> list.find { it.lectureId == lectureId } }
                .distinctUntilChanged()
                .collect { session ->
                    if (session == null) return@collect
                    val current = _uiState.value
                    // 只在「已加载」时刷新，别把 Composing / Rebuilding 等瞬时态覆盖掉
                    if (current is UiState.Loaded) {
                        // 视频源要跟着重算：处理完成 / 合成回写都会改 videoPath，
                        // 只更新 session 会让播放按钮仍指向旧路径（或空）。
                        val resolved = resolveVideoSource(session)
                        _uiState.value = current.copy(
                            session = session,
                            videoSource = resolved.source,
                            videoFromAlbum = resolved.fromAlbum,
                            videoFileMissing = resolved.fileMissing,
                            audioFileMissing = isRecordedFileMissing(session.audioPath)
                        )
                    }
                    if (LectureSession.ProcessingStatus.isTerminal(session.processingStatus)) {
                        // 处理结束：字幕 / 矫正图 / 摘要都可能刚落地，重新拉一遍
                        loadSubtitles(lectureId)
                        loadCaptureImages(lectureId)
                        sessionWatchJob?.cancel()
                    }
                }
        }
    }

    private fun loadSubtitles(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getSubtitlesByLectureId(lectureId)
            if (result.isSuccess) {
                _subtitles.value = result.data ?: emptyList()
            }
        }
    }

    private fun loadAudioSlices(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = audioSliceUseCase.getSlicesByLectureId(lectureId)
            if (result.isSuccess) {
                _audioSlices.value = result.data ?: emptyList()
            }
        }
    }

    private fun loadCaptureImages(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getImagesByLectureId(lectureId)
            if (result.isSuccess) {
                _captureImages.value = result.data ?: emptyList()
            }
        }
    }

    /**
     * 重新生成字幕与摘要（从已有音频重跑 ASR）。
     *
     * 🔴 此前这个方法叫 composeVideo、UI 按钮叫「合成视频」，但实际做的是重跑
     * 字幕+摘要——用户点「合成视频」永远不会生成视频，且 isVideoGenerated 恒为
     * false，导致反复重试。现在改名为真实行为。
     *
     * 真正的视频合成由 [composeVideo] 启动 [ComposeForegroundService] 完成
     * （Media3 Transformer：幻灯片+音频→MP4，再烧录字幕），结果回写
     * lecture_sessions.videoPath / isVideoGenerated。
     */
    fun rebuildSubtitlesAndSummary(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.Rebuilding
            _rebuildProgress.value = 5

            val sessionResult = lectureManageUseCase.getSessionById(lectureId)
            if (sessionResult.isSuccess && sessionResult.data != null) {
                val result = localAiSummaryUseCase.generateSubtitles(lectureId, "")
                if (result.isSuccess) {
                    _rebuildProgress.value = 70
                    // 🔴 摘要必须真的走 Provider。此前调的是
                    // LocalAiSummaryUseCase.generateSummary()，它只做
                    // `subtitles.joinToString(" ")`，不读 key、不调任何 Provider，
                    // 等于把整段字幕拼成一行当"摘要"。
                    if (aiAnalysisUseCase.isAnyProviderConfigured()) {
                        aiAnalysisUseCase.analyzeLecture(lectureId)
                    }
                    _rebuildProgress.value = 100
                    loadSubtitles(lectureId)
                    loadSession(lectureId)
                } else {
                    _uiState.value = UiState.Failed(result.message)
                }
            } else {
                _uiState.value = UiState.Failed("无法获取讲座会话")
            }
        }
    }

    fun generateSubtitles(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.GenerateSubtitles

            val result = localAiSummaryUseCase.generateSubtitles(lectureId, "")
            if (result.isSuccess) {
                loadSubtitles(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun sliceAudio(lectureId: String, startTimeMs: Long, endTimeMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.SliceAudio

            val result = audioSliceUseCase.sliceAudio(lectureId, startTimeMs, endTimeMs)
            if (result.isSuccess) {
                loadAudioSlices(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun correctImages(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.CorrectImages

            val result = capturePptUseCase.correctAllImages(lectureId)
            if (result.isSuccess) {
                loadCaptureImages(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    /**
     * 处理已完成、但还没合成时，进入本页自动补一次合成。
     *
     * 与 `LectureProcessingWorker.startAutoCompose()` 互补：Android 12+ 不允许
     * 后台启动前台服务，Worker 里那一次可能被系统拒绝；用户打开这一页时应用在
     * 前台，一定能启动。
     *
     * 🔴 刻意不复用 [composeVideo]：那个方法会把 uiState 置成 Composing 并阻塞
     * 轮询最长 15 分钟，用户一进页面就看不到内容。这里只启动服务 + 安静轮询，
     * 完成后再刷新数据。
     */
    // ComposeForegroundService 标了 media3 的 @UnstableApi（内部用 Transformer），
    // 引用它的类/常量要显式 opt-in，否则 lint 的 UnsafeOptInUsageError 报红。
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun autoComposeIfNeeded(session: LectureSession) {
        if (session.isComposedVideo || session.imageCount <= 0) return
        // 音频文件没了就别自动合成：校验输入必然失败，只会把会话推进 Failed
        // 并弹一条看不懂的报错（会话 c7952653 恢复后即如此）
        if (isRecordedFileMissing(session.audioPath)) return
        if (session.processingStatus !in composableStates) return
        if (media3ComposeDataSource.isComposing()) return
        if (!autoComposeAttempted.add(session.lectureId)) return

        viewModelScope.launch(Dispatchers.IO) {
            val originalVideoPath = session.videoPath ?: ""
            val intent = Intent(context, ComposeForegroundService::class.java).apply {
                action = ComposeForegroundService.ACTION_START_COMPOSE
                putExtra(ComposeForegroundService.EXTRA_LECTURE_ID, session.lectureId)
            }
            try {
                context.startForegroundService(intent)
                val finished = withTimeoutOrNull(900_000L) {
                    awaitComposeFinished(session.lectureId, originalVideoPath)
                }
                if (finished == true) {
                    loadSession(session.lectureId)
                }
            } catch (_: Exception) {
                // 启动失败就退回手动「合成视频」按钮，不打扰用户
            }
        }
    }

    /**
     * 启动视频合成。
     *
     * 实际合成跑在 [ComposeForegroundService]（后台 + 前台通知），本方法只负责：
     *   1. 启动服务
     *   2. 轮询 DB 直到 isVideoGenerated 置位（合成完成回写）
     *   3. 完成后刷新会话，播放页自动出现"播放视频"
     *
     * 用户中途离开本页面时 viewModelScope 会被取消，但服务仍在后台继续合成；
     * 重新进入时 loadSession 会读到最新状态。
     */
    fun composeVideo(lectureId: String) {
        viewModelScope.launch(Dispatchers.Main) {
            _uiState.value = UiState.Composing

            // 🔴 记住合成前的 videoPath。此前轮询用 isVideoGenerated 判断完成，
            // 但录制成功后 isVideoGenerated 已经是 true（LectureSessionManager:379），
            // 导致轮询第一次就通过——合成服务还没跑完就认为完成了，videoPath 还是原始录像。
            // 改为等 videoPath 变化：ComposeForegroundService 完成后会 updateVideoPath
            // 写入合成产物路径，与原始录像路径不同。
            val originalVideoPath = lectureManageUseCase.getSessionById(lectureId).data?.videoPath ?: ""

            val intent = Intent(context, ComposeForegroundService::class.java).apply {
                action = ComposeForegroundService.ACTION_START_COMPOSE
                putExtra(ComposeForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                _uiState.value = UiState.Failed("无法启动视频合成: ${e.message}")
                return@launch
            }

            // 🔴 完成监测改为 Room Flow 订阅：DB 回写 videoPath 的瞬间即触发，
            // 不再每秒查一次 DB（此前 1s×最多 900 次轮询，#27）。
            // 失败检测仍靠 isComposing 1s 轮询（轻量、够用）。
            val finished = withTimeoutOrNull(900_000L) {
                awaitComposeFinished(lectureId, originalVideoPath)
            }

            if (finished == true) {
                loadSession(lectureId)
                loadCaptureImages(lectureId)
            } else if (finished == false) {
                // 注意：不能先 loadSession——它会把 uiState 覆盖成 Loaded，
                // 失败提示就看不到了。
                _uiState.value = UiState.Failed("视频合成失败，请检查抓拍图片与音频后重试（详见通知）")
            } else {
                _uiState.value = UiState.Failed("视频合成超时，请稍后在通知中查看结果")
            }
        }
    }

    /**
     * 等合成完成。true = videoPath 已回写（成功）；false = 服务结束但未回写（失败/未启动）。
     *
     * 两路竞速：Room Flow 监听完成（即时）+ 1s 轮询 isComposing 检测失败。
     * 失败语义与此前一致：观察到「合成中→结束」但 videoPath 没变，或服务
     * 30 秒内都没进入合成状态（启动失败/被系统拒绝），判失败。
     */
    private suspend fun awaitComposeFinished(lectureId: String, originalVideoPath: String): Boolean =
        kotlinx.coroutines.coroutineScope {
            val race = kotlinx.coroutines.CompletableDeferred<Boolean>()

            val completionWatch = launch(Dispatchers.Default) {
                lectureManageUseCase.getAllSessions()
                    .map { list -> list.find { it.lectureId == lectureId } }
                    .filter { it != null && !it.videoPath.isNullOrEmpty() && it.videoPath != originalVideoPath }
                    .first()
                race.complete(true)
            }
            val failureWatch = launch(Dispatchers.Default) {
                var sawComposing = false
                var attempts = 0
                // 🔴 合成结束到 DB 回写之间有「保存相册 + updateVideoPath」两段工作
                // （ComposeForegroundService 的 Step 6/7），isComposing 在
                // composeVideo() 返回时就已经变 false，此时 DB 还没写。
                // 此前一看到 isComposing=false 立即判失败 → 合成成功却提示
                // 「视频合成失败」（真机复现）。改为合成结束后给 20 秒宽限期，
                // 期间只等不判；真正的成功信号由上面的 Room Flow 立刻送达。
                var endedAtMs = 0L
                while (true) {
                    delay(1000)
                    attempts++
                    if (media3ComposeDataSource.isComposing()) {
                        sawComposing = true
                    } else if (sawComposing) {
                        if (endedAtMs == 0L) endedAtMs = System.currentTimeMillis()
                        if (System.currentTimeMillis() - endedAtMs > 20_000L) {
                            race.complete(false)
                            break
                        }
                    } else if (attempts > 30) {
                        // 30 秒都没进入合成状态 → 服务没起来 / 被系统拒绝
                        race.complete(false)
                        break
                    }
                }
            }

            val result = race.await()
            completionWatch.cancel()
            failureWatch.cancel()
            result
        }

    fun deleteAudioSlice(sliceId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            audioSliceUseCase.deleteSlice(sliceId)
            loadAudioSlices((_uiState.value as? UiState.Loaded)?.session?.lectureId ?: "")
        }
    }

    fun exportSubtitlesToSrt(lectureId: String, outputPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            localAiSummaryUseCase.exportSubtitlesToSrt(lectureId, outputPath)
        }
    }

    fun updateTitle(lectureId: String, title: String) {
        viewModelScope.launch(Dispatchers.IO) {
            lectureManageUseCase.updateSessionTitle(lectureId, title)
            loadSession(lectureId)
        }
    }

    /**
     * 修正一条字幕的识别文本。
     *
     * 用例内部会把改后的字幕重写成会话目录里的 SRT/VTT——播放器读的是 VTT 文件，
     * 只改 DB 会出现「页面里改过了、视频里还是错字」。
     */
    fun updateSubtitleText(lectureId: String, subtitleId: String, newText: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = localAiSummaryUseCase.updateSubtitleText(lectureId, subtitleId, newText)
            if (result.isSuccess) {
                loadSubtitles(lectureId)
            } else {
                _message.value = result.message
            }
        }
    }

    /**
     * 导出 Markdown 笔记到 `Download/讲忆/`，成功后 Snackbar 显示落盘路径。
     *
     * 连点保护用 [_exportingNotes]：每次导出文件名带毫秒时间戳，连点会生成
     * 多份内容相同的 .md，用户还得自己去下载目录清理。
     */
    fun exportNotes(lectureId: String) {
        if (_exportingNotes.value) return
        viewModelScope.launch(Dispatchers.IO) {
            _exportingNotes.value = true
            try {
                val result = exportNotesUseCase.export(lectureId)
                _message.value = if (result.isSuccess) result.message else "导出失败：${result.message}"
            } finally {
                _exportingNotes.value = false
            }
        }
    }
}