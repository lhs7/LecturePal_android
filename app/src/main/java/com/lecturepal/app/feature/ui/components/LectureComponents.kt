package com.lecturepal.app.feature.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lecturepal.app.domain.model.LectureSession

/**
 * 全应用共用的视觉组件。
 *
 * 2026-12-17 新增：此前每个页面各写各的 Surface / Card / 胶囊，圆角 8/16/18/50
 * 混用、状态色到处硬编码，同一个“已合成”在首页和详情页长得不一样。
 * 现在统一收口到这里，改一处全站生效——这也是软著说明书截图能看起来
 * “像一个产品而不是几页 demo”的前提。
 */

/** 分区小标题：全大写感的小字 + 宽字距，用来分隔列表区块。 */
@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.9.sp,
        color = color,
        modifier = modifier
    )
}

/** 状态胶囊的语义色。颜色全部取自主题，不在调用处写 hex。 */
enum class ChipTone { Neutral, Primary, Success, Warning, Error }

@Composable
fun chipColors(tone: ChipTone): Pair<Color, Color> = when (tone) {
    ChipTone.Neutral -> MaterialTheme.colorScheme.surfaceContainerHigh to
        MaterialTheme.colorScheme.onSurfaceVariant
    ChipTone.Primary -> MaterialTheme.colorScheme.primaryContainer to
        MaterialTheme.colorScheme.onPrimaryContainer
    ChipTone.Success -> MaterialTheme.colorScheme.tertiaryContainer to
        MaterialTheme.colorScheme.onTertiaryContainer
    ChipTone.Warning -> MaterialTheme.colorScheme.secondaryContainer to
        MaterialTheme.colorScheme.onSecondaryContainer
    ChipTone.Error -> MaterialTheme.colorScheme.errorContainer to
        MaterialTheme.colorScheme.onErrorContainer
}

/**
 * 状态胶囊：软底 + 同色系深字 + 前置小圆点。
 * 圆点让状态在灰度截图里也能被一眼识别（软著说明书是黑白打印的概率不小）。
 */
@Composable
fun StatusChip(
    text: String,
    tone: ChipTone = ChipTone.Neutral,
    modifier: Modifier = Modifier,
    showDot: Boolean = true
) {
    val (bg, fg) = chipColors(tone)
    Surface(shape = CircleShape, color = bg, contentColor = fg, modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(fg.copy(alpha = 0.9f), CircleShape)
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
    }
}

/**
 * 讲座状态的统一口径（首页卡片 / 详情页头 / 状态区共用）。
 *
 * 🔴 状态必须综合 processingStatus，不能只看 isVideoGenerated/isComposedVideo。
 * 此前只有三分支：非合成产物一律显示「处理中」——处理已 COMPLETED 但没合成
 * （比如只有字幕+摘要、或合成失败）的会话，在首页永远显示「处理中」，
 * 用户以为卡死（真机会话 646c1c39 即如此）。顺序即优先级。
 */
data class SessionStatus(val label: String, val tone: ChipTone)

/**
 * @param videoMissing 库里记了视频路径、磁盘上却找不到文件（判据 `isMediaFileMissing`）。
 *   首页列表会传它——否则恢复丢失文件之后，详情页写「视频丢失」、首页还写「已合成」，
 *   同一场讲座两个页面各说各的（2026-12-21）。
 *
 * 🔴 处理状态（失败 / 处理中 / 部分完成）排在 `videoMissing` 前面：
 * 处理失败但录像还在的会话，用户要做的是重试处理；写「视频丢失」会盖掉真正的原因。
 */
fun sessionStatus(session: LectureSession, videoMissing: Boolean = false): SessionStatus {
    val status = session.processingStatus
    return when {
        status == LectureSession.ProcessingStatus.FAILED -> SessionStatus("处理失败", ChipTone.Error)
        status == LectureSession.ProcessingStatus.PENDING ||
            status == LectureSession.ProcessingStatus.IN_PROGRESS ->
            SessionStatus("处理中", ChipTone.Neutral)
        status == LectureSession.ProcessingStatus.PARTIAL_AI_FAILED ||
            status == LectureSession.ProcessingStatus.PARTIAL_SUBTITLE_FAILED ->
            SessionStatus("部分完成", ChipTone.Warning)
        // 文件没了要说实话：库里还记着成片路径，用户点进去却什么都播不了
        videoMissing -> SessionStatus("视频丢失", ChipTone.Error)
        session.isComposedVideo -> SessionStatus("已合成", ChipTone.Success)
        status == LectureSession.ProcessingStatus.COMPLETED && session.isVideoGenerated ->
            SessionStatus("待合成", ChipTone.Warning)
        else -> SessionStatus("未处理", ChipTone.Neutral)
    }
}

/**
 * 基础卡片：暖白纸面 + 1dp 细描边 + 20dp 圆角，**不加投影**。
 * 大厂 App 的列表基本都用“描边 + 明度差”分层，投影只留给浮层（对话框/菜单），
 * 否则卡片一多整屏发脏。
 */
@Composable
fun SurfaceCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f),
    contentPadding: Dp = 0.dp,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val clickableModifier = if (onClick != null) {
        modifier.clip(shape).clickable(onClick = onClick)
    } else {
        modifier
    }
    Surface(
        modifier = clickableModifier,
        shape = shape,
        color = containerColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/** 图标底座：柔和圆角方块 + 主题色，用来给标题/状态/功能入口配图。 */
@Composable
fun IconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    tint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    iconSize: Dp = size * 0.5f,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(size / 3.2f)
) {
    Box(
        modifier = modifier
            .size(size)
            .background(container, shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/** 空状态：柔和图标底座 + 标题 + 一句说明 + 可选操作，替代“图标+两行灰字”。 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    action: (@Composable () -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(104.dp)
                    .background(tint.copy(alpha = 0.06f), CircleShape)
            )
            IconBadge(icon = icon, size = 72.dp, container = container, tint = tint, iconSize = 34.dp)
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp
        )
        if (action != null) {
            Spacer(Modifier.height(24.dp))
            action()
        }
    }
}

/**
 * 分段胶囊 Tab：一条软底轨道，选中项是实心主色胶囊，切换有颜色过渡。
 * 替代原来 4 个独立大色块按钮（每个 56dp 高、占满一行，像调试面板）。
 */
@Composable
fun PillTabRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val bg by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.primary
                    else Color.Transparent,
                    animationSpec = tween(220),
                    label = "pillTabBg"
                )
                val fg by animateColorAsState(
                    targetValue = if (selected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    animationSpec = tween(220),
                    label = "pillTabFg"
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(bg)
                        .clickable { onSelect(index) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * 详情页通用顶栏：返回 + 标题 + 右侧动作。
 * 不用 CenterAlignedTopAppBar 的居中标题——左对齐标题更接近
 * iOS / Notion / Linear 的阅读型页面，也让长标题不会被截断得莫名其妙。
 */
@Composable
fun LectureTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {}
) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                Spacer(Modifier.width(12.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            actions()
        }
    }
}

/** 细分割线：颜色比 M3 默认更淡，避免长列表被横线切碎。 */
@Composable
fun HairlineDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    )
}

/** 小统计块：数字在上、说明在下，用于“时长 / 张数 / 条数”这类元信息。 */
@Composable
fun StatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start
) {
    Column(modifier = modifier, horizontalAlignment = horizontalAlignment) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 带图标的设置行（设置页 / 功能入口共用）。
 * trailing 默认什么都不放；传了箭头就自动右对齐。
 */
@Composable
fun SettingRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(icon = icon, size = 40.dp, container = container, tint = tint, iconSize = 20.dp)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

/** 给图片容器用的圆角裁切 + 占位底色。 */
fun Modifier.imageCard(shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(14.dp)): Modifier =
    this.clip(shape)
