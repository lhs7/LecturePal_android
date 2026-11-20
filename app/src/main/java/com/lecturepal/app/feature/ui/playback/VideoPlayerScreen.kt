package com.lecturepal.app.feature.ui.playback

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoPlayerScreen(
    lectureId: String,
    videoPath: String,
    subtitlePath: String? = null,
    onBack: () -> Unit,
    viewModel: VideoPlayerViewModel = hiltViewModel()
) {
    val playerState by viewModel.playerState.collectAsState()

    LaunchedEffect(lectureId, videoPath, subtitlePath) {
        viewModel.preparePlayer(lectureId, videoPath, subtitlePath)
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.releasePlayer() }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("视频播放") },
                navigationIcon = {
                    IconButton(onClick = {
                        viewModel.releasePlayer()
                        onBack()
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (playerState.error != null) {
                // 错误状态
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "播放失败",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            playerState.error ?: "",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 32.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "路径: ${playerState.videoPath}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier.padding(horizontal = 32.dp)
                        )
                        Spacer(Modifier.height(16.dp))
                        Row {
                            Button(onClick = { viewModel.preparePlayer(lectureId, videoPath, subtitlePath) }) {
                                Text("重试")
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(onClick = {
                                viewModel.releasePlayer()
                                onBack()
                            }) {
                                Text("返回")
                            }
                        }
                    }
                }
            } else if (!playerState.isReady) {
                // 加载中
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(16.dp))
                        Text("加载视频中...", fontSize = 16.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            playerState.videoPath,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                // 播放器
                val player = viewModel.exoPlayer
                if (player != null) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        factory = { context ->
                            PlayerView(context).apply {
                                this.player = player
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        }
                    )

                    // 自定义控制栏
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = Color(0xFF1A1A1A),
                        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            // 进度条：拖动期间只更新本地预览，松手才 seek。
                            // 🔴 原来 onValueChange 里直接 seekTo，拖动时每移动一个像素
                            // 就触发一次 ExoPlayer.seekTo，非常卡顿。
                            var isScrubbing by remember { mutableStateOf(false) }
                            var scrubPosition by remember { mutableStateOf(0f) }
                            Slider(
                                value = if (isScrubbing) scrubPosition
                                        else playerState.currentPositionMs.toFloat(),
                                onValueChange = {
                                    isScrubbing = true
                                    scrubPosition = it
                                },
                                onValueChangeFinished = {
                                    viewModel.seekTo(scrubPosition.toLong())
                                    isScrubbing = false
                                },
                                valueRange = 0f..playerState.durationMs.toFloat().coerceAtLeast(1f),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    formatTime(playerState.currentPositionMs),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                                Text(
                                    formatTime(playerState.durationMs),
                                    color = Color.White,
                                    fontSize = 12.sp
                                )
                            }

                            Spacer(Modifier.height(8.dp))

                            // 控制按钮
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 后退10秒
                                IconButton(
                                    onClick = {
                                        viewModel.seekTo((playerState.currentPositionMs - 10_000).coerceAtLeast(0))
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Replay10,
                                        contentDescription = "后退10秒",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }

                                Spacer(Modifier.width(16.dp))

                                // 播放/暂停
                                IconButton(
                                    onClick = { viewModel.togglePlayPause() },
                                    modifier = Modifier
                                        .size(64.dp)
                                        .background(Color.White, CircleShape)
                                ) {
                                    Icon(
                                        if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (playerState.isPlaying) "暂停" else "播放",
                                        tint = Color.Black,
                                        modifier = Modifier.size(36.dp)
                                    )
                                }

                                Spacer(Modifier.width(16.dp))

                                // 前进30秒
                                IconButton(
                                    onClick = {
                                        viewModel.seekTo((playerState.currentPositionMs + 30_000).coerceAtMost(playerState.durationMs))
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Forward30,
                                        contentDescription = "前进30秒",
                                        tint = Color.White,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }

                            // 视频信息 + 字幕切换
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${playerState.videoInfo.width}x${playerState.videoInfo.height} | ${playerState.videoInfo.mime} | rotation=${playerState.videoInfo.rotationDegrees}°",
                                    color = Color.White.copy(alpha = 0.5f),
                                    fontSize = 10.sp
                                )
                                if (playerState.subtitlePath != null) {
                                    IconButton(
                                        onClick = { viewModel.toggleSubtitle() },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            if (playerState.subtitleEnabled)
                                                Icons.Default.ClosedCaption
                                            else
                                                Icons.Default.ClosedCaptionOff,
                                            contentDescription = if (playerState.subtitleEnabled) "关闭字幕" else "开启字幕",
                                            tint = if (playerState.subtitleEnabled) Color(0xFF4CAF50) else Color.White.copy(alpha = 0.4f),
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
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