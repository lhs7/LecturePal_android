package com.lecturepal.app.feature.ui.playback

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import com.lecturepal.app.core.LogTrack
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class VideoPlayerState(
    val isReady: Boolean = false,
    val isPlaying: Boolean = false,
    val durationMs: Long = 0,
    val currentPositionMs: Long = 0,
    val error: String? = null,
    val videoPath: String = "",
    val subtitlePath: String? = null,
    val subtitleEnabled: Boolean = true,
    /**
     * 当前视频**是否真的挂了可切换的 VTT 字幕轨**。
     *
     * 🔴 不能拿 `subtitlePath != null` 当条件：合成产物 `final_*.mp4` 的字幕已经
     * 烧进画面，`preparePlayer()` 会主动跳过 VTT（否则双重字幕），此时
     * `subtitlePath` 仍非空，UI 上却显示一个点了没反应的 CC 按钮。
     * 只有原始录像（`video_*.mp4` + 有内容的 .vtt）才是 true。
     */
    val hasSubtitleTrack: Boolean = false,
    val videoInfo: VideoInfo = VideoInfo(),
    /** 播放倍速，1.0 为原速。 */
    val speed: Float = 1f
)

data class VideoInfo(
    val exists: Boolean = false,
    val size: Long = 0,
    val duration: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val mime: String = "",
    val trackCount: Int = 0,
    val hasVideoTrack: Boolean = false,
    val rotationDegrees: Int = 0
)

@HiltViewModel
class VideoPlayerViewModel @Inject constructor(
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _playerState = MutableStateFlow(VideoPlayerState())
    val playerState: StateFlow<VideoPlayerState> = _playerState.asStateFlow()

    var exoPlayer: ExoPlayer? = null
        private set

    private var currentLectureId: String = ""

    fun preparePlayer(
        lectureId: String,
        videoPath: String,
        subtitlePath: String? = null,
        startTimeMs: Long = 0L
    ) {
        currentLectureId = lectureId
        viewModelScope.launch {
            // Step 1: 媒体完整性验证
            val info = verifyMedia(videoPath, lectureId)
            if (!info.exists || !info.hasVideoTrack || info.duration <= 0) {
                LogTrack.lectureE(lectureId, "VIDEO_PLAYER_VERIFY_FAILED",
                    "path=$videoPath size=${info.size} dur=${info.duration} ${info.width}x${info.height} mime=${info.mime} tracks=${info.trackCount}")
                _playerState.value = VideoPlayerState(
                    error = "视频文件无效: dur=${info.duration}ms hasVideo=${info.hasVideoTrack} size=${info.size}",
                    videoPath = videoPath,
                    subtitlePath = subtitlePath,
                    videoInfo = info
                )
                return@launch
            }

            LogTrack.lectureI(lectureId, "VIDEO_PLAYER_SOURCE",
                "path=$videoPath exists=${info.exists} size=${info.size} dur=${info.duration} ${info.width}x${info.height} mime=${info.mime} rotation=${info.rotationDegrees}")

            // 验证字幕文件
            val vttFile = subtitlePath?.let { File(it) }
            // 🔴 合成视频（final_*.mp4）的字幕已经烧进画面，再挂 VTT 字幕轨会产生
            // 双重字幕叠加（画面里一份 + 播放器渲染一份）。检测到合成产物时不挂 VTT。
            // 原始录像（video_*.mp4）没有烧录字幕，仍需挂 VTT，故不能无条件关闭。
            // 相册兜底的副本（content:// 且文件名是 MediaStore 的数字 id）同样是
            // 合成产物，按烧录处理。
            val subtitlesBurnedIn = videoPath.startsWith("content://") ||
                File(videoPath).name.startsWith("final_")
            val hasSubtitle = !subtitlesBurnedIn &&
                vttFile != null && vttFile.exists() && vttFile.length() > 0
            if (subtitlesBurnedIn) {
                LogTrack.lectureI(lectureId, "VIDEO_PLAYER_SUBTITLE_BURNED_IN",
                    "composed video already has burned-in subtitles, skip vtt=$subtitlePath")
            } else if (hasSubtitle) {
                LogTrack.lectureI(lectureId, "VIDEO_PLAYER_SUBTITLE",
                    "vtt=$subtitlePath size=${vttFile!!.length()}")
            } else if (subtitlePath != null) {
                LogTrack.lectureW(lectureId, "VIDEO_PLAYER_SUBTITLE_MISSING",
                    "vtt=$subtitlePath")
            }

            _playerState.value = VideoPlayerState(
                videoPath = videoPath,
                subtitlePath = subtitlePath,
                subtitleEnabled = hasSubtitle,
                hasSubtitleTrack = hasSubtitle,
                videoInfo = info,
                durationMs = info.duration
            )

            // Step 2: 创建 ExoPlayer
            releasePlayer()
            val player = withContext(Dispatchers.Main) {
                ExoPlayer.Builder(context)
                    .build()
                    .apply {
                        // 🔴 必须同时支持两种来源：会话目录里的文件路径，以及相册兜底
                        // 拿到的 content:// URI（#52）。用 File() 包 content URI 会拼成
                        // 一个不存在的路径，播放器直接报 400/404。
                        val uri = if (videoPath.startsWith("content://")) {
                            Uri.parse(videoPath)
                        } else {
                            Uri.fromFile(File(videoPath))
                        }
                        LogTrack.lectureI(lectureId, "VIDEO_PLAYER_URI", "uri=$uri")

                        // 构建 MediaItem，如果有字幕则添加 SubtitleConfiguration
                        // hasSubtitle 已蕴含 vttFile != null（见上方定义），直接写
                        // `hasSubtitle && vttFile != null` 第二个条件恒为真；用局部 val
                        // 承载非空引用，既消除冗余判断也让下面的引用可以 smart-cast。
                        val activeSubtitle: File? = if (hasSubtitle) vttFile else null
                        val mediaItem = if (activeSubtitle != null) {
                            val subtitleUri = Uri.fromFile(activeSubtitle)
                            val subtitleConfig = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                                .setMimeType(MimeTypes.TEXT_VTT)
                                .setLanguage("zh")
                                .setLabel("中文")
                                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                                .build()
                            MediaItem.Builder()
                                .setUri(uri)
                                .setSubtitleConfigurations(listOf(subtitleConfig))
                                .build()
                        } else {
                            MediaItem.fromUri(uri)
                        }
                        setMediaItem(mediaItem)
                        prepare()

                        // 从字幕行 / 搜索结果跳进来时带一个起始时刻。
                        // 🔴 不能在 prepare() 之后立刻 seekTo：此时媒体还没解析出
                        // 时长，seek 会被随后的 prepare 重置回 0。必须等 STATE_READY，
                        // 且只执行一次——seek 本身会再次触发 READY，不设标志位
                        // 会把用户之后的拖动位置反复拽回起点。
                        var initialSeekApplied = startTimeMs <= 0L

                        addListener(object : Player.Listener {
                            override fun onPlaybackStateChanged(state: Int) {
                                when (state) {
                                    Player.STATE_READY -> {
                                        LogTrack.lectureI(lectureId, "VIDEO_PLAYER_READY",
                                            "dur=${duration}ms")
                                        _playerState.value = _playerState.value.copy(
                                            isReady = true,
                                            durationMs = duration
                                        )
                                        if (!initialSeekApplied) {
                                            initialSeekApplied = true
                                            // duration 在未知时是 C.TIME_UNSET（负数），不能直接取 min
                                            val target = if (duration > 0L) {
                                                startTimeMs.coerceIn(0L, duration)
                                            } else {
                                                startTimeMs
                                            }
                                            LogTrack.lectureI(lectureId, "VIDEO_PLAYER_INITIAL_SEEK",
                                                "target=${target}ms")
                                            seekTo(target)
                                        }
                                    }
                                    Player.STATE_ENDED -> {
                                        _playerState.value = _playerState.value.copy(isPlaying = false)
                                    }
                                    Player.STATE_BUFFERING -> { }
                                    Player.STATE_IDLE -> { }
                                }
                            }

                            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                                LogTrack.lectureE(lectureId, "VIDEO_PLAYER_ERROR",
                                    "errorCode=${error.errorCode} msg=${error.message} path=$videoPath")
                                _playerState.value = _playerState.value.copy(
                                    error = "播放错误: ${error.message}"
                                )
                            }

                            override fun onPositionDiscontinuity(
                                oldPosition: Player.PositionInfo,
                                newPosition: Player.PositionInfo,
                                reason: Int
                            ) {
                                // seek / 轨切换后立刻同步一次位置
                                _playerState.value = _playerState.value.copy(
                                    currentPositionMs = newPosition.positionMs
                                )
                            }

                            override fun onIsPlayingChanged(isPlaying: Boolean) {
                                _playerState.value = _playerState.value.copy(isPlaying = isPlaying)
                                if (isPlaying) startPositionTicker() else stopPositionTicker()
                            }
                        })
                    }
            }
            exoPlayer = player
        }
    }

    fun toggleSubtitle() {
        val player = exoPlayer ?: return
        val current = _playerState.value.subtitleEnabled
        val newEnabled = !current
        _playerState.value = _playerState.value.copy(subtitleEnabled = newEnabled)

        if (newEnabled) {
            // 启用字幕：设置中文为首选
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setPreferredTextLanguage("zh")
                .setSelectUndeterminedTextLanguage(true)
                .build()
        } else {
            // 禁用字幕
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setPreferredTextLanguage(null)
                .setSelectUndeterminedTextLanguage(false)
                .build()
        }
        LogTrack.lectureI(currentLectureId, "VIDEO_SUBTITLE_TOGGLE",
            "enabled=$newEnabled")
    }

    fun togglePlayPause() {
        val player = exoPlayer ?: return
        // 🔴 播到结尾时 isPlaying=false 但 ExoPlayer 停在尾帧，直接 play() 不会重播
        // （必须 seek 回到开头），用户点播放键毫无反应、画面还是最后一帧，
        // 以为播放器卡死。这里显式回到 0 再播。
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.play()
            return
        }
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekTo(positionMs: Long) {
        exoPlayer?.seekTo(positionMs)
    }

    /**
     * 设置播放倍速。
     *
     * 讲座回放最常见的诉求是 1.25x/1.5x 快进，ExoPlayer 的 [Player.setPlaybackSpeed]
     * 不改变音调（内部走 Sonic 变速），语速加快但人声不变调。
     */
    fun setSpeed(speed: Float) {
        val player = exoPlayer ?: return
        player.setPlaybackSpeed(speed)
        _playerState.value = _playerState.value.copy(speed = speed)
        LogTrack.lectureI(currentLectureId, "VIDEO_SPEED_CHANGED", "speed=$speed")
    }

    fun releasePlayer() {
        exoPlayer?.release()
        exoPlayer = null
    }

    override fun onCleared() {
        super.onCleared()
        stopPositionTicker()
        releasePlayer()
    }

    private var positionTickerJob: Job? = null

    /**
     * 🔴 播放位置轮询。ExoPlayer 不会持续回调当前位置（只有 onPositionDiscontinuity
     * 在 seek 时回调），此前这里没有任何赋值点，导致：
     *   - 进度条 Slider 全程钉死在 0
     *   - 当前时间戳永远显示 00:00
     *   - 后退10s / 前进30s 的相对定位全部失效
     * 250ms 粒度对 UI 足够，开销可忽略。
     */
    private fun startPositionTicker() {
        positionTickerJob?.cancel()
        // 🔴 必须用 Dispatchers.Main：ExoPlayer 的所有访问（isPlaying / currentPosition /
        // playbackState）都要求在创建它的应用主线程上调用，否则抛
        // "Player is accessed on the wrong thread" IllegalStateException 直接闪退。
        // 此前用 Dispatchers.Default 是为了“不阻塞主线程”，但 ExoPlayer 的 getter
        // 本身就是非阻塞的瞬时读取，放主线程既正确也毫无开销。
        positionTickerJob = viewModelScope.launch(Dispatchers.Main) {
            while (isActive) {
                val player = exoPlayer ?: break
                if (player.isPlaying) {
                    _playerState.value = _playerState.value.copy(
                        currentPositionMs = player.currentPosition
                    )
                }
                delay(250)
            }
        }
    }

    private fun stopPositionTicker() {
        positionTickerJob?.cancel()
        positionTickerJob = null
    }

    /**
     * 读取 content:// URI 的实际字节数；打不开返回 -1（等价于「文件不存在」）。
     * 相册兜底（#52）拿到的视频没有文件路径，只能走 ContentResolver。
     */
    private fun contentUriSize(path: String): Long = try {
        context.contentResolver.openFileDescriptor(Uri.parse(path), "r")
            ?.use { it.statSize } ?: -1L
    } catch (_: Exception) {
        -1L
    }

    private suspend fun verifyMedia(
        videoPath: String, lectureId: String
    ): VideoInfo = withContext(Dispatchers.IO) {
        val isContentUri = videoPath.startsWith("content://")
        try {
            val fileSize = if (isContentUri) {
                contentUriSize(videoPath)
            } else {
                val file = File(videoPath)
                if (!file.exists()) return@withContext VideoInfo(exists = false)
                file.length()
            }
            if (fileSize < 0L) return@withContext VideoInfo(exists = false)
            if (fileSize == 0L) return@withContext VideoInfo(exists = true, size = fileSize)

            var duration = 0L
            var width = 0
            var height = 0
            var hasVideo = false
            var mime = ""
            var trackCount = 0
            var hasVideoTrack = false
            var rotationDegrees = 0

            val retriever = MediaMetadataRetriever()
            try {
                if (isContentUri) {
                    retriever.setDataSource(context, Uri.parse(videoPath))
                } else {
                    retriever.setDataSource(videoPath)
                }
                val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                duration = durStr?.toLongOrNull() ?: 0L
                hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rotationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                rotationDegrees = rotationStr?.toIntOrNull() ?: 0
            } catch (e: Exception) {
                LogTrack.lectureE(lectureId, "VIDEO_PLAYER_RETRIEVER_FAILED", e.message ?: "")
            } finally {
                try { retriever.release() } catch (_: Exception) { }
            }

            val extractor = MediaExtractor()
            try {
                if (isContentUri) {
                    extractor.setDataSource(context, Uri.parse(videoPath), null)
                } else {
                    extractor.setDataSource(videoPath)
                }
                trackCount = extractor.trackCount
                for (i in 0 until trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val trackMime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (trackMime.startsWith("video/")) {
                        hasVideoTrack = true
                        mime = trackMime
                        break
                    }
                }
            } catch (e: Exception) {
                LogTrack.lectureE(lectureId, "VIDEO_PLAYER_EXTRACTOR_FAILED", e.message ?: "")
            } finally {
                try { extractor.release() } catch (_: Exception) { }
            }

            VideoInfo(
                exists = true, size = fileSize, duration = duration,
                width = width, height = height, mime = mime,
                trackCount = trackCount, hasVideoTrack = hasVideoTrack,
                rotationDegrees = rotationDegrees
            )
        } catch (e: Exception) {
            LogTrack.lectureE(lectureId, "VIDEO_PLAYER_VERIFY_EXCEPTION", e.message ?: "")
            VideoInfo(exists = false)
        }
    }
}