package com.lecturepal.app.feature.ui.playback

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.feature.ui.components.ChipTone
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.HairlineDivider
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.MarkdownText
import com.lecturepal.app.feature.ui.components.PillTabRow
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.SessionStatus
import com.lecturepal.app.feature.ui.components.StatusChip
import com.lecturepal.app.feature.ui.components.SurfaceCard
import com.lecturepal.app.feature.ui.components.sessionStatus
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * 讲座详情页。
 *
 * 2026-12-17 视觉精修（软著说明书截图用）：
 * - 顶部大标题 + 日期/时长/张数/状态一行元信息，重命名收进铅笔图标。
 * - 四个 Tab 从「四个 56dp 大色块按钮」改为一条分段胶囊轨道。
 * - 会话 Tab：处理状态改成 2×2 + 1 的瓦片网格（图标 + 标签 + 状态色），
 *   摘要单独成卡；操作按权重分级（播放 = 唯一实心主按钮）。
 * - 字幕改成「时间轴 + 正文」双栏；切片带序号徽标；图片改两列瀑布网格。
 * 所有业务逻辑（加载 / 重命名 / 合成 / 字幕 / 矫正 / 删除切片）保持原样。
 */

@Composable
fun PlaybackScreen(
    lectureId: String,
    initialSubtitleId: String? = null,
    onBack: () -> Unit,
    /** lectureId, videoPath, subtitlePath, startTimeMs（0 = 从头播） */
    onPlayVideo: (String, String, String?, Long) -> Unit = { _, _, _, _ -> },
    /** 点开第 index 张抓拍图（进入全屏查看器） */
    onOpenImage: (Int) -> Unit = {}
) {
    val viewModel: PlaybackViewModel = hiltViewModel()
    val uiState by viewModel.uiState.collectAsState()
    val rebuildProgress by viewModel.rebuildProgress.collectAsState()
    val subtitles by viewModel.subtitles.collectAsState()
    val audioSlices by viewModel.audioSlices.collectAsState()
    val captureImages by viewModel.captureImages.collectAsState()
    val message by viewModel.message.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val subtitleListState = rememberLazyListState()

    var activeTab by rememberSaveable { mutableIntStateOf(0) }
    var showRenameDialog by remember { mutableStateOf(false) }

    LaunchedEffect(lectureId) {
        viewModel.loadSession(lectureId)
    }

    // 从搜索结果点进来：字幕加载完后切到「字幕」Tab 并滚到命中的那条。
    // +1 是列表顶部的「点按任意一行可修正识别文本」提示项。
    //
    // 🔴 只做一次。此前每次 `subtitles` 变化（编辑后重载、处理完成后重拉）都会重跑：
    // 用户切到「会话」Tab 再改一条字幕，就被硬拉回「字幕」Tab 并滚到搜索命中项。
    var didScrollToHit by rememberSaveable(lectureId) { mutableStateOf(false) }
    LaunchedEffect(initialSubtitleId, subtitles) {
        if (didScrollToHit || initialSubtitleId.isNullOrEmpty() || subtitles.isEmpty()) return@LaunchedEffect
        val index = subtitles.indexOfFirst { it.subtitleId == initialSubtitleId }
        if (index >= 0) {
            activeTab = 1
            subtitleListState.scrollToItem(index + 1)
            didScrollToHit = true
        }
    }

    // 一次性提示（导出路径 / 保存失败），显示完立即消费，避免旋转后重复弹出
    LaunchedEffect(message) {
        message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { LectureTopBar(title = "讲座详情", onBack = onBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (val state = uiState) {
                PlaybackViewModel.UiState.Loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                    }
                }

                is PlaybackViewModel.UiState.Loaded -> {
                    val session = state.session

                    SessionHeader(
                        session = session,
                        onRename = { showRenameDialog = true },
                        videoFileMissing = state.videoFileMissing,
                        videoFromAlbum = state.videoFromAlbum
                    )

                    Spacer(Modifier.height(4.dp))
                    PillTabRow(
                        labels = listOf("会话", "字幕", "切片", "图片"),
                        selectedIndex = activeTab,
                        onSelect = { activeTab = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                    )
                    Spacer(Modifier.height(12.dp))

                    // 用 weight(1f) 吃掉 Tab 栏之外的剩余高度。
                    // 🔴 原来直接放 fillMaxSize() 的子组件：Column 给子项的是完整高度
                    // 而非剩余高度，总高会超出一个 TabBar（~56dp），外层又没有
                    // verticalScroll，导致 SessionTab 底部的操作按钮被推出屏幕。
                    Box(modifier = Modifier.weight(1f)) {
                        // 可跳转的视频地址：由 ViewModel 解析好（内部文件在就用它，
                        // 不在就退到相册副本，#52）。null = 既没录像也没相册副本，
                        // 字幕行退回「点按编辑」。
                        val jumpVideoPath = state.videoSource
                        when (activeTab) {
                            0 -> SessionTab(
                                session = session,
                                viewModel = viewModel,
                                lectureId = lectureId,
                                onPlayVideo = onPlayVideo,
                                rawVideoPath = state.rawVideoPath,
                                videoSource = state.videoSource,
                                videoFromAlbum = state.videoFromAlbum,
                                videoFileMissing = state.videoFileMissing,
                                audioFileMissing = state.audioFileMissing
                            )
                            1 -> SubtitlesTab(
                                subtitles = subtitles,
                                viewModel = viewModel,
                                lectureId = lectureId,
                                listState = subtitleListState,
                                highlightSubtitleId = initialSubtitleId,
                                onJumpTo = jumpVideoPath?.let { path ->
                                    { ms -> onPlayVideo(lectureId, path, session.subtitleVttPath, ms) }
                                }
                            )
                            2 -> SlicesTab(audioSlices, viewModel)
                            else -> ImagesTab(captureImages, onOpenImage)
                        }
                    }
                }

                PlaybackViewModel.UiState.Rebuilding -> {
                    // 已知百分比 → determinate 线性进度，比"转圈 + 文字%"更直观
                    ProcessingState("重新生成字幕与摘要中…", rebuildProgress)
                }

                PlaybackViewModel.UiState.SliceAudio,
                PlaybackViewModel.UiState.GenerateSubtitles,
                PlaybackViewModel.UiState.CorrectImages,
                PlaybackViewModel.UiState.Composing -> {
                    // 阶段进度未知 → indeterminate 线性进度。这些是长耗时操作，
                    // 线性条比转圈更能传达"在推进"，减少"卡住了"的错觉。
                    ProcessingState(
                        when (uiState) {
                            PlaybackViewModel.UiState.SliceAudio -> "音频切片中…"
                            PlaybackViewModel.UiState.GenerateSubtitles -> "字幕生成中…"
                            PlaybackViewModel.UiState.CorrectImages -> "图片矫正中…"
                            PlaybackViewModel.UiState.Composing -> "视频合成中，进度见通知栏…"
                            else -> "处理中…"
                        }
                    )
                }

                is PlaybackViewModel.UiState.Failed -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.Close,
                            title = "加载失败",
                            description = state.message,
                            tint = MaterialTheme.colorScheme.error,
                            container = MaterialTheme.colorScheme.errorContainer,
                            action = {
                                Button(
                                    onClick = { viewModel.loadSession(lectureId) },
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Text("重试")
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showRenameDialog && uiState is PlaybackViewModel.UiState.Loaded) {
        val current = (uiState as PlaybackViewModel.UiState.Loaded).session
        RenameDialog(
            initialTitle = current.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { title ->
                viewModel.updateTitle(lectureId, title)
                showRenameDialog = false
            }
        )
    }
}

/** 页头：标题 + 日期 + 状态胶囊 + 元信息胶囊。 */
@Composable
private fun SessionHeader(
    session: LectureSession,
    onRename: () -> Unit,
    videoFileMissing: Boolean = false,
    videoFromAlbum: Boolean = false
) {
    // 🔴 胶囊与状态卡必须同一口径（2026-12-21）：本机成片丢了、相册副本还在时，
    // 标题下面写「待合成」、状态卡写「在相册」、合成按钮写「缺少音频，无法合成」，
    // 三处各说各的。胶囊也认「文件在不在」：能播的就是「已合成」，只是副本在相册。
    val status = when {
        videoFromAlbum -> SessionStatus("已合成（相册副本）", ChipTone.Success)
        videoFileMissing -> SessionStatus("视频丢失", ChipTone.Error)
        else -> sessionStatus(session)
    }
    Column(modifier = Modifier.padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text = session.title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRename) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "重命名",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = formatDateTime(session.startTime),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusChip(text = status.label, tone = status.tone)
            StatusChip(
                text = formatDuration(session.durationMs),
                tone = ChipTone.Neutral,
                showDot = false
            )
            StatusChip(
                text = "${session.imageCount} 张",
                tone = ChipTone.Neutral,
                showDot = false
            )
        }
    }
}

@Composable
private fun RenameDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var newTitle by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text("重命名讲座", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = newTitle,
                onValueChange = { newTitle = it },
                label = { Text("讲座名称") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (newTitle.isNotBlank()) onConfirm(newTitle.trim())
                    else onDismiss()
                }
            ) {
                Text("确认")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun SessionTab(
    session: LectureSession,
    viewModel: PlaybackViewModel,
    lectureId: String,
    onPlayVideo: (String, String, String?, Long) -> Unit = { _, _, _, _ -> },
    /** 原始摄像头录像路径；合成后用于「改看原始录像」入口。 */
    rawVideoPath: String? = null,
    /** 解析好的可播地址（内部文件优先，其次相册副本），null = 无可播内容。 */
    videoSource: String? = null,
    /** 视频来自相册兜底（内部文件已丢失）。 */
    videoFromAlbum: Boolean = false,
    /** 会话标记已合成，但内部视频文件已经不在磁盘上。 */
    videoFileMissing: Boolean = false,
    /** 库表记了音频路径，但文件已不在磁盘上（恢复 / 清空私有目录后）。 */
    audioFileMissing: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsState()
    val isComposing = uiState is PlaybackViewModel.UiState.Composing
    val exportingNotes by viewModel.exportingNotes.collectAsState()
    // 🔴 判据必须是「解析出来的地址」而不是 session.videoPath：私有目录被清空后
    // DB 里仍留着路径字符串（非空），用它判断会给出一个点了必然报错的播放按钮。
    val canPlay = !videoSource.isNullOrEmpty()

    // 「从相册找回视频」：相册里的成片不属于本 App 的私有文件（vivo 的 MediaProvider
    // 连 owner_package_name 都不写），没有读媒体权限时查询会被过滤成 0 行。
    // 所以只在用户主动点这个入口时才申请权限，启动时不弹。
    val context = LocalContext.current
    val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.refreshVideoSource() else viewModel.onAlbumPermissionDenied()
    }
    fun findVideoInAlbum() {
        val granted = ContextCompat.checkSelfPermission(context, mediaPermission) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.refreshVideoSource() else permissionLauncher.launch(mediaPermission)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionLabel("处理状态", modifier = Modifier.padding(bottom = 2.dp))
            Spacer(Modifier.height(8.dp))
            StatusGrid(
                session = session,
                videoFileMissing = videoFileMissing,
                videoFromAlbum = videoFromAlbum,
                audioFileMissing = audioFileMissing
            )
        }

        item {
            Spacer(Modifier.height(8.dp))
            SectionLabel("AI 摘要", modifier = Modifier.padding(bottom = 8.dp))
            SummaryCard(session)
        }

        item {
            Spacer(Modifier.height(8.dp))
            SectionLabel("操作", modifier = Modifier.padding(bottom = 8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // 🔴 这里原来是 5 个 fillMaxWidth 的实心 Button 竖排——全是最高权重，
                // 没有主次，也看不出哪项做过没有，整屏像个 demo。按 Material 3 的
                // 权重分级重做（一个界面只允许一个 filled）：
                //   filled   → 播放（唯一主操作）
                //   text     → 「改看原始录像」这类备选入口
                //   tonal    → 合成（强次级，且要显示进度）
                //   outlined → 生成字幕 / 矫正图片 / 重跑（工具类，带状态副标题）
                if (canPlay) {
                    Button(
                        onClick = { onPlayVideo(lectureId, videoSource!!, session.subtitleVttPath, 0L) },
                        modifier = Modifier.fillMaxWidth().height(54.dp),
                        enabled = !isComposing,
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                // 相册里只收「合成好的成片」，播的是成片副本——
                                // 这里写「播放原始录像」会和下面那行「正在播放相册里的副本」打架
                                videoFromAlbum -> "播放相册副本"
                                session.isComposedVideo -> "播放合成视频"
                                else -> "播放原始录像"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    // 相册兜底时明确告诉用户「你看到的不是原件」：
                    // 不解释的话，用户会以为私有目录里的东西还在，删了相册副本又来问。
                    if (videoFromAlbum) {
                        Text(
                            text = "本机文件已丢失，正在播放相册《讲忆》里的副本",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // 合成后原片仍在（video_*.mp4 从不删），给一个最低权重的备选入口
                    if (session.isComposedVideo && !rawVideoPath.isNullOrEmpty()) {
                        TextButton(
                            onClick = { onPlayVideo(lectureId, rawVideoPath, session.subtitleVttPath, 0L) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isComposing
                        ) {
                            Text("改看原始录像（摄像头画面）", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                } else if (videoFileMissing) {
                    // 内部视频没了、相册也还没查到 → 多半是没给读相册权限（#52）。
                    // 这里给一个明确入口，而不是让用户对着「已合成」却无处可播。
                    OutlinedButton(
                        onClick = { findVideoInAlbum() },
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("从相册找回视频", style = MaterialTheme.typography.titleSmall)
                    }
                    Text(
                        text = "本机视频文件已丢失，成片还在相册《讲忆》里",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                FilledTonalButton(
                    onClick = { viewModel.composeVideo(lectureId) },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    // 🔴 音频文件已经不在磁盘上时不让点：合成必然挂在校验输入那一步，
                    // 用户只会收到一条看不懂的报错（会话 c7952653 恢复后就是这样）。
                    enabled = !isComposing && !audioFileMissing,
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            isComposing -> "合成中…"
                            audioFileMissing -> "缺少音频，无法合成"
                            session.isComposedVideo -> "重新合成视频"
                            else -> "合成视频"
                        },
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                if (isComposing) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToolTile(
                        icon = Icons.Default.Subtitles,
                        title = "生成字幕",
                        subtitle = if (session.subtitleCueCount > 0) "${session.subtitleCueCount} 条" else "未生成",
                        modifier = Modifier.weight(1f),
                        enabled = !isComposing,
                        onClick = { viewModel.generateSubtitles(lectureId) }
                    )
                    ToolTile(
                        icon = Icons.Default.Image,
                        title = "矫正图片",
                        subtitle = "${session.imageCount} 张",
                        modifier = Modifier.weight(1f),
                        enabled = !isComposing,
                        onClick = { viewModel.correctImages(lectureId) }
                    )
                }

                SurfaceCard(
                    modifier = Modifier.fillMaxWidth().alpha(if (isComposing) 0.5f else 1f),
                    onClick = if (isComposing) null else ({ viewModel.rebuildSubtitlesAndSummary(lectureId) })
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBadge(
                            icon = Icons.Default.AutoAwesome,
                            size = 40.dp,
                            container = MaterialTheme.colorScheme.tertiaryContainer,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            iconSize = 20.dp
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "重新生成字幕与摘要",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "重跑语音识别与 AI 分析",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowForwardIos,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                // 导出笔记：与「重新生成」同级——都是对整场讲座的一次性动作，
                // 用 SurfaceCard 行而不是按钮，避免和上面的实心主操作抢视线。
                // 导出成功/失败的路径由 ViewModel 的 message → Snackbar 显示。
                SurfaceCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = if (exportingNotes) null else ({ viewModel.exportNotes(lectureId) })
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBadge(
                            icon = Icons.Default.Download,
                            size = 40.dp,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            iconSize = 20.dp
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "导出 Markdown 笔记",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                if (exportingNotes) "正在导出…" else "摘要、重点与逐字稿 → 下载/讲忆",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (exportingNotes) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        } else {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowForwardIos,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 处理状态：一行四格 + 一行 AI。
 *
 * 🔴 原实现是「卡片里再套 2×2 瓦片」，5 个圆角块把首屏吃掉近四成，
 * 而内容不过是「已合成 / 已生成 / 329 条 / 296 张」这几个词——和顶部
 * 胶囊（已合成 · 24:40 · 296 张）几乎重复。现在压成一行统计格：
 * 同样的信息量，高度从约 110dp 降到约 56dp，首屏能露出操作区。
 */
@Composable
private fun StatusGrid(
    session: LectureSession,
    videoFileMissing: Boolean,
    videoFromAlbum: Boolean,
    audioFileMissing: Boolean
) {
    // 🔴 「视频」这一列判的是**合成产物在不在**，不是「录制时有没有摄像头录像」。
    // isComposedVideo 同时认 final_（有字幕）和 slideshow_（无字幕成品）——此前只认
    // final_，无字幕讲座合成完这里仍写「待合成」，右边却是「音频 已生成」，
    // 上面还挂着「合成视频」按钮，用户看到的状态自相矛盾（2026-12-21）。
    //
    // 🔴 而且「库表里有路径」不等于「文件还在」（同一天的真机反例，会话 c7952653）：
    // 那场 24 分钟的讲座恢复后只剩字幕和抓拍图，音频 / 录像都没回来，DB 两列路径
    // 却都在。只判字段非空就会写出一个根本不存在的音频。所以先问磁盘、再问状态。
    val videoText = when {
        videoFromAlbum -> "在相册"
        videoFileMissing -> "丢失"
        session.isComposedVideo -> "已合成"
        session.isVideoGenerated -> "待合成"
        else -> "无录像"
    }
    val videoTone = when {
        videoFromAlbum -> TileState.Warning
        videoFileMissing -> TileState.Error
        session.isComposedVideo -> TileState.Success
        else -> TileState.Neutral
    }
    val audioText = when {
        audioFileMissing -> "丢失"
        session.audioPath.isNotBlank() -> "已生成"
        else -> "缺失"
    }
    val audioTone = when {
        audioFileMissing -> TileState.Error
        session.audioPath.isNotBlank() -> TileState.Success
        else -> TileState.Neutral
    }
    val subtitleText = when {
        session.subtitleCueCount > 0 -> "${session.subtitleCueCount} 条"
        session.transcriptionState == LectureSession.ProcessingSubState.FAILED -> "失败"
        session.transcriptionState == LectureSession.ProcessingSubState.PENDING -> "处理中"
        else -> "暂无"
    }
    val subtitleTone = when {
        session.subtitleCueCount > 0 -> TileState.Success
        session.transcriptionState == LectureSession.ProcessingSubState.FAILED -> TileState.Error
        else -> TileState.Neutral
    }
    // 🔴 AI 状态不能只看 session.aiState（2026-12-19 用户发现的显示矛盾）：
    // 手动在「AI 分析」页跑过分析后，库里 aiState 仍是录制收尾时写的
    // SKIPPED_NOT_CONFIGURED，于是这里显示「未配置」，而正下方就是完整摘要。
    // 判据改成「有没有产出」优先：有 summaryText 就是已完成。
    val aiText = when {
        !session.summaryText.isNullOrBlank() -> "已完成"
        session.aiState == LectureSession.ProcessingSubState.SUCCESS -> "已完成"
        session.aiState == LectureSession.ProcessingSubState.PENDING ||
            session.aiState == LectureSession.ProcessingSubState.IN_PROGRESS -> "处理中"
        session.aiState == LectureSession.ProcessingSubState.FAILED -> "失败"
        session.aiState == LectureSession.ProcessingSubState.SKIPPED_NOT_CONFIGURED -> "未配置"
        else -> "待处理"
    }
    val aiTone = when {
        !session.summaryText.isNullOrBlank() -> TileState.Success
        session.aiState == LectureSession.ProcessingSubState.SUCCESS -> TileState.Success
        session.aiState == LectureSession.ProcessingSubState.FAILED -> TileState.Error
        // 「没配 Key」不是错误，用中性色：之前用 Warning（陶土色）太扎眼，
        // 整块状态里唯一一抹橙色就在提示一件根本不紧急的事。
        else -> TileState.Neutral
    }

    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InlineStat("视频", videoText, videoTone, Modifier.weight(1f))
                StatDivider()
                InlineStat("音频", audioText, audioTone, Modifier.weight(1f))
                StatDivider()
                InlineStat("字幕", subtitleText, subtitleTone, Modifier.weight(1f))
                StatDivider()
                InlineStat("PPT", "${session.imageCount} 张",
                    if (session.imageCount > 0) TileState.Success else TileState.Neutral,
                    Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = tileColor(aiTone),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "AI 分析",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = aiText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tileColor(aiTone)
                )
            }
        }
    }
}

/**
 * 统计格里的一列：状态点 + 值 + 小标题。
 *
 * 2026-12-19 调：原来把「值」整串染成状态色，四列全绿时像一排警报灯，
 * 反而看不出哪个真有问题。现在状态只用一个小圆点表达，值本身用墨色，
 * 只有失败/缺失才染成 error——一块状态卡里最多出现一个「红点」。
 */
@Composable
private fun InlineStat(label: String, value: String, tone: TileState, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .background(tileColor(tone), CircleShape)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                color = if (tone == TileState.Error) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(28.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    )
}

@Composable
private fun tileColor(state: TileState) = when (state) {
    TileState.Success -> MaterialTheme.colorScheme.tertiary
    TileState.Error -> MaterialTheme.colorScheme.error
    TileState.Warning -> MaterialTheme.colorScheme.secondary
    TileState.Neutral -> MaterialTheme.colorScheme.onSurfaceVariant
}

private enum class TileState { Success, Error, Warning, Neutral }

@Composable
private fun SummaryCard(session: LectureSession) {
    val summary = session.summaryText
    if (summary.isNullOrBlank()) {
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    "暂无摘要",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "配置 AI 服务后，可在「AI 分析」页生成课堂总结、重点与关键词。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    } else {
        SurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // 🔴 AI 摘要本身是 Markdown（模型输出 `**重点**`、`- 条目`、`## 标题`）。
                // 此前这里用 Text(summary) 直接渲染，星号和井号原样显示——2026-12-20
                // 用户在「总结」里看到 `**` 才发现。LLM 产出的文本一律走 MarkdownText。
                MarkdownText(
                    markdown = summary,
                    baseStyle = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 26.sp
                )
            }
        }
    }
}

@Composable
fun SubtitlesTab(
    subtitles: List<com.lecturepal.app.domain.model.Subtitle>,
    viewModel: PlaybackViewModel,
    lectureId: String,
    listState: LazyListState? = null,
    highlightSubtitleId: String? = null,
    /**
     * 点按一行 → 跳到视频对应时刻。为 null（没有可播放录像）时退回「点按编辑」，
     * 保证在只有录音的会话里编辑入口不会消失。
     */
    onJumpTo: ((Long) -> Unit)? = null
) {
    // ASR 对专业术语/人名几乎必错，不给编辑入口，逐字稿就永远只能看不能拿来复习。
    var editing by remember { mutableStateOf<com.lecturepal.app.domain.model.Subtitle?>(null) }
    val state = listState ?: rememberLazyListState()

    if (subtitles.isEmpty()) {
        EmptyState(
            icon = Icons.Default.Subtitles,
            title = "还没有字幕",
            description = "在「会话」页点「生成字幕」，或重新生成字幕与摘要",
            modifier = Modifier.fillMaxSize()
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp)
        ) {
            item {
                Text(
                    text = if (onJumpTo != null) {
                        "点按一行跳到视频对应时刻 · 点铅笔修正识别文本"
                    } else {
                        "点按任意一行可修正识别文本"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
            }
            itemsIndexed(subtitles) { index, subtitle ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (subtitle.subtitleId == highlightSubtitleId) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            } else {
                                Color.Transparent
                            }
                        )
                        .clickable {
                            if (onJumpTo != null) onJumpTo(subtitle.startTimeMs)
                            else editing = subtitle
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.width(66.dp)) {
                        Text(
                            text = formatTime(subtitle.startTimeMs),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = formatTime(subtitle.endTimeMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = subtitle.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        // 置信度是识别质量的辅助信息，不是阅读主体：正常识别（≥0.8）
                        // 不打扰阅读，只有偏低的才提示——否则每一行都挂一句「置信度 0.9」，
                        // 整页像调试面板（真机截图观感）。
                        if (subtitle.confidence < 0.8f) {
                            Text(
                                text = "识别置信度较低（${(subtitle.confidence * 100).toInt()}%）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    if (onJumpTo != null) {
                        IconButton(onClick = { editing = subtitle }) {
                            Icon(
                                Icons.Default.Edit,
                                contentDescription = "修正识别文本",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
                if (index != subtitles.lastIndex) HairlineDivider()
            }
        }
    }

    editing?.let { target ->
        SubtitleEditDialog(
            initialText = target.text,
            onDismiss = { editing = null },
            onConfirm = { text ->
                if (text != target.text) {
                    viewModel.updateSubtitleText(lectureId, target.subtitleId, text)
                }
                editing = null
            }
        )
    }
}

@Composable
private fun SubtitleEditDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text("修正字幕", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("识别文本") },
                minLines = 3,
                maxLines = 8,
                shape = RoundedCornerShape(14.dp)
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (text.isNotBlank()) onConfirm(text.trim()) else onDismiss()
                },
                enabled = text.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
fun SlicesTab(
    slices: List<com.lecturepal.app.domain.model.AudioSlice>,
    viewModel: PlaybackViewModel
) {
    if (slices.isEmpty()) {
        EmptyState(
            icon = Icons.Default.AudioFile,
            title = "还没有音频切片",
            description = "录制结束后会自动按语音端点切片，用于离线识别",
            modifier = Modifier.fillMaxSize()
        )
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(slices) { index, slice ->
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconBadge(
                            icon = Icons.Default.GraphicEq,
                            size = 38.dp,
                            container = MaterialTheme.colorScheme.primaryContainer,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            iconSize = 18.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "片段 ${index + 1}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${formatTime(slice.startTimeUs / 1000)} – ${formatTime(slice.endTimeUs / 1000)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = formatDuration(slice.durationUs / 1000),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(onClick = { viewModel.deleteAudioSlice(slice.sliceId) }) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "删除切片",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ImagesTab(
    images: List<com.lecturepal.app.domain.model.CaptureImage>,
    onOpenImage: (Int) -> Unit = {}
) {
    if (images.isEmpty()) {
        EmptyState(
            icon = Icons.Default.Image,
            title = "还没有抓拍图片",
            description = "录制时点击抓拍键或按音量键，即可拍下当前 PPT",
            modifier = Modifier.fillMaxSize()
        )
    } else {
        // 🔴 2026-12-19 真机事故：DB 里可能残留「记录还在、文件没了」的行
        // （实测一场 296 条只剩 30 个文件）。缺失的格子不再逐个渲染，改成
        // 顶部一条汇总提示——否则 266 个「文件已丢失」占位会把还能看的图淹没。
        val existing = remember(images) {
            images.withIndex().filter {
                File(it.value.imagePath).exists() ||
                    (!it.value.correctedImagePath.isNullOrEmpty() &&
                        File(it.value.correctedImagePath!!).exists())
            }
        }
        val missing = images.size - existing.size
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (missing > 0) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MissingFilesNotice(missing = missing, total = images.size)
                }
            }
            gridItemsIndexed(existing) { _, indexed ->
                ImageTile(
                    index = indexed.index,
                    image = indexed.value,
                    onClick = { onOpenImage(indexed.index) }
                )
            }
        }
    }
}

/** 文件缺失汇总提示：告诉用户"少了多少张"，而不是让占位块占满整屏。 */
@Composable
private fun MissingFilesNotice(missing: Int, total: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.BrokenImage,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "有 $missing / $total 张抓拍图片的文件已丢失，这里只显示仍可查看的图",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ImageTile(
    index: Int,
    image: com.lecturepal.app.domain.model.CaptureImage,
    onClick: () -> Unit = {}
) {
    // 只有成功矫正（MODE_CORRECTED）才展示矫正图；低分回退产物是
    // 扭曲废片/原图副本，展示原图更诚实（下方仍会标注回退原因）。
    val imagePath = if (image.correctionMode == PerspectiveCorrector.MODE_CORRECTED &&
        !image.correctedImagePath.isNullOrEmpty() &&
        File(image.correctedImagePath!!).exists()
    ) image.correctedImagePath!! else image.imagePath

    // 卡片整体可点：进全屏查看器（原图 / 缩放）。网格里是 Crop 过的
    // 16:9 缩略图，看不清 PPT 小字，必须给一条「看大图」的路。
    SurfaceCard(modifier = Modifier.fillMaxWidth(), onClick = onClick, contentPadding = 0.dp) {
        // 🔴 必须传 File 而非裸路径字符串：imagePath 是 /data/.../foo.jpg
        // 这种无 scheme 的绝对路径，Coil 2.x 的 String→Uri 映射对无 scheme
        // 的 Uri 不匹配任何 fetcher（FileUriFetcher 只认 file://），会静默
        // 加载失败、图片空白——表现为“图片看不了”。传 File 则走 FileUriMapper
        // 映射成 file:// Uri，正常加载。
        //
        // 2026-12-19：真机出现 DB 有记录、磁盘没文件的会话（296 条记录只剩
        // 30 个文件），这类格子原来是一片空白。现在显式标「文件已丢失」，
        // 别再让用户以为是加载慢。
        val fileExists = remember(imagePath) { File(imagePath).exists() }
        if (!fileExists) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.BrokenImage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "文件已丢失",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        } else {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(File(imagePath))
                    .crossfade(220)
                    .build(),
                contentDescription = "抓拍图片 ${index + 1}",
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                contentScale = ContentScale.Crop
            )
        }
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(
                text = "第 ${index + 1} 张 · ${formatTime(image.audioTimestampUs / 1000)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (image.correctedImagePath != null) {
                val modeText = when (image.correctionMode) {
                    PerspectiveCorrector.MODE_CORRECTED -> "已矫正"
                    PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED -> "未检测到屏幕"
                    PerspectiveCorrector.MODE_FALLBACK_LOW_CONFIDENCE -> "置信度不足"
                    else -> "保留原图"
                }
                Text(
                    text = modeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (image.correctionMode == PerspectiveCorrector.MODE_CORRECTED)
                        MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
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
private fun ToolTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    SurfaceCard(
        modifier = modifier.alpha(if (enabled) 1f else 0.5f),
        onClick = if (enabled) onClick else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

/** 长耗时处理态：线性进度（已知进度用 determinate，未知用 indeterminate）+ 阶段文案。 */
@Composable
private fun ProcessingState(title: String, progress: Int? = null) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 40.dp),
        contentAlignment = Alignment.Center
    ) {
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { (progress.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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

private fun formatDateTime(epochMs: Long): String {
    val dateTime = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
    val weekdays = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")
    val weekday = weekdays[dateTime.dayOfWeek.value - 1]
    return String.format(
        "%d月%d日 %s · %02d:%02d",
        dateTime.monthValue,
        dateTime.dayOfMonth,
        weekday,
        dateTime.hour,
        dateTime.minute
    )
}
