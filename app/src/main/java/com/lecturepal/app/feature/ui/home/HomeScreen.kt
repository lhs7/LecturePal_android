package com.lecturepal.app.feature.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.SessionStatus
import com.lecturepal.app.feature.ui.components.ChipTone
import com.lecturepal.app.feature.ui.components.StatusChip
import com.lecturepal.app.feature.ui.components.SurfaceCard
import com.lecturepal.app.feature.ui.components.chipColors
import com.lecturepal.app.feature.ui.components.sessionStatus
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 首页 —— 我的讲座。
 *
 * 2026-12-17 视觉精修（软著说明书截图用）：
 * - 顶部从「居中标题 + 副标题」的模板式 AppBar，改成编辑排版式的大标题页头：
 *   一行日期小字、一行 34sp 的「我的讲座」、一行「N 场 · X 小时 · Y 张」统计。
 *   大标题建立视觉重心，统计行交代规模，这是阅读型 App 的通用做法。
 * - 列表按 今天 / 昨天 / 本周 / 更早 分组，配小号宽字距分区标题。
 * - 卡片从「左侧色条 + 三枚按钮」改为「PPT 缩略图 + 标题/元信息/状态胶囊 + 溢出菜单」：
 *   缩略图让列表一眼看出是讲座笔记；破坏性操作（删除）收进菜单，不再常驻。
 * - 搜索框、空状态、状态胶囊统一走 components 包，和详情页同一套语言。
 */

@Composable
fun HomeScreen(
    onStartRecording: () -> Unit,
    onViewLecture: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAiAnalysis: (String) -> Unit,
    onOpenSearch: (String) -> Unit = {}
) {
    val viewModel: HomeViewModel = hiltViewModel()
    val sessionsState by viewModel.sessions.collectAsState()
    // null = 首次查询还没返回，此时不显示空状态，避免「先闪一下没有记录」
    val sessions = sessionsState.orEmpty()
    val thumbnails by viewModel.thumbnails.collectAsState()
    val scope = rememberCoroutineScope()

    var query by rememberSaveable { mutableStateOf("") }
    val now = remember { System.currentTimeMillis() }

    val filtered = remember(sessions, query) {
        if (query.isBlank()) sessions
        else sessions.filter { it.title.contains(query.trim(), ignoreCase = true) }
    }
    val groups = remember(filtered) { groupSessions(filtered, now) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onStartRecording,
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary,
                shape = RoundedCornerShape(20.dp),
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = {
                    Text(
                        "开始录制",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 108.dp
            )
        ) {
            item {
                HomeHeader(
                    sessions = sessions,
                    loading = sessionsState == null,
                    onOpenSettings = onOpenSettings
                )
            }

            if (sessionsState == null) {
                item { HomeLoading() }
            } else {
                if (sessions.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(18.dp))
                        SearchField(
                            query = query,
                            onQueryChange = { query = it }
                        )
                    }
                    // 首页搜索框只即时过滤标题；字幕正文的搜索交给独立搜索页，
                    // 输入非空时给一个明确的「再往下搜一层」入口。
                    if (query.isNotBlank()) {
                        item {
                            TextButton(
                                onClick = { onOpenSearch(query.trim()) },
                                contentPadding = PaddingValues(horizontal = 4.dp)
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "搜索所有讲座的标题、字幕与 AI 笔记「${query.trim()}」",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }
                    }
                }

                when {
                    sessions.isEmpty() -> item {
                        HomeEmptyState(onStartRecording)
                    }

                    filtered.isEmpty() -> item {
                        EmptyState(
                            icon = Icons.Default.Search,
                            title = "没有找到相关讲座",
                            description = "换个关键词试试，或清空搜索查看全部记录"
                        )
                    }

                    else -> groups.forEach { group ->
                        item(key = "header_${group.label}") {
                            Spacer(Modifier.height(24.dp))
                            SectionLabel(group.label, modifier = Modifier.padding(bottom = 10.dp))
                        }
                        items(group.sessions, key = { it.lectureId }) { session ->
                            LectureCard(
                                session = session,
                                thumbnailPath = thumbnails[session.lectureId],
                                onView = { onViewLecture(session.lectureId) },
                                onOpenAiAnalysis = { onOpenAiAnalysis(session.lectureId) },
                                onDelete = { scope.launch { viewModel.deleteSession(session.lectureId) } },
                                onRename = { title -> scope.launch { viewModel.updateTitle(session.lectureId, title) } }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 页头：日期 + 大标题 + 统计，右上角设置入口。 */
@Composable
private fun HomeHeader(
    sessions: List<LectureSession>,
    loading: Boolean,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = todayLine(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 1.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "我的讲座",
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (!loading && sessions.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "${sessions.size} 场讲座 · ${formatTotalDuration(sessions.sumOf { it.durationMs })} · " +
                        "${sessions.sumOf { it.imageCount }} 张幻灯片",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Box(
            modifier = Modifier
                .padding(top = 4.dp)
                .size(44.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape)
                .clip(CircleShape)
                .clickable(onClick = onOpenSettings),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Settings,
                contentDescription = "设置",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

/**
 * 搜索框：44dp 高的胶囊。
 *
 * 🔴 原来是 Material3 `TextField`（默认最小高度 56dp，加上内边距约 66dp），
 * 截图里它比列表首行还高，显得笨重也把列表挤下去。这里换成 BasicTextField
 * 自绘容器：高度可控，形态和微信 / QQ 的搜索条一致。
 */
@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape)
            .padding(start = 14.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            Icons.Default.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(8.dp))
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) {
                Text(
                    "搜索讲座标题",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = { onQueryChange("") },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "清空",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** 首次查询期间的占位：一个安静的加载提示，不显示空状态文案。 */
@Composable
private fun HomeLoading() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 72.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(12.dp))
            Text(
                "正在加载讲座…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 空状态：一本"待翻开"的笔记本 —— 图标收进柔和圆片，正文有引导。 */
@Composable
private fun HomeEmptyState(onStartRecording: () -> Unit) {
    EmptyState(
        icon = Icons.Default.Mic,
        title = "还没有讲座记录",
        description = "录音 + 自动抓拍 PPT，离线生成字幕与摘要\n让每一堂课都留下可回看的笔记",
        action = {
            Button(
                onClick = onStartRecording,
                shape = RoundedCornerShape(24.dp),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("开始第一场录制", style = MaterialTheme.typography.labelLarge)
            }
        }
    )
}

/**
 * 列表行里的状态：小圆点 + 文字。
 *
 * 和 [StatusChip] 的区别只在外观——胶囊留给详情页头部；列表一屏会出现
 * 十几行，彩色药丸会把整页切成一块块色块（大厂列表都是纯文字 + 少量颜色）。
 */
@Composable
private fun StatusLine(text: String, tone: ChipTone) {
    val (_, fg) = chipColors(tone)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(fg.copy(alpha = 0.9f), CircleShape)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg
        )
    }
}

@Composable
private fun LectureCard(
    session: LectureSession,
    thumbnailPath: String?,
    onView: () -> Unit,
    onOpenAiAnalysis: () -> Unit,
    onDelete: () -> Unit,
    onRename: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }

    val status = sessionStatus(session)

    // 扁平列表行（对齐微信 / QQ 的列表密度）：不再用卡片包裹，行间用 1px
    // 分隔线，一屏能多看两三条记录。状态从大药丸改成「小圆点 + 文字」，
    // 视觉噪音降下来，也不再用彩色块抢标题的注意力。
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onView)
                .padding(top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LectureThumbnail(
                path = thumbnailPath,
                modifier = Modifier
                    .width(96.dp)
                    .height(68.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${formatDuration(session.durationMs)} · ${session.imageCount} 张 PPT",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                StatusLine(text = status.label, tone = status.tone)
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    DropdownMenuItem(
                        text = { Text("AI 分析") },
                        leadingIcon = {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            onOpenAiAnalysis()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("重命名") },
                        leadingIcon = {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        onClick = {
                            menuExpanded = false
                            newTitle = session.title
                            showRenameDialog = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            showDeleteDialog = true
                        }
                    )
                }
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 110.dp), // 与文字左边缘对齐（缩略图 96 + 间距 14）
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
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
                        if (newTitle.isNotBlank()) {
                            scope.launch { onRename(newTitle.trim()) }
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

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            shape = RoundedCornerShape(28.dp),
            title = { Text("删除讲座", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "确定要删除「${session.title}」吗？\n相关的音频、视频、PPT 抓拍照和字幕都会被删除，且无法恢复。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    scope.launch { onDelete() }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/**
 * 缩略图：先铺一层软底 + 幻灯片图标，再把 AsyncImage 盖上去。
 * 图片加载失败 / 文件不存在时 AsyncImage 不绘制任何东西，图标自然露出来，
 * 不会出现白色空块。
 */
@Composable
private fun LectureThumbnail(path: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.Slideshow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(24.dp)
        )
        if (!path.isNullOrBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(File(path))
                    .crossfade(220)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private data class SessionGroup(val label: String, val sessions: List<LectureSession>)

/**
 * 按「今天 / 昨天 / 本周 / 更早」分组，保持 sessions 原有顺序
 * （DAO 已按 startTime 倒序返回），空分组不输出。
 */
private fun groupSessions(sessions: List<LectureSession>, now: Long): List<SessionGroup> {
    val order = listOf("今天", "昨天", "本周", "更早")
    val buckets = linkedMapOf<String, MutableList<LectureSession>>()
    sessions.forEach { session ->
        buckets.getOrPut(bucketOf(session.startTime, now)) { mutableListOf() }.add(session)
    }
    return order.mapNotNull { label ->
        buckets[label]?.let { SessionGroup(label, it) }
    }
}

private val WEEKDAY_CN = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

private fun weekdayOf(date: LocalDate): String = WEEKDAY_CN[date.dayOfWeek.value - 1]

private fun todayLine(): String {
    val today = LocalDate.now()
    return "${today.monthValue}月${today.dayOfMonth}日 · ${weekdayOf(today)}"
}

private fun bucketOf(time: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(date, today)
    return when {
        days <= 0L -> "今天"
        days == 1L -> "昨天"
        days < 7L -> "本周"
        else -> "更早"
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

private fun formatTotalDuration(durationMs: Long): String {
    val minutes = durationMs / 60_000.0
    return if (minutes >= 60) {
        String.format(Locale.CHINA, "%.1f 小时", minutes / 60)
    } else {
        "${minutes.toInt().coerceAtLeast(1)} 分钟"
    }
}
