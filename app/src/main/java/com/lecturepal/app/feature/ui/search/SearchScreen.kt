package com.lecturepal.app.feature.ui.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.app.domain.model.AiSearchHit
import com.lecturepal.app.domain.model.LectureSearchHit
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.usecase.LectureSearchResult
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.SurfaceCard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 跨讲座搜索：同时搜讲座标题和所有字幕正文。
 *
 * 逐字稿命中直接定位到具体一条字幕（进详情页后自动切到「字幕」Tab 并滚到该行），
 * 这是 Otter / 通义听悟一类工具最核心的复习入口——录了四十节课，
 * 能不能一下搜到「三羧酸循环」决定这份记录有没有用。
 */
@Composable
fun SearchScreen(
    initialQuery: String,
    onBack: () -> Unit,
    onOpenLecture: (lectureId: String, subtitleId: String?) -> Unit
) {
    val viewModel: SearchViewModel = hiltViewModel()
    val query by viewModel.query.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.setInitialQuery(initialQuery)
    }

    // 外层 AppNavigation 的 Scaffold 已经扣过系统栏 inset，这里再算一次会多出一条缝。
    // 顶栏自己带 statusBarsPadding，顶部无需在这里补。
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { LectureTopBar(title = "搜索", onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            SearchInput(
                query = query,
                onQueryChange = viewModel::updateQuery,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
            )
            Spacer(Modifier.height(8.dp))

            Box(modifier = Modifier.weight(1f)) {
                when (val state = uiState) {
                    SearchViewModel.UiState.Idle -> EmptyState(
                        icon = Icons.Default.Search,
                        title = "搜索讲座与字幕",
                        description = "输入关键词，在所有讲座的标题、字幕和 AI 笔记中查找",
                        modifier = Modifier.fillMaxSize()
                    )

                    is SearchViewModel.UiState.Searching -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(top = 48.dp),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    is SearchViewModel.UiState.Error -> EmptyState(
                        icon = Icons.Default.Close,
                        title = "搜索失败",
                        description = state.message,
                        tint = MaterialTheme.colorScheme.error,
                        container = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxSize()
                    )

                    is SearchViewModel.UiState.Results -> {
                        val result = state.result
                        if (result.isEmpty) {
                            EmptyState(
                                icon = Icons.Default.Search,
                                title = "没有找到「${result.query}」",
                                description = "换个关键词试试；字幕或 AI 笔记生成完成后才能搜到对应内容",
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            SearchResults(
                                result = result,
                                onOpenLecture = onOpenLecture
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchInput(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier,
        placeholder = {
            Text(
                "搜索标题、字幕或 AI 笔记",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "清空",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else null,
        singleLine = true,
        shape = RoundedCornerShape(16.dp),
        textStyle = MaterialTheme.typography.bodyMedium,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary
        )
    )
}

@Composable
private fun SearchResults(
    result: LectureSearchResult,
    onOpenLecture: (lectureId: String, subtitleId: String?) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (result.sessions.isNotEmpty()) {
            item { SectionLabel("讲座", modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)) }
            items(result.sessions, key = { "session_${it.lectureId}" }) { session ->
                SessionHitCard(
                    session = session,
                    query = result.query,
                    onClick = { onOpenLecture(session.lectureId, null) }
                )
            }
        }

        if (result.aiHits.isNotEmpty()) {
            item {
                SectionLabel(
                    "AI 笔记 · ${result.aiHits.size} 条",
                    modifier = Modifier.padding(top = if (result.sessions.isEmpty()) 8.dp else 14.dp, bottom = 2.dp)
                )
            }
            items(result.aiHits, key = { "ai_${it.lectureId}" }) { hit ->
                AiHitCard(
                    hit = hit,
                    query = result.query,
                    onClick = { onOpenLecture(hit.lectureId, null) }
                )
            }
        }

        if (result.subtitleHits.isNotEmpty()) {
            item {
                SectionLabel(
                    "字幕片段 · ${result.subtitleHits.size} 条",
                    modifier = Modifier.padding(
                        top = if (result.sessions.isEmpty() && result.aiHits.isEmpty()) 8.dp else 14.dp,
                        bottom = 2.dp
                    )
                )
            }
            // 按讲座分组，组内保持时间顺序。groupBy 用 LinkedHashMap，
            // 顺序沿用 SQL 的「讲座时间倒序 + 字幕时间正序」。
            val grouped = result.subtitleHits.groupBy { it.subtitle.lectureId }
            grouped.forEach { (lectureId, hits) ->
                item(key = "lecture_header_$lectureId") {
                    Text(
                        text = hits.first().lectureTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(hits, key = { it.subtitle.subtitleId }) { hit ->
                    SubtitleHitCard(
                        hit = hit,
                        query = result.query,
                        onClick = { onOpenLecture(lectureId, hit.subtitle.subtitleId) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SessionHitCard(
    session: LectureSession,
    query: String,
    onClick: () -> Unit
) {
    SurfaceCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBadge(
                icon = Icons.Default.Slideshow,
                size = 40.dp,
                container = MaterialTheme.colorScheme.secondaryContainer,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = highlight(session.title, query),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatDate(session.startTime)} · ${formatDuration(session.durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AiHitCard(
    hit: AiSearchHit,
    query: String,
    onClick: () -> Unit
) {
    SurfaceCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBadge(
                icon = Icons.Default.AutoAwesome,
                size = 40.dp,
                container = MaterialTheme.colorScheme.tertiaryContainer,
                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = hit.lectureTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = highlight(hit.snippet(query), query),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = formatDate(hit.lectureStartTime),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SubtitleHitCard(
    hit: LectureSearchHit,
    query: String,
    onClick: () -> Unit
) {
    SurfaceCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Default.Subtitles,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(15.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatClock(hit.subtitle.startTimeMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.width(46.dp)
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = highlight(hit.subtitle.text, query),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** 把命中关键词刷成主题软底色。ASCII 不区分大小写，与 SQLite LIKE 的语义保持一致。 */
@Composable
private fun highlight(text: String, query: String): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    val background = MaterialTheme.colorScheme.primaryContainer
    val foreground = MaterialTheme.colorScheme.onPrimaryContainer
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < text.length) {
            val index = text.indexOf(query, cursor, ignoreCase = true)
            if (index < 0) {
                append(text.substring(cursor))
                break
            }
            append(text.substring(cursor, index))
            withStyle(SpanStyle(background = background, color = foreground, fontWeight = FontWeight.SemiBold)) {
                append(text.substring(index, index + query.length))
            }
            cursor = index + query.length
        }
    }
}

private val dateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("M月d日 HH:mm")

private fun formatDate(timestamp: Long): String {
    return Instant.ofEpochMilli(timestamp)
        .atZone(ZoneId.systemDefault())
        .format(dateFormatter)
}

private fun formatDuration(durationMs: Long): String {
    val totalMinutes = durationMs / 60000
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours} 小时 ${minutes} 分" else "${minutes} 分钟"
}

private fun formatClock(milliseconds: Long): String {
    val totalSeconds = milliseconds / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%02d:%02d", minutes, seconds)
    }
}
