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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lecturepal.app.data.local.PerspectiveCorrector
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaybackScreen(
    lectureId: String,
    onBack: () -> Unit,
    onPlayVideo: (String, String, String?) -> Unit = { _, _, _ -> }
) {
    val viewModel: PlaybackViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val rebuildProgress by viewModel.rebuildProgress.collectAsState()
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
                    // 原来两个元素都 align(Center)，文字直接压在转圈图标上
                    Box(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text("加载中...", fontSize = 18.sp)
                        }
                    }
                }
                is PlaybackViewModel.UiState.Loaded -> {
                    val loaded = uiState as PlaybackViewModel.UiState.Loaded
                    val session = loaded.session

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

                    // 用 weight(1f) 吃掉 TabBar 之外的剩余高度。
                    // 🔴 原来直接放 fillMaxSize() 的子组件：Column 给子项的是完整高度
                    // 而非剩余高度，总高会超出一个 TabBar（~56dp），外层又没有
                    // verticalScroll，导致 SessionTab 底部的操作按钮被推出屏幕。
                    Box(modifier = Modifier.weight(1f)) {
                        when (activeTab) {
                            TabType.SESSION -> SessionTab(
                                session, viewModel, lectureId, onPlayVideo, loaded.rawVideoPath
                            )
                            TabType.SUBTITLES -> SubtitlesTab(subtitles, viewModel, lectureId)
                            TabType.SLICES -> SlicesTab(audioSlices, viewModel, lectureId, session.durationMs)
                            TabType.IMAGES -> ImagesTab(captureImages, viewModel, lectureId)
                        }
                    }
                }
                PlaybackViewModel.UiState.Rebuilding -> {
                    // 已知百分比 → determinate 线性进度，比"转圈 + 文字%"更直观
                    ProcessingState("重新生成字幕与摘要中...", rebuildProgress)
                }
                PlaybackViewModel.UiState.SliceAudio,
                PlaybackViewModel.UiState.GenerateSubtitles,
                PlaybackViewModel.UiState.CorrectImages,
                PlaybackViewModel.UiState.Composing -> {
                    // 阶段进度未知 → indeterminate 线性进度。这些是长耗时操作，
                    // 线性条比转圈更能传达"在推进"，减少"卡住了"的错觉。
                    ProcessingState(
                        when (uiState) {
                            PlaybackViewModel.UiState.SliceAudio -> "音频切片中..."
                            PlaybackViewModel.UiState.GenerateSubtitles -> "字幕生成中..."
                            PlaybackViewModel.UiState.CorrectImages -> "图片矫正中..."
                            PlaybackViewModel.UiState.Composing -> "视频合成中，进度见通知栏..."
                            else -> "处理中..."
                        }
                    )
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
fun SessionTab(
    session: com.lecturepal.app.domain.model.LectureSession,
    viewModel: PlaybackViewModel,
    lectureId: String,
    onPlayVideo: (String, String, String?) -> Unit = { _, _, _ -> },
    /** 原始摄像头录像路径；合成后用于「改看原始录像」入口。 */
    rawVideoPath: String? = null
) {
    val uiState by viewModel.uiState.collectAsState()
    var showRenameDialog by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名讲座") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text("讲座名称") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newTitle.isNotBlank()) {
                            viewModel.updateTitle(lectureId, newTitle.trim())
                        }
                        showRenameDialog = false
                    }
                ) {
                    Text("确认")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // 摘要可达上千字，没滚动会把下方操作按钮推出屏幕
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(session.title, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            IconButton(onClick = {
                newTitle = session.title
                showRenameDialog = true
            }) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "重命名",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(0.5f)
                )
            }
        }
        Text("时长: ${formatDuration(session.durationMs)}", fontSize = 18.sp)

        // 各组件独立状态
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ComponentStatusRow(
                    label = "视频",
                    success = session.isVideoGenerated && !session.videoPath.isNullOrEmpty(),
                    detail = when {
                        session.isComposedVideo -> "已合成"
                        session.isVideoGenerated -> "已录制 · 待合成"
                        else -> "待合成"
                    }
                )
                ComponentStatusRow(
                    label = "音频",
                    success = session.audioPath.isNotEmpty(),
                    detail = if (session.audioPath.isNotEmpty()) "已生成" else "缺失"
                )
                ComponentStatusRow(
                    label = "字幕",
                    success = session.subtitleCueCount > 0,
                    detail = when {
                        session.subtitleCueCount > 0 -> "已生成 ${session.subtitleCueCount} 条"
                        session.transcriptionState == com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.FAILED -> "生成失败"
                        session.transcriptionState == com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.PENDING -> "处理中"
                        else -> "暂无"
                    }
                )
                ComponentStatusRow(
                    label = "PPT",
                    success = session.imageCount > 0,
                    detail = "${session.imageCount} 张"
                )
                ComponentStatusRow(
                    label = "AI 分析",
                    success = session.aiState == com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.SUCCESS,
                    detail = when (session.aiState) {
                        com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.SUCCESS -> "已完成"
                        com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.PENDING,
                        com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.IN_PROGRESS -> "处理中"
                        com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.FAILED -> "失败"
                        com.lecturepal.app.domain.model.LectureSession.ProcessingSubState.SKIPPED_NOT_CONFIGURED -> "未配置"
                        else -> "待处理"
                    }
                )
            }
        }

        session.summaryText?.let {
            Text("摘要: $it", fontSize = 16.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 🔴 这里原来是 5 个 fillMaxWidth 的实心 Button 竖排——全是最高权重，
            // 没有主次，也看不出哪项做过没有，整屏像个 demo。按 Material 3 的
            // 权重分级重做（一个界面只允许一个 filled）：
            //   filled   → 播放（唯一主操作）
            //   text     → 「改看原始录像」这类备选入口
            //   tonal    → 合成（强次级，且要显示进度）
            //   outlined → 生成字幕 / 矫正图片 / 重跑（工具类，带状态副标题）
            val isComposing = uiState is PlaybackViewModel.UiState.Composing
            val canPlay = session.isVideoGenerated && !session.videoPath.isNullOrEmpty()

            // ---- 主操作：播放 ----
            if (canPlay) {
                Button(
                    onClick = { onPlayVideo(lectureId, session.videoPath!!, session.subtitleVttPath) },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    enabled = !isComposing,
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text(
                        if (session.isComposedVideo) "播放合成视频" else "播放原始录像",
                        modifier = Modifier.padding(start = 8.dp),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
                // 合成后原片仍在（video_*.mp4 从不删），给一个最低权重的备选入口
                if (session.isComposedVideo && !rawVideoPath.isNullOrEmpty()) {
                    TextButton(
                        // 原片本身没有烧录字幕，这里挂软字幕轨正好（播放页会显示 CC 开关）
                        onClick = { onPlayVideo(lectureId, rawVideoPath, session.subtitleVttPath) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isComposing
                    ) {
                        Text("改看原始录像（摄像头画面）", fontSize = 14.sp)
                    }
                }
            }

            // ---- 次级：合成 ----
            FilledTonalButton(
                onClick = { viewModel.composeVideo(lectureId) },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                enabled = !isComposing,
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    when {
                        isComposing -> "合成中…"
                        session.isComposedVideo -> "重新合成视频"
                        else -> "合成视频"
                    },
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            if (isComposing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // ---- 工具类：两列网格 + 状态副标题 ----
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionTile(
                    icon = Icons.Default.Subtitles,
                    title = "生成字幕",
                    subtitle = if (session.subtitleCueCount > 0) "${session.subtitleCueCount} 条" else "未生成",
                    modifier = Modifier.weight(1f),
                    enabled = !isComposing,
                    onClick = { viewModel.generateSubtitles(lectureId) }
                )
                ActionTile(
                    icon = Icons.Default.Image,
                    title = "矫正图片",
                    subtitle = "${session.imageCount} 张",
                    modifier = Modifier.weight(1f),
                    enabled = !isComposing,
                    onClick = { viewModel.correctImages(lectureId) }
                )
            }
            ActionTile(
                icon = Icons.Default.Subtitles,
                title = "重新生成字幕与摘要",
                subtitle = "重跑语音识别与 AI 分析",
                modifier = Modifier.fillMaxWidth(),
                enabled = !isComposing,
                onClick = { viewModel.rebuildSubtitlesAndSummary(lectureId) }
            )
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
                            // 只有成功矫正（MODE_CORRECTED）才展示矫正图；低分回退产物是
                            // 扭曲废片/原图副本，展示原图更诚实（下方仍会标注回退原因）。
                            val imagePath = if (image.correctionMode == PerspectiveCorrector.MODE_CORRECTED &&
                                !image.correctedImagePath.isNullOrEmpty()
                            ) image.correctedImagePath!! else image.imagePath
                            // 🔴 必须传 File 而非裸路径字符串：imagePath 是 /data/.../foo.jpg
                            // 这种无 scheme 的绝对路径，Coil 2.x 的 String→Uri 映射对无 scheme
                            // 的 Uri 不匹配任何 fetcher（FileUriFetcher 只认 file://），会静默
                            // 加载失败、图片空白——表现为“图片看不了”。传 File 则走 FileUriMapper
                            // 映射成 file:// Uri，正常加载。
                            // crossfade + 底色占位：弱网/大图加载时不再白块一闪。
                            // crossfade 需用 ImageRequest.Builder（model 直接传 File 不带过渡）。
                            // 底色 background 让加载区显示中性灰而非透明，视觉上更稳。
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(File(imagePath))
                                    .crossfade(220)
                                    .build(),
                                contentDescription = "抓拍图片",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Text(
                                "时间: ${formatTime(image.audioTimestampUs / 1000)}",
                                fontSize = 14.sp,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            if (image.correctedImagePath != null) {
                                val modeText = when (image.correctionMode) {
                                    PerspectiveCorrector.MODE_CORRECTED -> "已矫正"
                                    PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED -> "未检测到屏幕"
                                    PerspectiveCorrector.MODE_FALLBACK_LOW_CONFIDENCE -> "置信度不足"
                                    else -> "保留原图"
                                }
                                Text(modeText, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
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

/** 长耗时处理态：线性进度（已知进度用 determinate，未知用 indeterminate）+ 阶段文案。
 *  [progress] 传 0~100；为 null 表示进度未知，走 indeterminate。 */
@Composable
private fun ProcessingState(title: String, progress: Int? = null) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 48.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { (progress.coerceIn(0, 100)) / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Text(title, fontSize = 16.sp)
        }
    }
}

/**
 * 工具类操作按钮（outlined 权重）。
 *
 * 用「图标 + 标题 + 状态副标题」两行替代原来的单行实心药丸：一眼能看出
 * 这项做过没有、有多少，不必再回头去状态卡片里找。放在两列网格里还能
 * 把 5 个同权重按钮压成 1 主 + 1 次级 + 3 工具，整屏不再全是蓝色实心块。
 */
@Composable
private fun ActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp),
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                subtitle,
                fontSize = 12.sp,
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ComponentStatusRow(
    label: String,
    success: Boolean,
    detail: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "$label：",
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            // \ud83d\udd34 \u6b64\u524d\u786c\u7f16\u7801 Material \u9ed8\u8ba4\u7eff/\u7ea2(0xFF4CAF50 / 0xFFF44336)\uff0c\u6df1\u8272\u6a21\u5f0f\u4e0b\u4e0e
            // \u300c\u5b66\u9662\u7b14\u8bb0\u672c\u300d\u6696\u8c03\u8272\u677f\u6253\u67b6\uff0c\u4e5f\u8fdd\u53cd CLAUDE.md\u300c\u4e0d\u8981\u786c\u7f16\u7801 hex\u300d\u3002
            // \u6210\u529f\u7528 tertiary(Sage \u7eff\uff0c\u8bed\u4e49\u5373"\u901a\u8fc7")\u3001\u5931\u8d25\u7528 error\uff0c\u5168\u90e8\u8d70\u8bed\u4e49\u8272\u3002
            Text(
                if (success) "\u2713" else "\u2715",
                color = if (success) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.width(4.dp))
            Text(
                detail,
                fontSize = 13.sp,
                color = if (success) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}