package com.lecturepal.app.feature.ui.playback

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackScreen(
    lectureId: String,
    onBack: () -> Unit
) {
    val viewModel: PlaybackViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val composeProgress by viewModel.composeProgress.collectAsState()
    val subtitles by viewModel.subtitles.collectAsState()
    val audioSlices by viewModel.audioSlices.collectAsState()
    val captureImages by viewModel.captureImages.collectAsState()

    var activeTab by remember { mutableStateOf(TabType.SESSION) }

    LaunchedEffect(lectureId) {
        viewModel.loadSession(lectureId)
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("讲座详情") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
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
            when (uiState) {
                PlaybackViewModel.UiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        Text("加载中...", modifier = Modifier.align(Alignment.Center), fontSize = 18.sp)
                    }
                }
                is PlaybackViewModel.UiState.Loaded -> {
                    val session = (uiState as PlaybackViewModel.UiState.Loaded).session

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        TabButton(
                            text = "会话",
                            icon = Icons.Default.VideoLibrary,
                            isActive = activeTab == TabType.SESSION,
                            onClick = { activeTab = TabType.SESSION }
                        )
                        TabButton(
                            text = "字幕",
                            icon = Icons.Default.Subtitles,
                            isActive = activeTab == TabType.SUBTITLES,
                            onClick = { activeTab = TabType.SUBTITLES }
                        )
                        TabButton(
                            text = "切片",
                            icon = Icons.Default.AudioFile,
                            isActive = activeTab == TabType.SLICES,
                            onClick = { activeTab = TabType.SLICES }
                        )
                        TabButton(
                            text = "图片",
                            icon = Icons.Default.Image,
                            isActive = activeTab == TabType.IMAGES,
                            onClick = { activeTab = TabType.IMAGES }
                        )
                    }

                    when (activeTab) {
                        TabType.SESSION -> SessionTab(session, viewModel, lectureId)
                        TabType.SUBTITLES -> SubtitlesTab(subtitles, viewModel, lectureId)
                        TabType.SLICES -> SlicesTab(audioSlices, viewModel, lectureId, session.durationMs)
                        TabType.IMAGES -> ImagesTab(captureImages, viewModel, lectureId)
                    }
                }
                PlaybackViewModel.UiState.Composing -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text("视频合成中...", fontSize = 18.sp)
                            Text("进度: ${composeProgress}%", fontSize = 16.sp)
                        }
                    }
                }
                PlaybackViewModel.UiState.SliceAudio,
                PlaybackViewModel.UiState.GenerateSubtitles,
                PlaybackViewModel.UiState.CorrectImages -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                when (uiState) {
                                    PlaybackViewModel.UiState.SliceAudio -> "音频切片中..."
                                    PlaybackViewModel.UiState.GenerateSubtitles -> "字幕生成中..."
                                    PlaybackViewModel.UiState.CorrectImages -> "图片矫正中..."
                                    else -> "处理中..."
                                },
                                fontSize = 18.sp
                            )
                        }
                    }
                }
                is PlaybackViewModel.UiState.Failed -> {
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Text(
                                (uiState as PlaybackViewModel.UiState.Failed).message,
                                fontSize = 18.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                            Button(onClick = { viewModel.loadSession(lectureId) }) {
                                Text("重试")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TabButton(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isActive: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .padding(8.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        color = if (isActive) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = text, tint = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, fontSize = 12.sp, color = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SessionTab(session: com.lecturepal.app.domain.model.LectureSession, viewModel: PlaybackViewModel, lectureId: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(session.title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("时长: ${formatDuration(session.durationMs)}", fontSize = 18.sp)
        Text("图片: ${session.imageCount}张", fontSize = 18.sp)
        Text("字幕: ${viewModel.subtitles.value.size}条", fontSize = 18.sp)
        session.summaryText?.let {
            Text("摘要: $it", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (session.isVideoGenerated && !session.videoPath.isNullOrEmpty()) {
                Button(
                    onClick = {},
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "播放视频")
                    Text("播放视频", modifier = Modifier.padding(start = 8.dp))
                }
            } else {
                Button(
                    onClick = { viewModel.composeVideo(lectureId) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.VideoLibrary, contentDescription = "合成视频")
                    Text("合成视频", modifier = Modifier.padding(start = 8.dp))
                }
            }

            Button(
                onClick = { viewModel.generateSubtitles(lectureId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Subtitles, contentDescription = "生成字幕")
                Text("生成字幕", modifier = Modifier.padding(start = 8.dp))
            }

            Button(
                onClick = { viewModel.correctImages(lectureId) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Image, contentDescription = "矫正图片")
                Text("矫正图片", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@Composable
fun SubtitlesTab(subtitles: List<com.lecturepal.app.domain.model.Subtitle>, viewModel: PlaybackViewModel, lectureId: String) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (subtitles.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize()) {
                Text("暂无字幕", modifier = Modifier.align(Alignment.Center), fontSize = 18.sp)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(subtitles) { subtitle ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "${formatTime(subtitle.startTimeMs)} - ${formatTime(subtitle.endTimeMs)}",
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text("置信度: ${subtitle.confidence}", fontSize = 14.sp)
                            }
                            Text(subtitle.text, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SlicesTab(slices: List<com.lecturepal.app.domain.model.AudioSlice>, viewModel: PlaybackViewModel, lectureId: String, durationMs: Long) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (slices.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize()) {
                Text("暂无音频切片", modifier = Modifier.align(Alignment.Center), fontSize = 18.sp)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(slices) { slice ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    "${formatTime(slice.startTimeUs / 1000)} - ${formatTime(slice.endTimeUs / 1000)}",
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                                Text("时长: ${formatDuration(slice.durationUs / 1000)}", fontSize = 16.sp)
                            }
                            IconButton(onClick = { viewModel.deleteAudioSlice(slice.sliceId) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImagesTab(images: List<com.lecturepal.app.domain.model.CaptureImage>, viewModel: PlaybackViewModel, lectureId: String) {
    Column(modifier = Modifier.fillMaxSize()) {
        if (images.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize()) {
                Text("暂无抓拍图片", modifier = Modifier.align(Alignment.Center), fontSize = 18.sp)
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(images) { image ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            val imagePath = image.correctedImagePath ?: image.imagePath
                            AsyncImage(
                                model = imagePath,
                                contentDescription = "抓拍图片",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Text(
                                "时间: ${formatTime(image.audioTimestampUs / 1000)}",
                                fontSize = 14.sp,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            if (image.correctedImagePath != null) {
                                Text("已矫正", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000).toInt()
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60

    return if (hours > 0) {
        String.format("%02d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format("%02d:%02d", minutes, secs)
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = (milliseconds / 1000).toInt()
    val minutes = seconds / 60
    val secs = seconds % 60
    val ms = (milliseconds % 1000).toInt()

    return String.format("%02d:%02d.%03d", minutes, secs, ms)
}

enum class TabType {
    SESSION, SUBTITLES, SLICES, IMAGES
}