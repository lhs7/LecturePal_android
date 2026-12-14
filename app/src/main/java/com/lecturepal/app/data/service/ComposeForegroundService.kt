package com.lecturepal.app.data.service

import android.app.Notification
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.lecturepal.app.core.BaseForegroundService
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.data.local.Media3ComposeDataSource
import com.lecturepal.app.data.local.MediaInput
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 视频合成前台服务
 *
 * 🔴 此前这里的 startCompose() 是假桩：`val result = Result.success<Uri>()` 硬编码成功，
 * 通知瞬间显示"合成完成"却没产出任何视频。
 * 现在改为真正执行：
 *   1. 读取讲座音频（lecture_sessions.audioPath）
 *   2. 读取矫正后的 PPT 抓拍图（capture_images，用 sessionRelativeMs 作为时间轴）
 *   3. 读取字幕（subtitles 表，按 startTimeMs/endTimeMs 作时间轴）
 *   4. 交给 Media3ComposeDataSource（Transformer）合成：先出幻灯片+音频 MP4，
 *      再把字幕烧录进画面（两趟），最终一路含字幕的 MP4
 *   5. 结果保存到公共相册并回写 lecture_sessions.videoPath / isVideoGenerated
 *
 * 通过前台通知实时展示进度；失败时通知显示错误并停止。
 */
@AndroidEntryPoint
@UnstableApi
class ComposeForegroundService : BaseForegroundService() {

    @Inject
    lateinit var media3ComposeDataSource: Media3ComposeDataSource

    @Inject
    lateinit var lectureRepo: ILectureRepo

    @Inject
    lateinit var captureImageRepo: ICaptureImageRepo

    @Inject
    lateinit var scopedStorageDataSource: ScopedStorageDataSource

    @Inject
    lateinit var subtitleRepo: ISubtitleRepo

    private val coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var currentLectureId = ""
    private var currentProgress = 0
    private var currentStage = ""

    companion object {
        const val EXTRA_LECTURE_ID = "lecture_id"
        const val ACTION_CANCEL_COMPOSE = "cancel_compose"
        const val ACTION_START_COMPOSE = "start_compose"
        private const val TAG = "ComposeForegroundService"
        // 每张图最短展示时长（毫秒），避免时间戳异常导致 0 时长被跳过
        private const val MIN_IMAGE_DURATION_MS = 1000L

        // 进度平滑回退参数（应对 Media3 1.4.1 getProgress 提前停滞的 #1804）
        private const val STALL_THRESHOLD_MS = 8000L      // 真实进度停滞多久后开始平滑
        private const val SMOOTHED_RAMP_MS = 120_000L     // 从停滞点平滑推到上限的时长
        private const val SMOOTHED_PROGRESS_CAP = 95      // 平滑上限，永不到 100
        // 无有效时间戳时，按音频时长均匀分布
        private const val FALLBACK_TOTAL_MS_PER_IMAGE = 5000L
    }

    override fun getNotificationId(): Int = NOTIFICATION_ID_COMPOSE
    override fun getNotificationChannelId(): String = CHANNEL_ID_COMPOSE
    override fun getChannelName(): String = "视频合成"
    override fun getChannelDescription(): String = "视频合成前台服务，实时展示合成进度"

    override fun onCreate() {
        super.onCreate()
        LogTrack.d("ComposeForegroundService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        intent?.let {
            when (it.action) {
                ACTION_CANCEL_COMPOSE -> cancelCompose()
                ACTION_START_COMPOSE -> {
                    val lectureId = it.getStringExtra(EXTRA_LECTURE_ID)
                    if (lectureId != null) {
                        startCompose(lectureId)
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun startCompose(lectureId: String) {
        // 幂等：已在合成中则忽略重复请求
        if (media3ComposeDataSource.isComposing()) {
            LogTrack.d("Compose already in progress, ignoring", lectureId, "COMPOSE_ALREADY_RUNNING")
            return
        }

        currentLectureId = lectureId
        currentProgress = 0
        currentStage = "准备中"
        LogTrack.d("Starting video composition for lecture: $lectureId", lectureId, "COMPOSE_START")
        updateNotification(createNotification())

        coroutineScope.launch {
            try {
                // 1. 读取讲座会话与音频
                val sessionResult = lectureRepo.getSessionById(lectureId)
                val session = sessionResult.data
                if (session == null) {
                    notifyFailed("无法获取讲座会话")
                    return@launch
                }
                val audioPath = session.audioPath
                if (audioPath.isEmpty()) {
                    notifyFailed("讲座没有音频，无法合成")
                    return@launch
                }
                val audioFile = File(audioPath)
                if (!audioFile.exists()) {
                    notifyFailed("音频文件不存在: $audioPath")
                    return@launch
                }

                // 2. 读取矫正后的 PPT 抓拍图
                val images = captureImageRepo.getImagesByLectureId(lectureId)
                    .filter { (it.correctedImagePath ?: it.imagePath).isNotEmpty() }
                if (images.isEmpty()) {
                    notifyFailed("没有 PPT 抓拍图，无法合成")
                    return@launch
                }

                // 3. 构造 MediaInput 列表（图片 + 时间轴）。
                // 用音频文件的真实时长而非 session.durationMs（后者可能为 0 或与实际
                // 有偏差），保证幻灯片总长与音轨严格等长，结尾不黑屏、不截断。
                val audioDurationMs = readMediaDurationMs(audioFile)
                    .takeIf { it > 0 } ?: session.durationMs
                val mediaInputs = buildImageInputs(images, audioDurationMs)

                // 3b. 读取字幕（用于烧录进画面；为空则只出幻灯片+音频）
                val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
                LogTrack.lectureI(lectureId, "COMPOSE_INPUTS",
                    "images=${mediaInputs.size} subtitles=${subtitles.size} " +
                        "audio=$audioPath durationMs=${session.durationMs}")

                // 4. 启动进度轮询 → 更新通知
                val progressJob = startProgressPolling()

                // 5. 执行合成（音频作为背景音轨 + 幻灯片画面 + 字幕烧录）
                currentStage = "合成中"
                updateNotification(createNotification())
                val outputPath = media3ComposeDataSource.composeVideo(
                    lectureId = lectureId,
                    mediaInputs = mediaInputs,
                    backgroundMusicUri = Uri.fromFile(audioFile),
                    subtitles = subtitles
                )

                progressJob.cancel()
                currentStage = "保存中"
                currentProgress = 100
                updateNotification(createNotification())

                // 6. 保存到公共相册（尽力而为，失败不阻塞回写）
                val saved = scopedStorageDataSource.copyVideoToPublicAlbum(
                    outputPath, "lecture_${lectureId.take(8)}"
                )
                LogTrack.lectureI(lectureId, "COMPOSE_SAVE_PUBLIC",
                    "saved=$saved outputPath=$outputPath")

                // 7. 回写 DB：videoPath + isVideoGenerated（由 DAO 一并置位）
                lectureRepo.updateVideoPath(lectureId, outputPath)
                LogTrack.lectureI(lectureId, "COMPOSE_DB_UPDATED", "videoPath=$outputPath")

                LogTrack.d("Video composition completed", lectureId, "COMPOSE_COMPLETE")
                updateNotification(createCompletedNotification())

                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    stopSelf()
                }, 3000)
            } catch (e: Exception) {
                LogTrack.e("Video composition failed: ${e.message}", sessionId = lectureId, stage = "COMPOSE_ERROR")
                notifyFailed(e.message ?: "合成失败")
            }
        }
    }

    /**
     * 根据抓拍图的 sessionRelativeMs 构造 MediaInput.Image 列表。
     *
     * 时间轴规则：
     *   - 有有效时间戳（任一 > 0）→ 用时间戳，强制单调不减
     *   - 全为 0/无效 → 按音频时长均匀分布
     *   - 最后一张图延伸覆盖到音频结尾，保证视频轨与音频等长
     *   - 每张图至少 [MIN_IMAGE_DURATION_MS]
     */
    private fun buildImageInputs(
        images: List<CaptureImage>,
        audioDurationMs: Long
    ): List<MediaInput> {
        val sorted = images.sortedBy { it.sessionRelativeMs }
        val n = sorted.size
        if (n == 0) return emptyList()

        val totalMs = if (audioDurationMs > 0) audioDurationMs else n * FALLBACK_TOTAL_MS_PER_IMAGE
        val hasValidTimestamps = sorted.any { it.sessionRelativeMs > 0 }

        val starts = LongArray(n)
        if (hasValidTimestamps) {
            var prev = 0L
            for (i in 0 until n) {
                val raw = sorted[i].sessionRelativeMs
                // 🔴 第一张图必须从 0 开始，不能用 sessionRelativeMs（比如 3s）。
                // 否则首尾图时长之和不等于音频总长：视频轨短了"首次抓拍间隔"那么多，
                // 画面整体左移、与音频/字幕错位，结尾还会黑屏。
                // 语义上也合理：抓拍前的时刻，屏幕上本就是这张 PPT。
                val t = if (i == 0) 0L else if (raw > 0) raw else prev
                val s = maxOf(t, prev)
                starts[i] = s
                prev = s
            }
        } else {
            for (i in 0 until n) starts[i] = totalMs * i / n
        }

        return sorted.mapIndexed { i, img ->
            val start = starts[i]
            val end = if (i < n - 1) {
                maxOf(starts[i + 1], start + MIN_IMAGE_DURATION_MS)
            } else {
                maxOf(totalMs, start + MIN_IMAGE_DURATION_MS)
            }
            val durationUs = (end - start) * 1000L
            // 🔴 只在"成功矫正"（MODE_CORRECTED）时才用矫正图。旧的低分回退结果
            // 虽然也有 correctedImagePath，但内容是扭曲废片或原图副本；直接用它
            // 会让合成视频里出现变形幻灯片。回退原图更安全。
            val useCorrected = img.correctionMode == com.lecturepal.app.data.local.PerspectiveCorrector.MODE_CORRECTED &&
                !img.correctedImagePath.isNullOrEmpty()
            val path = if (useCorrected) img.correctedImagePath!! else img.imagePath
            MediaInput.Image(Uri.fromFile(File(path)), durationUs)
        }
    }

    /**
     * 读取媒体文件的真实时长（毫秒）。失败返回 0，由调用方回退。
     * 原始 .aac 是 MediaMuxer 写的 MP4 容器，MediaMetadataRetriever 可直接读。
     */
    private fun readMediaDurationMs(file: File): Long {
        return try {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
        } catch (e: Exception) {
            LogTrack.e("readMediaDurationMs failed: ${e.message}", sessionId = currentLectureId, stage = "COMPOSE_AUDIO_DUR")
            0L
        }
    }

    /** 轮询 Transformer 进度，实时刷新通知 */
    private fun startProgressPolling(): Job {
        return coroutineScope.launch {
            try {
                // 🔴 Media3 1.4.1 的 transformer.getProgress() 在部分视频上会提前停在 ~60%
                // （issue #1804，1.1.1/1.2.1 正常），直到 onCompleted 才跳 100%。表现是进度条
                // 卡住"像死了"几分钟，最后突然完成。这里加平滑回退：真实进度停滞超过
                // STALL_THRESHOLD_MS 后，按停滞时长把显示值缓慢推向 SMOOTHED_PROGRESS_CAP
                // （永不越过真实值、永不到 100，完成仍由 onCompleted 置 100）。真实进度一旦
                // 恢复更高值则以真实为准。
                var displayProgress = 0
                var lastRealProgress = 0
                var stallStartMs = 0L
                while (media3ComposeDataSource.isComposing()) {
                    val real = media3ComposeDataSource.getComposeProgress().value
                    val now = SystemClock.elapsedRealtime()
                    if (real != lastRealProgress) {
                        lastRealProgress = real
                        stallStartMs = 0L
                    } else if (real < SMOOTHED_PROGRESS_CAP && stallStartMs == 0L) {
                        stallStartMs = now
                    }

                    displayProgress = if (stallStartMs != 0L) {
                        val stalledFor = now - stallStartMs
                        if (stalledFor > STALL_THRESHOLD_MS) {
                            // 停滞越久越接近上限，但封顶在 SMOOTHED_PROGRESS_CAP
                            val smoothed = (real + (SMOOTHED_PROGRESS_CAP - real) *
                                (stalledFor - STALL_THRESHOLD_MS).toFloat() / SMOOTHED_RAMP_MS).toInt()
                            maxOf(real, smoothed.coerceAtMost(SMOOTHED_PROGRESS_CAP))
                        } else real
                    } else real

                    if (displayProgress != currentProgress) {
                        currentProgress = displayProgress
                        updateNotification(createNotification())
                    }
                    delay(500)
                }
            } catch (e: Exception) {
                LogTrack.e("Compose progress polling error: ${e.message}", sessionId = currentLectureId, stage = "COMPOSE_PROGRESS")
            }
        }
    }

    private fun cancelCompose() {
        LogTrack.d("Canceling video composition", currentLectureId, "COMPOSE_CANCEL")
        coroutineScope.launch {
            // 🔴 先完成取消再 stopSelf：此前 launch 后立刻 stopSelf，onDestroy 的
            // cancelChildren 会把这条取消协程一并杀掉，transformer.cancel() 可能
            // 从未执行，导出成孤儿（半成品残留、进度停更）。
            media3ComposeDataSource.cancelCompose()
            // 等合成协程收尾（onError → 删半成品文件），最多 5s，再停服务
            var waitedMs = 0L
            while (media3ComposeDataSource.isComposing() && waitedMs < 5000) {
                delay(100)
                waitedMs += 100
            }
            stopSelf()
        }
    }

    private fun notifyFailed(message: String) {
        updateNotification(createFailedNotification(message))
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            stopSelf()
        }, 5000)
    }

    override fun createNotification(): Notification {
        return buildNotification(
            title = "视频合成中",
            content = "$currentStage - $currentProgress%",
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_media_play
        )
    }

    private fun createCompletedNotification(): Notification {
        return buildNotification(
            title = "视频合成完成",
            content = "讲座视频已生成，可在播放页查看",
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_media_play
        )
    }

    private fun createFailedNotification(message: String): Notification {
        return buildNotification(
            title = "视频合成失败",
            content = message,
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_dialog_alert
        )
    }

    override fun onDestroy() {
        // 🔴 兜底取消正在跑的 Transformer，防止服务被系统销毁/异常停止后导出成孤儿。
        // 必须走主线程同步入口（onDestroy 就在主线程，满足 Transformer 线程约束）；
        // 仅靠下面 cancelChildren → suspendCancellableCoroutine 的 invokeOnCancellation
        // 会在任意线程调 transformer.cancel()，不可靠。两道兜底都保留。
        media3ComposeDataSource.cancelComposeOnMainThread()
        coroutineScope.coroutineContext[Job]?.cancelChildren()
        super.onDestroy()
        LogTrack.d("ComposeForegroundService destroyed", currentLectureId, "COMPOSE_DESTROY")
    }
}
