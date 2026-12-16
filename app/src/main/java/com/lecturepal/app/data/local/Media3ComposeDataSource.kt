package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.RequiresApi
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.lecturepal.app.domain.model.Subtitle
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@RequiresApi(29)
@UnstableApi
class Media3ComposeDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private val TAG = "LecturePal_Video"

    private val _progressFlow = MutableStateFlow(0)
    private val _stageFlow = MutableStateFlow("")
    private val isComposing = AtomicBoolean(false)
    private val isCancelled = AtomicBoolean(false)
    private var transformer: Transformer? = null
    private var progressJob: Job? = null

    // 进度轮询共用的 scope。此前 startProgressPolling 每次新建 CoroutineScope，
    // 只 cancel job 不 cancel scope，每趟合成泄漏一个 scope（#24）。
    private val pollingScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // 单趟 Transformer 最长允许 15 分钟。讲座可能很长，两趟合成（幻灯片 + 字幕烧录）
    // 各自占用一个 withTimeout 窗口；此前 5 分钟对长讲座偏紧。
    private val composeTimeoutMs = 900_000L

    // 合成输出的统一画布尺寸。序列内所有图片/片段都会被缩放适配到此尺寸，
    // 避免"序列内分辨率不一致"导致 Transformer 失败。720x1280 / 1280x720 对
    // 幻灯片足够清晰，又不会像 1080x1920 那样明显拉长编码时间。
    private val TARGET_WIDTH = 720
    private val TARGET_HEIGHT = 1280

    /**
     * 按素材的真实朝向挑画布：横屏素材 → 1280x720，竖屏素材 → 720x1280。
     *
     * 🔴 此前画布写死竖屏 720x1280，注释理由是「讲座 PPT 多为竖屏拍摄」。但抓拍
     * 流本身是 16:9，透视矫正后的产物是**横屏**（真机实测 2176x1373、1990x1330…），
     * 于是一张 1.586 的横图被塞进 1:1.78 的竖画布，只占画面中间 35% 的高度，
     * 上下各 413px 全是黑边 —— 合成的成片看起来就是「竖屏里夹一条横条」。
     *
     * 取**中位数**而不是平均值：一张意外竖拍不会把整场画布拉歪。
     */
    private fun chooseCanvasSize(mediaInputs: List<MediaInput>): Pair<Int, Int> {
        val aspects = mediaInputs.filterIsInstance<MediaInput.Image>().mapNotNull { image ->
            val path = image.uri.path ?: return@mapNotNull null
            val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                android.graphics.BitmapFactory.decodeFile(path, options)
                if (options.outWidth > 0 && options.outHeight > 0) {
                    options.outWidth.toDouble() / options.outHeight.toDouble()
                } else null
            } catch (_: Exception) {
                null
            }
        }
        if (aspects.isEmpty()) return TARGET_WIDTH to TARGET_HEIGHT
        val median = aspects.sorted()[aspects.size / 2]
        return if (median >= 1.1) {
            TARGET_HEIGHT to TARGET_WIDTH   // 1280x720 横屏
        } else {
            TARGET_WIDTH to TARGET_HEIGHT   // 720x1280 竖屏
        }
    }

    fun getComposeProgress(): StateFlow<Int> = _progressFlow.asStateFlow()
    fun getComposeStage(): StateFlow<String> = _stageFlow.asStateFlow()
    fun isComposing(): Boolean = isComposing.get()

    suspend fun cancelCompose() {
        withContext(Dispatchers.Main) { cancelComposeOnMainThread() }
    }

    /**
     * 同步版取消，**必须在主线程调用**（Transformer 只允许在其创建线程操作）。
     * 供 ComposeForegroundService.onDestroy 兜底用——服务被系统销毁时没有协程
     * 可借，而 onDestroy 本身运行在主线程，恰好满足线程约束。
     */
    fun cancelComposeOnMainThread() {
        isCancelled.set(true)
        progressJob?.cancel()
        transformer?.cancel()
    }

    /**
     * 合成讲座视频。
     *
     * 两趟流程：
     *   Pass 1（始终执行）：[mediaInputs]（PPT 抓拍图 + 时间轴）+ [backgroundMusicUri]（音频）
     *     → slideshow.mp4（含画面+音频，无字幕）。
     *   Pass 2（仅当 [subtitles] 非空时执行）：把 slideshow.mp4 作为单个视频 item，
     *     叠加 [SubtitleOverlay] 烧录字幕 → final.mp4，删除 slideshow 中间产物。
     *
     * 字幕烧录单独成趟的原因见 [SubtitleOverlay] 的文档——序列里每个 EditedMediaItem
     * 的效果时间戳是本地从 0 起算的，挂在多图序列上会让字幕时间错位；对单段视频
     * 二次烧录才能拿到全局时间轴。
     */
    suspend fun composeVideo(
        lectureId: String,
        mediaInputs: List<MediaInput>,
        backgroundMusicUri: Uri? = null,
        subtitles: List<Subtitle>? = null
    ): String {
        android.util.Log.d(TAG, "=== composeVideo START ===")
        android.util.Log.d(TAG, "lectureId=$lectureId inputs=${mediaInputs.size} bgMusic=$backgroundMusicUri subtitles=${subtitles?.size ?: 0}")

        return withContext(Dispatchers.Default) {
            // 🔴 入口必须原子互斥（compareAndSet，不是 set）。ComposeForegroundService
            // 的「是否已在合成」检查发生在启动协程之前（TOCTOU），快速双击「重新合成」
            // 能让两个协程同时进来，共用 transformer / progressJob / isCancelled 字段：
            // 第二个覆盖第一个的 transformer，第一个无人取消继续导出 → 两个产物文件，
            // DB 只记一个。这里直接在数据源层拒绝并发。
            if (!isComposing.compareAndSet(false, true)) {
                throw IllegalStateException("已有合成任务在运行，请等待完成")
            }
            isCancelled.set(false)
            _progressFlow.value = 0
            _stageFlow.value = "初始化合成"

            var slideshowPath = ""
            var finalPath = ""

            try {
                // --- Pass 1: 幻灯片 + 音频 ---
                _stageFlow.value = "合成幻灯片画面"
                // 用 slideshow_ 前缀而不是 video_：见 createSlideshowFile 的注释
                slideshowPath = scopedStorageDataSource.createSlideshowFile(lectureId)
                android.util.Log.d(TAG, "Pass1 output: $slideshowPath")

                verifyInputMedia(mediaInputs, backgroundMusicUri)

                val slideshowComposition = buildComposition(mediaInputs, backgroundMusicUri)

                withTimeout(composeTimeoutMs) {
                    composeWithTransformer(slideshowComposition, slideshowPath)
                }

                if (isCancelled.get() || !verifyVideo(slideshowPath)) {
                    File(slideshowPath).delete()
                    throw Exception("幻灯片视频校验失败或已取消")
                }
                android.util.Log.d(TAG, "Pass1 done: $slideshowPath")

                // --- Pass 2: 字幕烧录（可选）---
                val hasSubtitles = !subtitles.isNullOrEmpty()
                if (hasSubtitles) {
                    _stageFlow.value = "烧录字幕"
                    _progressFlow.value = 0
                    finalPath = burnSubtitlesIntoVideo(slideshowPath, subtitles!!)
                    android.util.Log.d(TAG, "Pass2 done: $finalPath")
                    // 中间产物可删——字幕已烧进 final
                    File(slideshowPath).delete()
                } else {
                    finalPath = slideshowPath
                }

                _stageFlow.value = "完成"
                _progressFlow.value = 100
                // 🔴 清掉上一轮遗留的成片。每次重合成都生成新的 final_<ts>.mp4，
                // 旧的不删 → 改两三次字幕就多出几百 MB（再叠加「删课不清文件」更糟）。
                cleanupOldFinals(finalPath)
                finalPath
            } catch (e: CancellationException) {
                listOf(slideshowPath, finalPath).forEach { if (it.isNotEmpty()) File(it).delete() }
                throw e
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Video composition failed: ${e.message}", e)
                listOf(slideshowPath, finalPath).forEach { if (it.isNotEmpty()) File(it).delete() }
                throw e
            } finally {
                isComposing.set(false)
                withContext(Dispatchers.Main) {
                    progressJob?.cancel()
                    progressJob = null
                    transformer = null
                }
            }
        }
    }

    /**
     * 删除会话目录里除 [keepPath] 之外的旧成片（`final_*.mp4`）。
     *
     * 只删 final_ 前缀，绝不碰 `video_`（原始录像）和 `slideshow_`（Pass 1 中间产物）。
     */
    private fun cleanupOldFinals(keepPath: String) {
        try {
            val dir = File(keepPath).parentFile ?: return
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("final_") && it.absolutePath != keepPath }
                ?.forEach { old ->
                    if (!old.delete()) {
                        android.util.Log.w(TAG, "OLD_FINAL_DELETE_FAILED ${old.name}")
                    }
                }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "CLEANUP_OLD_FINALS_FAILED: ${e.message}")
        }
    }

    /**
     * Pass 2：把已合成的 [inputVideoPath] 作为单段视频，叠加字幕烧录到 [outputPath]。
     * 单个 EditedMediaItem → presentationTimeUs 即全局视频时间轴，字幕条目可直接按
     * startTimeUs/endTimeUs 匹配。
     */
    private suspend fun burnSubtitlesIntoVideo(
        inputVideoPath: String,
        subtitles: List<Subtitle>
    ): String {
        val input = File(inputVideoPath)
        val outDir = input.parentFile ?: throw Exception("无法定位输出目录")
        val outputPath = File(outDir, "final_${System.currentTimeMillis()}.mp4").absolutePath

        val overlay: TextureOverlay = SubtitleOverlay.fromSubtitles(subtitles)
        val overlayEffect = OverlayEffect(ImmutableList.of(overlay))
        val effects = Effects(/* audioProcessors= */ emptyList(), /* videoEffects= */ listOf(overlayEffect))

        val mediaItem = MediaItem.fromUri(Uri.fromFile(input))
        val editedItem = EditedMediaItem.Builder(mediaItem)
            .setEffects(effects)
            .build()
        // ⚠️ Media3 1.5+ 起 EditedMediaItemSequence(List) 构造器改为 private，
        // 必须走 Builder（升级 1.4.1→1.9.4 时编译报错处）。
        val composition = Composition.Builder(
            listOf(newSequence(editedItem))
        ).build()

        withTimeout(composeTimeoutMs) {
            composeWithTransformer(composition, outputPath)
        }

        if (!verifyVideo(outputPath)) {
            File(outputPath).delete()
            throw Exception("字幕烧录后的视频校验失败")
        }
        return outputPath
    }

    private fun verifyInputMedia(mediaInputs: List<MediaInput>, backgroundMusicUri: Uri?) {
        if (mediaInputs.isEmpty()) {
            throw Exception("No media inputs provided")
        }

        mediaInputs.forEachIndexed { index, input ->
            when (input) {
                is MediaInput.Image -> {
                    val file = File(input.uri.path ?: "")
                    if (!file.exists()) {
                        throw Exception("Image file not found at index $index: ${input.uri}")
                    }
                    android.util.Log.d(TAG, "Image $index: ${file.name}, duration: ${input.durationUs / 1000000.0}s")
                }
                is MediaInput.VideoClip -> {
                    val file = File(input.uri.path ?: "")
                    if (!file.exists()) {
                        throw Exception("Video file not found at index $index: ${input.uri}")
                    }
                    android.util.Log.d(TAG, "VideoClip $index: ${file.name}")
                }
            }
        }

        if (backgroundMusicUri != null) {
            val file = File(backgroundMusicUri.path ?: "")
            if (!file.exists()) {
                throw Exception("Background music file not found: $backgroundMusicUri")
            }
            android.util.Log.d(TAG, "Background music: ${file.name}")
        }
    }

    /**
     * 单 item 音视频序列。
     *
     * 🔴 Media3 1.9 起 `EditedMediaItemSequence(List/vararg)` 构造器被弃用，改用
     * `Builder(Set<TrackType>)` —— 参数是**要启用的轨道类型**，不是「要移除的效果」，
     * 且空集直接 `checkState(!trackTypes.isEmpty())` 崩溃（真机首测即复现：
     * EditedMediaItemSequence.java:108 IllegalStateException，合成 100% 失败）。
     * 单 item 场景直接用官方工厂方法最稳，避免再猜语义。
     */
    private fun newSequence(vararg items: EditedMediaItem): EditedMediaItemSequence =
        EditedMediaItemSequence.withAudioAndVideoFrom(items.toList())

    private fun buildComposition(mediaInputs: List<MediaInput>, backgroundMusicUri: Uri?): Composition {
        android.util.Log.d(TAG, "Building composition with ${mediaInputs.size} media items")

        // 🔴 序列里的矫正图尺寸各不相同（实测 2176x1373 / 1728x986 / 1990x1330…），
        // 而 Media3 Transformer 要求一个 EditedMediaItemSequence 内每段画面的分辨率一致，
        // 否则 ExportException 或输出异常。给每个 item 挂 Presentation 缩放效果，
        // 统一缩放进固定画布（SCALE_TO_FIT 等比缩放 + 留黑边，不拉伸变形）。
        // 画布朝向跟随素材（见 chooseCanvasSize），不再写死竖屏。
        val (canvasWidth, canvasHeight) = chooseCanvasSize(mediaInputs)
        android.util.Log.d(TAG, "CANVAS size=${canvasWidth}x$canvasHeight inputs=${mediaInputs.size}")
        val fitEffect = Presentation.createForWidthAndHeight(
            canvasWidth, canvasHeight, Presentation.LAYOUT_SCALE_TO_FIT
        )
        val fitEffects = Effects(emptyList(), listOf(fitEffect))

        val videoEditedItems = mutableListOf<EditedMediaItem>()

        for (i in mediaInputs.indices) {
            val input = mediaInputs[i]
            when (input) {
                is MediaInput.Image -> {
                    val imagePath = input.uri.path ?: input.uri.toString()
                    val imageMimeType = getImageMimeType(imagePath)
                    // 🔴 图片输入的时长必须设在 MediaItem 上(setImageDurationMs)，
                    // 只在 EditedMediaItem.setDurationUs 设是不够的——Media3 1.4.1 的
                    // ImageAssetLoader 构造时从 MediaItem 读 imageDurationMs，读不到会
                    // checkState 失败抛 IllegalStateException（真机已复现：
                    // ImageAssetLoader.<init> → VIDEO_FINALIZE_ERROR error=4）。
                    // setImageDurationMs 要求毫秒且 > 0。
                    val imageItem = MediaItem.Builder()
                        .setUri(input.uri)
                        .setMimeType(imageMimeType)
                        .setImageDurationMs(input.durationUs / 1000)
                        .build()
                    val editedImageItem = EditedMediaItem.Builder(imageItem)
                        .setDurationUs(input.durationUs)
                        // 🔴 ImageAssetLoader 构造器有两个 checkState(1.4.1 源码)：
                        //   checkState(durationUs != TIME_UNSET)  ← 上次已修
                        //   checkState(frameRate != RATE_UNSET_INT) ← 这个漏了，第 106 行崩这里
                        // 图片输入必须显式设帧率，否则 frameRate==RATE_UNSET_INT 抛
                        // IllegalStateException（真机复现：ImageAssetLoader.<init>:106）。
                        .setFrameRate(30)
                        .setEffects(fitEffects)
                        .build()
                    videoEditedItems.add(editedImageItem)
                    android.util.Log.d(TAG, "Added image: ${input.uri}, duration: ${input.durationUs / 1000000.0}s")
                }
                is MediaInput.VideoClip -> {
                    val videoItem = MediaItem.fromUri(input.uri)
                    val editedVideoItem = EditedMediaItem.Builder(videoItem)
                        .setEffects(fitEffects)
                        .build()
                    videoEditedItems.add(editedVideoItem)
                    android.util.Log.d(TAG, "Added video clip: ${input.uri}")
                }
            }
        }

        if (videoEditedItems.isEmpty()) {
            throw Exception("No video items created from media inputs")
        }

        val videoSequence = EditedMediaItemSequence.withAudioAndVideoFrom(videoEditedItems.toList())
        val sequences = mutableListOf<EditedMediaItemSequence>()
        sequences.add(videoSequence)

        if (backgroundMusicUri != null) {
            val audioItem = MediaItem.fromUri(backgroundMusicUri)
            val editedAudioItem = EditedMediaItem.Builder(audioItem).build()
            // 背景音乐是纯音频序列：显式只启用音频轨，否则 Transformer 会要求视频轨
            val audioSequence = EditedMediaItemSequence.withAudioFrom(listOf(editedAudioItem))
            sequences.add(audioSequence)
            android.util.Log.d(TAG, "Added background music sequence")
        }

        return Composition.Builder(sequences.toList()).build()
    }

    private fun getImageMimeType(imagePath: String): String {
        val lowerPath = imagePath.lowercase()
        return when {
            lowerPath.endsWith(".png") -> MimeTypes.IMAGE_PNG
            lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") -> MimeTypes.IMAGE_JPEG
            lowerPath.endsWith(".webp") -> MimeTypes.IMAGE_WEBP
            else -> MimeTypes.IMAGE_JPEG
        }
    }

    private suspend fun composeWithTransformer(
        composition: Composition,
        outputPath: String
    ) {
        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                android.util.Log.d(TAG, "Creating Transformer instance")
                transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .build()
                android.util.Log.d(TAG, "Transformer created successfully")

                startProgressPolling()

                val listener = object : Transformer.Listener {
                    override fun onCompleted(p0: Composition, p1: ExportResult) {
                        android.util.Log.d(TAG, "Transformation completed - ExportResult: $p1")
                        progressJob?.cancel()
                        _progressFlow.value = 100
                        continuation.resumeWith(kotlin.Result.success(Unit))
                    }

                    override fun onError(p0: Composition, p1: ExportResult, p2: ExportException) {
                        android.util.Log.e(TAG, "Transformation error - ExportResult: $p1, Exception: ${p2.message}", p2)
                        progressJob?.cancel()
                        continuation.resumeWith(kotlin.Result.failure(p2))
                    }
                }

                transformer?.addListener(listener)
                android.util.Log.d(TAG, "Starting transformation: $outputPath")
                transformer?.start(composition, outputPath)

                continuation.invokeOnCancellation {
                    android.util.Log.d(TAG, "Composition cancelled via coroutine")
                    progressJob?.cancel()
                    transformer?.cancel()
                }
            }
        }
    }

    private fun startProgressPolling() {
        progressJob = pollingScope.launch {
            val progressHolder = ProgressHolder()
            android.util.Log.d(TAG, "Progress polling started")
            try {
                while (!isCancelled.get()) {
                    try {
                        transformer?.getProgress(progressHolder)
                        val progress = (progressHolder.progress * 100).toInt()
                        _progressFlow.value = progress
                    } catch (e: Exception) {
                        android.util.Log.e(TAG, "Error getting progress: ${e.message}")
                    }
                    delay(500)
                }
            } catch (e: CancellationException) {
                android.util.Log.d(TAG, "Progress polling cancelled")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Progress polling error: ${e.message}", e)
            }
        }
    }

    private suspend fun verifyVideo(videoPath: String): Boolean {
        return withContext(Dispatchers.IO) {
            val file = File(videoPath)
            if (!file.exists() || file.length() < 1000) {
                android.util.Log.e(TAG, "Video file invalid: ${file.length()} bytes")
                return@withContext false
            }

            var extractor: MediaExtractor? = null
            try {
                extractor = MediaExtractor().apply {
                    setDataSource(videoPath)
                }

                val trackCount = extractor.trackCount
                var hasVideo = false
                var hasAudio = false

                for (i in 0 until trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME)
                    if (mime?.startsWith("video/") == true) {
                        hasVideo = true
                    } else if (mime?.startsWith("audio/") == true) {
                        hasAudio = true
                    }
                }

                if (!hasVideo || !hasAudio) {
                    android.util.Log.e(TAG, "Video verification failed: hasVideo=$hasVideo, hasAudio=$hasAudio")
                    return@withContext false
                }

                android.util.Log.d(TAG, "Video file verified: ${file.length()} bytes, tracks: $trackCount")
                return@withContext true
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Video verification failed: ${e.message}", e)
                return@withContext false
            } finally {
                extractor?.release()
            }
        }
    }

    suspend fun copyToPublicAlbum(videoPath: String, title: String): Boolean {
        return scopedStorageDataSource.copyVideoToPublicAlbum(videoPath, title)
    }
}
