package com.lecturepal.app.feature.ui.record

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Widgets
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.app.MainActivity
import com.lecturepal.app.feature.ui.components.ChipTone
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.SettingRow
import com.lecturepal.app.feature.ui.components.StatTile
import com.lecturepal.app.feature.ui.components.StatusChip
import com.lecturepal.app.feature.ui.components.SurfaceCard
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 录制页。
 *
 * 视觉精修（软著说明书截图用）：
 * - 空闲态从「圆环 + 两行字 + 按钮」升级为功能预告卡：三个能力各一行图标 + 标题 + 说明，
 *   让第一次打开的用户在点录制前就知道这个 App 会做录音、抓拍和悬浮控制。
 * - 录制态把相机预览收进 28dp 圆角卡片，计时 / 抓拍计数 / 抓拍键 / 结束键重排为
 *   一条完整的相机式控制区；结束按钮在悬浮按钮可用时收起（保留原有 fallback 逻辑）。
 * - 完成态用成功徽标 + 两个统计块 + 处理进度卡，替代原来居中堆文字。
 *
 * 相机绑定、悬浮窗 fallback、音量键回调、BackHandler 停止录制这些行为逻辑
 * 一律保持原样，本次只动视觉层。
 */

@Composable
fun RecordScreen(
    onBack: () -> Unit,
    onRecordingComplete: () -> Unit,
    requestPermissions: (callback: (Boolean) -> Unit) -> Unit,
    onVolumeKeyPressed: () -> Unit = {}
) {
    val viewModel: RecordViewModel = hiltViewModel()
    val uiState = viewModel.uiState.collectAsState()
    // recordedDuration 不在 Screen 顶层 collect——它每 100ms 更新，顶层订阅会让
    // 整棵树（Scaffold/TopAppBar/相机预览容器）10Hz 重组。订阅下沉到
    // RecordingControlPanel 内部并量化到 1s（见该函数注释）。
    val imageCount = viewModel.imageCount.collectAsState()
    val processingProgress = viewModel.processingProgress.collectAsState()
    val processingStage = viewModel.processingStage.collectAsState()
    val isCapturingPpt = viewModel.isCapturingPpt.collectAsState()
    val lastPptCaptureResult = viewModel.lastPptCaptureResult.collectAsState()
    val recordingWarning = viewModel.recordingWarning.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 使用 remember 持有 PreviewView 实例，跨状态变化保持不重建。
    // 用普通数组而非 mutableStateOf：在 AndroidView 的 factory（composition 期）
    // 写入 Compose 可观察状态会触发"writing to state during composition"。
    val previewViewRef = remember { arrayOf<PreviewView?>(null) }
    val lastRebindAt = remember { arrayOf(0L) }
    val context = LocalContext.current

    // 录制中按返回键必须先把会话收尾落库。旧实现全工程 BackHandler = 0 处：
    // 手势/系统返回 → 路由弹出 → RecordViewModel.onCleared → manager.release()，
    // 而 release() 只回收硬件：不 finalize 视频、不写 audioPath/isCompleted/endTime、
    // 不调度 Worker → DB 里留下「未处理 00:00」的幽灵记录，录音文件成为磁盘孤儿，
    // 用户零提示、数据不可逆丢失。这里改为返回键 = 停止录制（停止是幂等的）。
    BackHandler(enabled = uiState.value is RecordViewModel.UiState.Recording) {
        viewModel.stopRecording()
    }

    // 音量键拍照。必须用 DisposableEffect 并在 onDispose 里复位回调——
    // 原实现用 LaunchedEffect 设置后从不重置，Activity 会一直持有指向已销毁
    // ViewModel 的闭包，且从录制页返回后音量键仍会调用旧回调。
    DisposableEffect(Unit) {
        val activity = context as? MainActivity
        activity?.setVolumeKeyCallback {
            if (viewModel.uiState.value is RecordViewModel.UiState.Recording) {
                viewModel.captureImage()
            }
        }
        onDispose {
            // 传 null 而非空 lambda —— 空 lambda 仍会让 Activity 消费音量键，
            // 离开录制页后音量键就再也调不动系统音量了。
            activity?.setVolumeKeyCallback(null)
        }
    }

    // 权限请求统一处理
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
        if (cameraGranted && audioGranted) {
            android.util.Log.d("RecordScreen", "CAMERA_PERMISSION_GRANTED")
            viewModel.startRecording()
        } else {
            android.util.Log.e("RecordScreen", "CAMERA_PERMISSION_DENIED")
            viewModel.onPermissionsDenied()
        }
    }

    // 相机/麦克风/通知权限请求(供「开始录制」与悬浮窗授权返回后复用)
    val requestRecordingPermissions: () -> Unit = {
        val permissions = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(permissions.toTypedArray())
    }

    // 悬浮窗(overlay)权限是【特殊权限】,无法用普通运行时对话框申请,
    // 必须跳转系统「显示在其他应用上层」设置页由用户手动开启。
    // 未授权时:不启动悬浮按钮服务,但保留 Compose 停止按钮作为 fallback,
    // 确保录制始终可以停止(只是切后台后无法用悬浮窗停止)。
    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    // 悬浮「停止」小按钮是否【真的显示出来了】(服务 addView 成功后才置位)。
    // 不能只看 overlayGranted:权限已授权但悬浮服务没起来时,悬浮窗并不存在。
    // 之前就因此出现「既没有悬浮窗、Compose 停止按钮又被隐藏」的死局,
    // 录制中完全无法停止。只有确认悬浮按钮在屏上,才允许收起兜底按钮。
    val floatButtonShown by com.lecturepal.app.data.service.OverlayState.floatButtonShown.collectAsState()

    val overlayPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) {
        overlayGranted = Settings.canDrawOverlays(context)
        // 无论是否授权都继续:授权 → 悬浮窗可用;拒绝 → Compose fallback 停止按钮
        requestRecordingPermissions()
    }

    val state = uiState.value

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LectureTopBar(
                title = "录制讲座",
                onBack = {
                    // 录制中从顶栏返回 = 停止录制（与系统返回键同一语义），
                    // 否则会绕过 BackHandler 直接弹出路由，留下幽灵会话。
                    if (state is RecordViewModel.UiState.Recording) viewModel.stopRecording()
                    else onBack()
                }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when (state) {
                RecordViewModel.UiState.Idle -> {
                    RecordIdleHero(
                        onStart = {
                            if (!overlayGranted) {
                                // 先引导授予悬浮窗权限,授权后再请求录音/相机权限
                                overlayPermissionLauncher.launch(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                )
                            } else {
                                requestRecordingPermissions()
                            }
                        }
                    )
                }

                // Preparing 和 Recording 共享同一个 CameraPreview 实例
                RecordViewModel.UiState.Preparing,
                RecordViewModel.UiState.Recording -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        // 取景框必须和预览同尺寸，所以先把预览包进一层同样大小的
                        // Box，引导框再盖在它上面。
                        // 需要引导框的原因：用户手持拍笔记本屏幕时最常见的失误是
                        // 「屏幕左右出画」。实机第四轮 9 张抓拍里，9 张的屏幕左边缘
                        // 都在画面外，而透视矫正的轮廓法要求四边形闭合，出画就永远
                        // 矫正不了（见 PerspectiveCorrector 里 PAD 的注释）。
                        // 与其在算法里猜出画的边，不如先把画面拍全。
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(28.dp))
                                .then(
                                    if (state is RecordViewModel.UiState.Recording) {
                                        Modifier.height(300.dp)
                                    } else {
                                        Modifier.weight(1f)
                                    }
                                )
                                .background(Color.Black)
                        ) {
                            AndroidView(
                                factory = { ctx ->
                                    val existing = previewViewRef[0]
                                    val view = existing ?: PreviewView(ctx).apply {
                                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                        scaleType = PreviewView.ScaleType.FILL_CENTER
                                        previewViewRef[0] = this
                                    }
                                    // 每次 factory 重走都要通知 ViewModel，不能只在「新建
                                    // PreviewView」时调：从 Completed 点「新建录制」回到 Idle 后
                                    // AndroidView 重进组合，factory 命中缓存直接返回旧 PreviewView
                                    // → 跳过 initializeCamera，而相机已被 releaseCamera() 释放
                                    // → 一直卡在「准备相机中」，只能退出页面重进。
                                    // 幂等性由 initializeCamera 内部守卫保证：manager 在 IDLE 才真的
                                    // 启动会话，否则只把预览重绑到当前实例。
                                    viewModel.initializeCamera(lifecycleOwner, view)
                                    view
                                },
                                update = { view ->
                                    // Compose 重建时重新绑定 SurfaceProvider。
                                    // 原实现每次重组都调用，而录制中 duration 每 100ms 更新一次
                                    // → 每秒向相机发 10 次 rebind。这里加节流，1 秒内最多一次。
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (lastRebindAt[0] == 0L || now - lastRebindAt[0] > 1000L) {
                                        lastRebindAt[0] = now
                                        // 必须把当前这个 PreviewView 传下去：旋转/重建后
                                        // manager 里存的还是旧实例，绑过去就是黑屏。
                                        viewModel.rebindPreviewSurface(view)
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            FramingGuide(modifier = Modifier.fillMaxSize())

                            if (state is RecordViewModel.UiState.Recording) {
                                // 预览卡左上角的实时状态：呼吸红点 + 已拍张数
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(12.dp)
                                        .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LiveRecDot()
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "REC · 已拍 ${imageCount.value} 张",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White
                                    )
                                }
                            }

                            if (state is RecordViewModel.UiState.Preparing) {
                                // 准备中：盖在预览上的半透明遮罩 + 加载提示
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.35f)),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    CircularProgressIndicator(color = Color.White)
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        text = "准备相机中...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        // 录制中：预览下方的控制区
                        if (state is RecordViewModel.UiState.Recording) {
                            RecordingControlPanel(
                                durationFlow = viewModel.recordedDuration,
                                imageCount = imageCount.value,
                                isCapturingPpt = isCapturingPpt.value,
                                lastCaptureFailed = lastPptCaptureResult.value == PptCaptureResult.FAILED,
                                warning = recordingWarning.value,
                                floatButtonShown = floatButtonShown,
                                onCapture = { viewModel.captureImage() },
                                onStop = { viewModel.stopRecording() }
                            )
                        }
                    }
                }

                is RecordViewModel.UiState.Completed -> {
                    val session = (state as RecordViewModel.UiState.Completed).session
                    RecordCompleted(
                        durationMs = session.durationMs,
                        imageCount = imageCount.value,
                        processingProgress = processingProgress.value,
                        processingStage = processingStage.value,
                        onConfirm = onRecordingComplete,
                        onNewRecording = { viewModel.resetToIdle() }
                    )
                }

                is RecordViewModel.UiState.Failed -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        EmptyState(
                            icon = Icons.Default.Camera,
                            title = "录制没有开始成功",
                            description = (state as RecordViewModel.UiState.Failed).message,
                            tint = MaterialTheme.colorScheme.error,
                            container = MaterialTheme.colorScheme.errorContainer,
                            action = {
                                OutlinedButton(
                                    onClick = onBack,
                                    shape = RoundedCornerShape(24.dp),
                                    modifier = Modifier.width(140.dp)
                                ) {
                                    Text("返回")
                                }
                            }
                        )
                    }
                }

                RecordViewModel.UiState.PermissionDenied -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        EmptyState(
                            icon = Icons.Default.Mic,
                            title = "需要麦克风和相机权限",
                            description = "录音需要麦克风，自动抓拍 PPT 需要相机。\n请在设置中授予权限后重试。",
                            tint = MaterialTheme.colorScheme.error,
                            container = MaterialTheme.colorScheme.errorContainer,
                            action = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Button(
                                        onClick = requestRecordingPermissions,
                                        shape = RoundedCornerShape(24.dp),
                                        modifier = Modifier.width(160.dp)
                                    ) {
                                        Text("重新授权")
                                    }
                                    OutlinedButton(
                                        onClick = onBack,
                                        shape = RoundedCornerShape(24.dp),
                                        modifier = Modifier.width(160.dp)
                                    ) {
                                        Text("返回")
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * 空闲态：呼吸圆环 + 大标题 + 三张能力卡。
 * 这三行不是装饰——它们分别对应录制时真正会发生的三件事（离线转写、定时抓拍、
 * 悬浮控制），第一次用的人不用先去设置页猜功能。
 */
@Composable
private fun RecordIdleHero(onStart: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "idlePulse")
    val ringAlpha by transition.animateFloat(
        initialValue = 0.2f,
        targetValue = 0.55f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringAlpha"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .size(168.dp)
                    .border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = ringAlpha),
                        shape = CircleShape
                    )
            )
            Box(
                modifier = Modifier
                    .size(124.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Mic,
                    contentDescription = null,
                    modifier = Modifier.size(46.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        Text(
            "开始一节新的讲座",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "录音、抓拍 PPT、生成字幕与摘要，一次完成",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(28.dp))
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                SettingRow(
                    icon = Icons.Default.Mic,
                    title = "录音转写",
                    subtitle = "离线语音识别，自动生成字幕与摘要",
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
                SettingRow(
                    icon = Icons.Default.Slideshow,
                    title = "自动抓拍 PPT",
                    subtitle = "定时拍照并矫正透视，导出带字幕的成片",
                    container = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
                SettingRow(
                    icon = Icons.Default.Widgets,
                    title = "悬浮控制",
                    subtitle = "切到其他应用时，也能用悬浮按钮结束录制",
                    container = MaterialTheme.colorScheme.tertiaryContainer,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }

        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onStart,
            modifier = Modifier.fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(18.dp)
        ) {
            Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                "开始录制",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/**
 * 取景引导框：一个 16:9 的边框 + 一行提示，告诉用户「屏幕要整个落在框里」。
 *
 * 抓拍流本身就是 16:9，所以框的比例和最终产物一致——用户把屏幕对齐这个框，
 * 拍出来的每一张也就刚好是屏幕的构图，透视矫正才有四边形可找。
 *
 * 颜色一律走 `MaterialTheme.colorScheme`（见 CLAUDE.md「不要硬编码新的 hex」）。
 */
@Composable
private fun FramingGuide(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .aspectRatio(16f / 9f)
                    .border(
                        width = 1.5.dp,
                        color = Color.White.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(10.dp)
                    )
            )
            Spacer(Modifier.height(10.dp))
            Surface(
                color = Color.Black.copy(alpha = 0.45f),
                shape = CircleShape
            ) {
                Text(
                    text = "把屏幕放进取景框内 · 四边别出框",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

/**
 * 录制中控制区：计时 / 状态 / 抓拍 / 结束。
 *
 * 计时订阅下沉并量化到秒：源每 100ms 更新，显示精度只有秒，
 * map 到秒级 + distinctUntilChanged，重组从 10Hz 降到 1Hz 且仅限本面板。
 */
@Composable
private fun RecordingControlPanel(
    durationFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    imageCount: Int,
    isCapturingPpt: Boolean,
    lastCaptureFailed: Boolean,
    warning: String?,
    floatButtonShown: Boolean,
    onCapture: () -> Unit,
    onStop: () -> Unit
) {
    val durationSec by remember(durationFlow) {
        durationFlow.map { it / 1000 }.distinctUntilChanged()
    }.collectAsState(initial = 0L)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 计时 + 抓拍状态
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LiveRecDot()
                Spacer(Modifier.width(10.dp))
                Text(
                    text = formatDuration(durationSec * 1000),
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.5.sp,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        StatusChip(
            text = when {
                isCapturingPpt -> "正在拍摄 PPT…"
                lastCaptureFailed -> "拍照失败，请重试"
                else -> "已拍 $imageCount 张 PPT"
            },
            tone = when {
                lastCaptureFailed -> ChipTone.Error
                isCapturingPpt -> ChipTone.Primary
                else -> ChipTone.Success
            }
        )

        // 降级提示（例如视频未启动，本次只有音频）。必须留在录制页上，
        // 否则用户要等录完进详情页才发现没有画面。
        if (warning != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = warning,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }

        // 上下各留一个等权重的弹性空隙，让「抓拍键」落在剩余空间的正中。
        // 旧实现只在抓拍键上方放了一个 weight(1f)：预览卡固定 300dp 后，
        // 控制区剩余空间全堆在计时与快门之间，实机看是一大块空洞，
        // 而底部的停止提示被压到导航栏边缘。
        Spacer(Modifier.weight(1f))

        // 抓拍键：外圈描边 + 内圈实心，相机快门的通用造型
        Box(
            modifier = Modifier
                .size(88.dp)
                .border(3.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.9f), CircleShape)
                .padding(7.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondary)
                .clickable(onClick = onCapture),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Default.Camera,
                contentDescription = "抓拍",
                tint = MaterialTheme.colorScheme.onSecondary,
                modifier = Modifier.size(32.dp)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "抓拍 PPT · 也可按音量键",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.weight(1f))

        // 悬浮按钮【确实在显示】→ 停止入口由 overlay 控制面板提供,
        // Compose 不再显示,保证「替代大按钮」;
        // 悬浮按钮没显示(无权限 / 服务启动失败)→ 保留 Compose
        // 停止按钮作为 fallback,确保录制始终可以停止。
        if (!floatButtonShown) {
            Button(
                onClick = onStop,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("结束录制", style = MaterialTheme.typography.labelLarge)
            }
        } else {
            Text(
                "用屏幕上的悬浮按钮结束录制",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 完成态：成功徽标 + 两个统计块 + 后台处理进度。 */
@Composable
private fun RecordCompleted(
    durationMs: Long,
    imageCount: Int,
    processingProgress: Int,
    processingStage: String,
    onConfirm: () -> Unit,
    onNewRecording: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        IconBadge(
            icon = Icons.Default.Check,
            size = 84.dp,
            container = MaterialTheme.colorScheme.tertiaryContainer,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            iconSize = 40.dp
        )
        Spacer(Modifier.height(20.dp))
        Text(
            "录制完成",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "已保存到讲座列表",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))
        SurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                StatTile(
                    value = formatDuration(durationMs),
                    label = "时长",
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                )
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(36.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                StatTile(
                    value = "$imageCount 张",
                    label = "PPT 抓拍",
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                )
            }
        }

        if (processingProgress < 100) {
            Spacer(Modifier.height(16.dp))
            SurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                borderColor = MaterialTheme.colorScheme.primaryContainer
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = processingStage.ifEmpty { "正在生成讲座资料…" },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { (processingProgress.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.15f)
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(
                onClick = onNewRecording,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f).height(50.dp)
            ) {
                Text("新建录制")
            }
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.weight(1f).height(50.dp)
            ) {
                Text("查看讲座")
            }
        }
    }
}

/** 呼吸红色圆点 —— 录制进行中的可视信号。 */
@Composable
private fun LiveRecDot() {
    val transition = rememberInfiniteTransition(label = "recDot")
    val alpha by transition.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "recDotAlpha"
    )
    Box(
        modifier = Modifier
            .size(10.dp)
            .background(MaterialTheme.colorScheme.error.copy(alpha = alpha), CircleShape)
    )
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
