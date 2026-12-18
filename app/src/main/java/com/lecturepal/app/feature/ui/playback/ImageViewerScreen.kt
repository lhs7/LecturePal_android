package com.lecturepal.app.feature.ui.playback

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size as CoilSize
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.domain.model.CaptureImage
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.launch

/**
 * 抓拍图片全屏查看器。
 *
 * 交互对齐主流相册（Google Photos / 微信 / 系统图库）：
 * - 左右滑动切换上一张 / 下一张（[HorizontalPager]）
 * - 双指缩放 1x~5x、放大后单指拖动，图片不会被拖出可视区
 * - 双击放大到 2.5x（以点击点为锚点）/ 再双击还原
 * - 点按空白处隐藏 / 显示顶部信息条
 *
 * 🔴 为什么不直接 `AsyncImage` + `clickable` 就完事：详情页的缩略图网格是
 * `ContentScale.Crop` 的 16:9 卡片，PPT 截图被裁掉左右或上下；缩放要看
 * 小字必须拿原图。这里 Coil 请求 [Size.ORIGINAL]（不降采样），配合
 * `ContentScale.Fit` 完整显示整张图。
 */
@Composable
fun ImageViewerScreen(
    lectureId: String,
    initialIndex: Int,
    onBack: () -> Unit
) {
    val viewModel: ImageViewerViewModel = hiltViewModel()
    val images by viewModel.images.collectAsState()

    LaunchedEffect(lectureId) { viewModel.load(lectureId) }

    val list = images
    if (list == null) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }
    if (list.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize().background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("没有抓拍图片", color = Color.White, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onBack) { Text("返回") }
            }
        }
        return
    }

    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, list.lastIndex)
    ) { list.size }

    // 是否看原图。矫正不可靠（真机实测大量误检），给用户一个显式对照入口。
    var showOriginal by rememberSaveable { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }

    val current = list[pagerState.currentPage.coerceIn(0, list.lastIndex)]
    val hasCorrected = current.correctionMode == PerspectiveCorrector.MODE_CORRECTED &&
        !current.correctedImagePath.isNullOrEmpty()

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            key = { list[it].captureId }
        ) { page ->
            val image = list[page]
            ZoomableImagePage(
                path = viewerImagePath(image, showOriginal),
                contentDescription = "抓拍图片 ${page + 1}",
                active = page == pagerState.currentPage,
                onTap = { chromeVisible = !chromeVisible }
            )
        }

        AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "第 ${pagerState.currentPage + 1} / ${list.size} 张",
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${viewerTimeLabel(current.audioTimestampUs / 1000)} · ${correctionLabel(current, showOriginal)}",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (hasCorrected) {
                        TextButton(onClick = { showOriginal = !showOriginal }) {
                            Text(
                                text = if (showOriginal) "看矫正图" else "看原图",
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160))
        ) {
            Text(
                text = "左右滑动切换 · 双指缩放 · 双击放大",
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))
                        )
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            )
        }
    }
}

/** 卡片上展示的图与查看器保持同一口径：只有真正矫正成功的才用矫正图。 */
private fun viewerImagePath(image: CaptureImage, showOriginal: Boolean): String {
    val corrected = image.correctedImagePath
    val useCorrected = !showOriginal &&
        image.correctionMode == PerspectiveCorrector.MODE_CORRECTED &&
        !corrected.isNullOrEmpty()
    return if (useCorrected) corrected!! else image.imagePath
}

private fun correctionLabel(image: CaptureImage, showOriginal: Boolean): String {
    val correctedShown = !showOriginal &&
        image.correctionMode == PerspectiveCorrector.MODE_CORRECTED &&
        !image.correctedImagePath.isNullOrEmpty()
    return when {
        correctedShown -> "已矫正"
        image.correctionMode == PerspectiveCorrector.MODE_FALLBACK_DETECTION_FAILED -> "未检测到屏幕 · 原图"
        image.correctionMode == PerspectiveCorrector.MODE_FALLBACK_LOW_CONFIDENCE -> "置信度不足 · 原图"
        else -> "原图"
    }
}

/**
 * 单页可缩放图片。
 *
 * 手势分两个 `pointerInput`：
 * - 变换（缩放 / 拖动）用 [awaitEachGesture] 手写循环，而**不是**
 *   `detectTransformGestures`：后者会吞掉所有事件，[HorizontalPager]
 *   再也收不到横向拖动，导致「放大后只能停在当前张」。
 *   这里只在「两指」或「已放大」时消费事件；缩放到边缘时放行给 Pager。
 * - 点按 / 双击用 [detectTapGestures]，它只消费 down/up，不影响拖动。
 */
@Composable
fun ZoomableImagePage(
    path: String,
    contentDescription: String,
    active: Boolean,
    onTap: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var imageSize by remember { mutableStateOf(Size.Zero) }

    // 手势直接改可变状态（pointerInput 的受限协程作用域里不能调 Animatable 的
    // suspend 方法）；双击动画用 animate() 在 scope 里跑。
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    // 🔴 解码失败时 Coil 什么都不画，页面只有黑底 —— 与用户报的「点开图片
    // 黑屏」完全不可区分。失败必须落到一个看得见的状态上，并给一条重试的路。
    var loadFailed by remember(path) { mutableStateOf(false) }
    var attempt by remember(path) { mutableIntStateOf(0) }

    // 切走时复位：否则放大状态会跟着 Pager 的复用带到别的图上。
    LaunchedEffect(active) {
        if (!active) {
            scale = 1f
            offset = Offset.Zero
        }
    }
    LaunchedEffect(path) {
        scale = 1f
        offset = Offset.Zero
        imageSize = Size.Zero
    }
    // 重试：只清尺寸，**不清 loadFailed** —— 失败提示留到 onSuccess 再撤，
    // 否则重试瞬间屏幕会闪回一次纯黑（正是这个 bug 的观感）。
    LaunchedEffect(path, attempt) {
        imageSize = Size.Zero
    }

    val fitted = remember(imageSize, viewport) { fitInside(imageSize, viewport) }

    fun maxOffsetAt(s: Float): Offset = Offset(
        max(0f, (fitted.width * s - viewport.width) / 2f),
        max(0f, (fitted.height * s - viewport.height) / 2f)
    )

    fun clampOffset(candidate: Offset, s: Float): Offset {
        val limit = maxOffsetAt(s)
        return Offset(
            candidate.x.coerceIn(-limit.x, limit.x),
            candidate.y.coerceIn(-limit.y, limit.y)
        )
    }

    val context = LocalContext.current
    // 重试时换一份请求：`attempt > 0` 关掉内存缓存，请求对象随之不等，
    // AsyncImage 才会真的重新读盘（Coil 不缓存失败结果，重读是安全的）。
    val request = remember(path, attempt) {
        ImageRequest.Builder(context)
            .data(File(path))
            // 原图解码（2256x4000 约 36MB/张）。Pager 同时只留当前页 +
            // 相邻页，配合 Coil 内存缓存不会同时解码十几张。
            .size(CoilSize.ORIGINAL)
            .crossfade(false)
            .memoryCachePolicy(
                if (attempt == 0) CachePolicy.ENABLED else CachePolicy.DISABLED
            )
            .build()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = it }
            .pointerInput(fitted, viewport) {
                // 只看视口：图片还没解码完（fitted=Zero）时 maxOffset 为 0，
                // clampOffset 自然把 offset 钉在 0，缩放照样可用。
                if (viewport == IntSize.Zero) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        val s0 = scale
                        val zoomed = s0 > 1.01f

                        if (pressedCount > 1 || zoomed) {
                            val s1 = (s0 * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val centroid = event.calculateCentroid(useCurrent = true) - center
                            var next = centroid - (centroid - offset) * (s1 / s0) + panChange
                            if (s1 <= 1f) next = Offset.Zero
                            next = clampOffset(next, s1)

                            // 放大状态下单指横向滑到边界：让 Pager 接管翻页，
                            // 否则用户必须先双击缩回 1x 才能翻到下一张。
                            val limit = maxOffsetAt(s0)
                            val horizontal = abs(panChange.x) > abs(panChange.y) &&
                                abs(panChange.x) > 2f
                            val atLeftEdge = offset.x <= -limit.x + 0.5f
                            val atRightEdge = offset.x >= limit.x - 0.5f
                            val handOverToPager = pressedCount == 1 && horizontal &&
                                ((atLeftEdge && panChange.x > 0f) ||
                                    (atRightEdge && panChange.x < 0f))

                            if (!handOverToPager) {
                                scale = s1
                                offset = next
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(viewport, fitted) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { position ->
                        if (viewport == IntSize.Zero) return@detectTapGestures
                        scope.launch {
                            val startScale = scale
                            val startOffset = offset
                            val targetScale: Float
                            val targetOffset: Offset
                            if (startScale > 1.05f) {
                                targetScale = 1f
                                targetOffset = Offset.Zero
                            } else {
                                targetScale = DOUBLE_TAP_SCALE
                                val center = Offset(viewport.width / 2f, viewport.height / 2f)
                                val focal = position - center
                                // 以点击点为锚：放大后该点仍停在手指下方
                                targetOffset = clampOffset(focal * (1f - targetScale), targetScale)
                            }
                            animate(0f, 1f, animationSpec = tween(220)) { value, _ ->
                                scale = androidx.compose.ui.util.lerp(startScale, targetScale, value)
                                offset = Offset(
                                    androidx.compose.ui.util.lerp(startOffset.x, targetOffset.x, value),
                                    androidx.compose.ui.util.lerp(startOffset.y, targetOffset.y, value)
                                )
                            }
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                // 缩放比例进无障碍描述：读屏用户能知道当前放大到多少；
                // 同时给仪器测试一个确定的断言点（像素比对在真机抓帧不稳）。
                .semantics { stateDescription = "缩放 ${(scale * 100).toInt()}%" }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            onSuccess = { result ->
                loadFailed = false
                // drawable 是「按请求尺寸解码后的位图」，请求的是 ORIGINAL，
                // 所以这里就是原图宽高，用来算 Fit 后的显示尺寸。
                imageSize = Size(
                    result.result.drawable.intrinsicWidth.toFloat(),
                    result.result.drawable.intrinsicHeight.toFloat()
                )
            },
            onError = { result ->
                loadFailed = true
                // 失败原因只进 E 级日志：vivo 只持久化 E 级，I/D 级在真机上看不到。
                Log.e(TAG, "抓拍图加载失败: $path", result.result.throwable)
            }
        )

        // 失败态盖在图上：Coil 失败时什么都没画，这里必须给用户一个可读的解释，
        // 否则「打不开」看起来就是「黑屏」。重试走 attempt++（换请求重读）。
        if (loadFailed) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Outlined.BrokenImage,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.55f),
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "图片加载失败",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "文件可能已被删除或损坏",
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { attempt++ }) {
                    Text("重试", color = Color.White)
                }
            }
        }
    }
}

private const val TAG = "LecturePal_ImageViewer"
private const val MIN_SCALE = 1f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f

/** 抓拍时刻（mm:ss，超过一小时用 h:mm:ss）。 */
private fun viewerTimeLabel(milliseconds: Long): String {
    val seconds = (milliseconds / 1000).toInt()
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format("%02d:%02d", minutes, secs)
    }
}

/** 计算 [ContentScale.Fit] 下图片在视口里的实际显示尺寸（未缩放）。 */
private fun fitInside(image: Size, viewport: IntSize): Size {
    if (image.width <= 0f || image.height <= 0f ||
        viewport.width <= 0 || viewport.height <= 0
    ) {
        return Size.Zero
    }
    val factor = min(viewport.width / image.width, viewport.height / image.height)
    return Size(image.width * factor, image.height * factor)
}
