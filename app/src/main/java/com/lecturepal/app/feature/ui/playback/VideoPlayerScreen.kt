package com.lecturepal.app.feature.ui.playback

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/**
 * 视频播放页。
 *
 * 视觉取向：**沉浸式播放器**，不是「上半屏画面 + 下半屏控制面板」的调试工具。
 * 画面铺满全屏，控制层浮在画面上（上下渐变蒙层 + 白色图标），播放中 3 秒无操作
 * 自动淡出，点击画面唤回。倍速 / 字幕 / 全屏收敛到同一行，右侧是常用项。
 *
 * 控制层完全由 Compose 绘制，`PlayerView` 只当作「一块能显示视频的画布」用
 * （`useController = false`），因此按钮样式、动画、触控都能沿用应用主题，
 * 不会出现 Media3 自带控制条的灰底 + 蓝色进度条。
 */
@Composable
fun VideoPlayerScreen(
    lectureId: String,
    videoPath: String,
    subtitlePath: String? = null,
    /** 起始播放时刻（点字幕行跳转），0 = 从头播放。 */
    startTimeMs: Long = 0L,
    onBack: () -> Unit,
    viewModel: VideoPlayerViewModel = hiltViewModel()
) {
    val playerState by viewModel.playerState.collectAsState()

    LaunchedEffect(lectureId, videoPath, subtitlePath, startTimeMs) {
        viewModel.preparePlayer(lectureId, videoPath, subtitlePath, startTimeMs)
    }

    val activity = LocalContext.current as? Activity
    var isFullscreen by remember { mutableStateOf(false) }

    // 🔴 必须有两处恢复：一是切换全屏时（DisposableEffect 的 else 分支），
    // 二是**离开页面时**。只写前者的话，用户在全屏状态按返回键离开，
    // 系统栏会一直隐藏，回到首页连状态栏都没有——真机上是明显的“页面坏了”。
    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            setSystemBarsHidden(activity, false)
        }
    }

    // 播放/暂停状态变化或用户点画面时重新计时隐藏
    var controlsVisible by remember { mutableStateOf(true) }
    var seekHint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(controlsVisible, playerState.isPlaying) {
        if (controlsVisible && playerState.isPlaying) {
            delay(3_000)
            controlsVisible = false
        }
    }
    LaunchedEffect(seekHint) {
        if (seekHint != null) {
            delay(700)
            seekHint = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) {
        when {
            playerState.error != null -> PlayerErrorState(
                message = playerState.error.orEmpty(),
                detail = playerState.videoPath,
                onRetry = { viewModel.preparePlayer(lectureId, videoPath, subtitlePath, startTimeMs) },
                onBack = {
                    viewModel.releasePlayer()
                    onBack()
                }
            )

            !playerState.isReady -> PlayerLoadingState()

            else -> {
                val player = viewModel.exoPlayer
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { controlsVisible = !controlsVisible },
                                onDoubleTap = { offset ->
                                    // 左三分之一后退 10 秒，右三分之一前进 30 秒。
                                    // 这是播放器里最常用的两个相对定位手势，
                                    // 比每次都去够底部按钮快得多。
                                    val third = size.width / 3f
                                    if (offset.x < third) {
                                        val target = (playerState.currentPositionMs - 10_000).coerceAtLeast(0)
                                        viewModel.seekTo(target)
                                        seekHint = "−10 秒"
                                    } else if (offset.x > third * 2) {
                                        val target = (playerState.currentPositionMs + 30_000)
                                            .coerceAtMost(playerState.durationMs)
                                        viewModel.seekTo(target)
                                        seekHint = "+30 秒"
                                    } else {
                                        viewModel.togglePlayPause()
                                    }
                                    controlsVisible = true
                                }
                            )
                        }
                ) {
                    if (player != null) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { context ->
                                PlayerView(context).apply {
                                    this.player = player
                                    useController = false
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            }
                        )
                    }

                    // 双击快进/快退的瞬时提示
                    seekHint?.let { hint ->
                        Surface(
                            modifier = Modifier.align(Alignment.Center),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.Black.copy(alpha = 0.66f),
                            contentColor = Color.White
                        ) {
                            Text(
                                hint,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = controlsVisible,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        PlayerControls(
                            state = playerState,
                            isFullscreen = isFullscreen,
                            onBack = {
                                viewModel.releasePlayer()
                                onBack()
                            },
                            onTogglePlay = { viewModel.togglePlayPause() },
                            onSeek = viewModel::seekTo,
                            onToggleSubtitle = viewModel::toggleSubtitle,
                            onSpeed = viewModel::setSpeed,
                            onToggleFullscreen = {
                                val next = !isFullscreen
                                isFullscreen = next
                                setSystemBarsHidden(activity, next)
                            }
                        )
                    }
                }
            }
        }
    }
}

/** 顶部标题栏 + 居中播放键 + 底部进度/工具条，全部浮在画面上。 */
@Composable
private fun PlayerControls(
    state: VideoPlayerState,
    isFullscreen: Boolean,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleSubtitle: () -> Unit,
    onSpeed: (Float) -> Unit,
    onToggleFullscreen: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // 上下渐变蒙层：让白色图标在亮 PPT 画面上也清晰，同时不遮挡中间内容
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                        )
                    )
            )
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                        )
                    )
            )
        }

        // ---- 顶部：返回 + 标题 + 字幕 ----
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = Color.White
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "视频回放",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    formatTime(state.currentPositionMs) + " / " + formatTime(state.durationMs),
                    color = Color.White.copy(alpha = 0.66f),
                    style = MaterialTheme.typography.labelSmall
                )
            }
            // 只有真的挂了 VTT 字幕轨才给按钮：合成产物字幕已烧进画面，
            // 此时给按钮等于给一个点了没反应的开关。
            if (state.hasSubtitleTrack) {
                IconButton(onClick = onToggleSubtitle) {
                    Icon(
                        if (state.subtitleEnabled) Icons.Default.ClosedCaption
                        else Icons.Default.ClosedCaptionOff,
                        contentDescription = if (state.subtitleEnabled) "关闭字幕" else "开启字幕",
                        tint = if (state.subtitleEnabled) MaterialTheme.colorScheme.secondary
                        else Color.White.copy(alpha = 0.55f)
                    )
                }
            }
            IconButton(onClick = onToggleFullscreen) {
                Icon(
                    if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = if (isFullscreen) "退出全屏" else "全屏",
                    tint = Color.White
                )
            }
        }

        // ---- 居中：播放 / 暂停 ----
        IconButton(
            onClick = onTogglePlay,
            modifier = Modifier
                .align(Alignment.Center)
                .size(72.dp)
                .background(Color.Black.copy(alpha = 0.45f), CircleShape)
        ) {
            Icon(
                if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription = if (state.isPlaying) "暂停" else "播放",
                tint = Color.White,
                modifier = Modifier.size(40.dp)
            )
        }

        // ---- 底部：进度条 + 工具条 ----
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            // 拖动期间只更新本地预览，松手才 seek。
            // 🔴 原来 onValueChange 里直接 seekTo，拖动时每移动一个像素
            // 就触发一次 ExoPlayer.seekTo，非常卡顿。
            var isScrubbing by remember { mutableStateOf(false) }
            var scrubPosition by remember { mutableStateOf(0f) }
            val displayPosition = if (isScrubbing) scrubPosition
            else state.currentPositionMs.toFloat()

            Slider(
                value = displayPosition,
                onValueChange = {
                    isScrubbing = true
                    scrubPosition = it
                },
                onValueChangeFinished = {
                    onSeek(scrubPosition.toLong())
                    isScrubbing = false
                },
                valueRange = 0f..state.durationMs.toFloat().coerceAtLeast(1f),
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = MaterialTheme.colorScheme.secondary,
                    inactiveTrackColor = Color.White.copy(alpha = 0.28f)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    formatTime(if (isScrubbing) scrubPosition.toLong() else state.currentPositionMs),
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelMedium
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        onSeek((state.currentPositionMs - 10_000).coerceAtLeast(0))
                    }) {
                        Icon(
                            Icons.Default.Replay10,
                            contentDescription = "后退10秒",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = {
                        onSeek((state.currentPositionMs + 30_000).coerceAtMost(state.durationMs))
                    }) {
                        Icon(
                            Icons.Default.Forward30,
                            contentDescription = "前进30秒",
                            tint = Color.White
                        )
                    }
                    // 倍速循环切换：讲座回放里 1.25x/1.5x 是最常用的两档
                    TextButton(
                        onClick = { onSpeed(nextSpeed(state.speed)) },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            Icons.Default.Speed,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            formatSpeed(state.speed),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Text(
                    formatTime(state.durationMs),
                    color = Color.White.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun PlayerLoadingState() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.secondary)
            Spacer(Modifier.height(16.dp))
            Text(
                "正在准备视频…",
                color = Color.White.copy(alpha = 0.8f),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

@Composable
private fun PlayerErrorState(
    message: String,
    detail: String,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "无法播放这段视频",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            Text(
                message,
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall
            )
            Spacer(Modifier.height(6.dp))
            Text(
                detail,
                color = Color.White.copy(alpha = 0.4f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(20.dp))
            Row {
                Button(onClick = onRetry) { Text("重试") }
                Spacer(Modifier.width(12.dp))
                Button(onClick = onBack) { Text("返回") }
            }
        }
    }
}

/** 倍速档位循环：0.75 → 1.0 → 1.25 → 1.5 → 2.0 → 0.75 */
private val SPEED_STEPS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

private fun nextSpeed(current: Float): Float {
    val idx = SPEED_STEPS.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
    return SPEED_STEPS[(idx + 1).mod(SPEED_STEPS.size)]
}

private fun formatSpeed(speed: Float): String =
    if (kotlin.math.abs(speed - speed.toInt()) < 0.01f) "${speed.toInt()}x" else "${speed}x"

/** 隐藏/恢复状态栏与导航栏。传 null 的 activity 直接跳过（预览/测试环境）。 */
private fun setSystemBarsHidden(activity: Activity?, hidden: Boolean) {
    val window = activity?.window ?: return
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    if (hidden) {
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        controller.show(WindowInsetsCompat.Type.systemBars())
    }
}

private fun formatTime(ms: Long): String {
    val totalSeconds = (ms / 1000).toInt()
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format("%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%02d:%02d", minutes, seconds)
    }
}
