package com.lecturepal.app.feature.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.SectionLabel
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * 「问讲忆」——底部导航第二个一级页（2026-12-19 加）。
 *
 * 问答本身是**单讲座**的（Agent P0 只挂了本场字幕的只读工具），所以这一页
 * 只做一件事：挑一节讲座，进到已有的问答页。不做全局聊天框——那需要跨讲座
 * 工具（Agent P1），现在放上去只能装样子。
 *
 * 视觉沿用首页的编辑排版：小字日期 + 大标题 + 一句说明，然后是无卡片的
 * 扁平列表（和首页列表同一种行结构），点任意一行进问答。
 */
@Composable
fun AgentHubScreen(
    onOpenLecture: (String) -> Unit,
    viewModel: AgentHubViewModel = hiltViewModel()
) {
    val sessionsState by viewModel.sessions.collectAsState()
    val sessions = sessionsState.orEmpty()

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = padding.calculateTopPadding() + 8.dp,
                bottom = padding.calculateBottomPadding() + 28.dp
            )
        ) {
            item {
                Column {
                    Text(
                        text = todayLine(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        letterSpacing = 1.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "问讲忆",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "选一节课，AI 会读它的字幕和幻灯片回答，并给出能跳回视频的时间点",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (sessionsState == null) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 72.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            } else if (sessions.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Default.AutoAwesome,
                        title = "还没有可以提问的讲座",
                        description = "先录一节课，转写完成后就能基于字幕提问"
                    )
                }
            } else {
                item {
                    Spacer(Modifier.height(26.dp))
                    SectionLabel("选择讲座", modifier = Modifier.padding(bottom = 6.dp))
                }
                items(sessions, key = { it.lectureId }) { session ->
                    AgentLectureRow(
                        session = session,
                        onClick = { onOpenLecture(session.lectureId) }
                    )
                }
            }
        }
    }
}

/** 一行讲座：AI 图标 + 标题/时间 + 右侧箭头。与首页列表保持同一套密度。 */
@Composable
private fun AgentLectureRow(
    session: LectureSession,
    onClick: () -> Unit
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconBadge(
                icon = Icons.Default.AutoAwesome,
                size = 42.dp,
                container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${formatDay(session.startTime)} · ${formatDuration(session.durationMs)} · ${session.imageCount} 张 PPT",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp)
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    }
}

private fun todayLine(): String {
    val today = LocalDate.now()
    val weekday = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[today.dayOfWeek.value - 1]
    return "${today.monthValue}月${today.dayOfMonth}日 · $weekday"
}

/** 与今天比：今天 / 昨天 / 3 天前，比绝对日期好扫。 */
private fun formatDay(timeMs: Long): String {
    val zone = ZoneId.systemDefault()
    val date = java.time.Instant.ofEpochMilli(timeMs).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(date, LocalDate.now())
    return when (days) {
        0L -> "今天"
        1L -> "昨天"
        in 2L..6L -> "${days} 天前"
        else -> "${date.monthValue}月${date.dayOfMonth}日"
    }
}

private fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000).toInt()
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, secs)
    else String.format(Locale.US, "%02d:%02d", minutes, secs)
}
