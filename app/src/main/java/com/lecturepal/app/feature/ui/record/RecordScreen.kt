package com.lecturepal.app.feature.ui.record

import androidx.camera.view.PreviewView
import com.lecturepal.app.MainActivity
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordScreen(
    onBack: () -> Unit,
    onRecordingComplete: () -> Unit,
    requestPermissions: (callback: (Boolean) -> Unit) -> Unit,
    onVolumeKeyPressed: () -> Unit = {}
) {
    val viewModel: RecordViewModel = hiltViewModel()
    val uiState = viewModel.uiState.collectAsState()
    // 🔴 recordedDuration 不在 Screen 顶层 collect——它每 100ms 更新，顶层订阅会让
    // 整棵树（Scaffold/TopAppBar/相机预览容器）10Hz 重组。订阅下沉到
    // RecordingControlPanel 内部并量化到 1s（见该函数注释）。
    val imageCount = viewModel.imageCount.collectAsState()
    val processingProgress = viewModel.processingProgress.collectAsState()
    val processingStage = viewModel.processingStage.collectAsState()
    val isCapturingPpt = viewModel.isCapturingPpt.collectAsState()
    val lastPptCaptureResult = viewModel.lastPptCaptureResult.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 使用 remember 持有 PreviewView 实例，跨状态变化保持不重建。
    // 🔴 用普通数组而非 mutableStateOf：在 AndroidView 的 factory（composition 期）
    // 写入 Compose 可观察状态会触发"writing to state during composition"。
    val previewViewRef = remember { arrayOf<PreviewView?>(null) }
    val lastRebindAt = remember { arrayOf(0L) }
    val context = LocalContext.current

    // 🔴 录制中按返回键必须先把会话收尾落库。此前全工程 BackHandler = 0 处：
    // 手势/系统返回 → 路由弹出 → RecordViewModel.onCleared → manager.release()，
    // 而 release() 只回收硬件：不 finalize 视频、不写 audioPath/isCompleted/endTime、
    // 不调度 Worker → DB 里留下「未处理 00:00」的幽灵记录，录音文件成为磁盘孤儿，
    // 用户零提示、数据不可逆丢失。这里改为返回键 = 停止录制（停止是幂等的）。
    BackHandler(enabled = uiState.value is RecordViewModel.UiState.Recording) {
        viewModel.stopRecording()
    }

    // 页面退出时释放相机
    // 录制会话的释放由 RecordViewModel.onCleared() → lectureSessionManager.release()
    // 统一负责，这里不再重复（release() 是幂等的）。

    // 音量键拍照。必须用 DisposableEffect 并在 onDispose 里复位回调——
    // 🔴 原先用 LaunchedEffect 设置后从不重置，Activity 会一直持有指向已销毁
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
    // 🔴 不能只看 overlayGranted:权限已授权但悬浮服务没起来时,悬浮窗并不存在。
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

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("录制讲座") }
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize()) {
            when (uiState.value) {
                RecordViewModel.UiState.Idle -> {
                    // 空闲状态：hero 引导 —— 大圆环开始按钮 + 说明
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
                        },
                        modifier = Modifier.padding(padding)
                    )
                }

                // Preparing 和 Recording 共享同一个 CameraPreview 实例
                RecordViewModel.UiState.Preparing,
                RecordViewModel.UiState.Recording -> {
                    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                        // 🔴 取景框必须和预览同尺寸，所以先把预览包进一层同样大小的
                        // Box，引导框再盖在它上面。
                        // 为什么要引导框：用户手持拍笔记本屏幕时最常见的失误是
                        // 「屏幕左右出画」。真机第四轮 9 张抓拍里，**9 张的屏幕左边缘
                        // 都在画面外**，而透视矫正的轮廓法要求四边形闭合，出画就永远
                        // 矫正不了（见 PerspectiveCorrector 里 PAD 的注释）。
                        // 与其在算法里猜出画的边，不如先把画面拍全。
                        Box(
                            modifier = if (uiState.value is RecordViewModel.UiState.Recording) {
                                Modifier.fillMaxWidth().height(280.dp)
                            } else {
                                Modifier.fillMaxSize()
                            }
                        ) {
                            // CameraPreview 始终显示实时画面
                            // 使用 remember 确保 PreviewView 只创建一次，跨状态变化保持
                            AndroidView(
                                factory = { ctx ->
                                    val existing = previewViewRef[0]
                                    val view = existing ?: PreviewView(ctx).apply {
                                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                        scaleType = PreviewView.ScaleType.FILL_CENTER
                                        previewViewRef[0] = this
                                        android.util.Log.d("RecordScreen", "PREVIEW_VIEW_CREATED surfaceProvider=${surfaceProvider}")
                                    }
                                    // 🔴 每次 factory 重走都要通知 ViewModel，不能只在「新建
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
                                    // 🔴 原先每次重组都调用，而录制中 duration 每 100ms 更新一次
                                    // → 每秒向相机发 10 次 rebind。这里加节流，1 秒内最多一次。
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (lastRebindAt[0] == 0L || now - lastRebindAt[0] > 1000L) {
                                        lastRebindAt[0] = now
                                        // 必须把**当前**这个 PreviewView 传下去：旋转/重建后
                                        // manager 里存的还是旧实例，绑过去就是黑屏。
                                        viewModel.rebindPreviewSurface(view)
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            FramingGuide(modifier = Modifier.fillMaxSize())
                        }

                        // 状态覆盖层
                        if (uiState.value is RecordViewModel.UiState.Preparing) {
                            // 准备中：半透明遮罩 + 加载提示
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.35f)),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                CircularProgressIndicator(color = Color.White)
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(
                                    text = "准备相机中...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White
                                )
                            }
                        } else {
                            // Recording：底部控制面板
                            RecordingControlPanel(
                                durationFlow = viewModel.recordedDuration,
                                imageCount = imageCount.value,
                                isCapturingPpt = isCapturingPpt.value,
                                lastCaptureFailed = lastPptCaptureResult.value == PptCaptureResult.FAILED,
                                floatButtonShown = floatButtonShown,
                                onCapture = { viewModel.captureImage() },
                                onStop = { viewModel.stopRecording() }
                            )
                        }
                    }
                }

                is RecordViewModel.UiState.Completed -> {
                    val session = (uiState.value as RecordViewModel.UiState.Completed).session
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // 显示 Worker 处理进度（如果还在处理中）
                        if (processingProgress.value < 100) {
                            CircularProgressIndicator(
                                progress = { processingProgress.value / 100f },
                                modifier = Modifier.size(80.dp)
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                text = processingStage.value.ifEmpty { "正在生成讲座资料..." },
                                fontSize = 18.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                        } else {
                            Text("录制完成", fontSize = 20.sp)
                        }
                        // Completed 后时长不再变化，一次性读取即可，不订阅
                        Text("时长: ${formatDuration(viewModel.recordedDuration.value)}", fontSize = 16.sp)
                        Text("图片: ${imageCount.value}张", fontSize = 16.sp)
                        Spacer(modifier = Modifier.height(16.dp))
                        // 允许立即开始新录制
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            // 用标准 Button 而非 FAB——FAB 是圆形单图标容器，塞文字语义不对、
                            // 宽度无约束，视觉上像补丁；这里和 Home 页按钮风格统一。
                            Button(
                                onClick = onRecordingComplete,
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.width(120.dp)
                            ) {
                                Text("确定")
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.resetToIdle()
                                },
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.width(120.dp)
                            ) {
                                Text("新建录制")
                            }
                        }
                    }
                }

                is RecordViewModel.UiState.Failed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            (uiState.value as RecordViewModel.UiState.Failed).message,
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                        OutlinedButton(
                            onClick = onBack,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.width(120.dp)
                        ) {
                            Text("返回")
                        }
                    }
                }

                RecordViewModel.UiState.PermissionDenied -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "需要麦克风和相机权限",
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            "请在设置中授予权限后重试",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(0.7f),
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        Column(
                            modifier = Modifier.padding(top = 24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Button(
                                onClick = requestRecordingPermissions,
                                shape = RoundedCornerShape(24.dp),
                                modifier = Modifier.width(160.dp)
                            ) {
                                Text("重试")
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
                }
            }
        }
    }
}

/** 空闲 hero：外圈呼吸圆环 + 内实心圆 + 相机图标，下方标题与引导。 */
@Composable
private fun RecordIdleHero(
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "idlePulse")
    val ringAlpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ringAlpha"
    )

    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(contentAlignment = Alignment.Center) {
            // 呼吸圆环
            Box(
                modifier = Modifier
                    .size(152.dp)
                    .border(
                        width = 3.dp,
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = ringAlpha),
                        shape = CircleShape
                    )
            )
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
                    .clickable(onClick = onStart),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Camera,
                    contentDescription = "开始录制",
                    modifier = Modifier.size(44.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
        Text(
            "点击开始录制",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            "录音 + 自动抓拍 PPT，支持悬浮窗停止\n录制结束后离线生成字幕与摘要",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            lineHeight = 22.sp
        )
        Spacer(modifier = Modifier.height(28.dp))
        Button(
            onClick = onStart,
            shape = RoundedCornerShape(24.dp)
        ) {
            Text("开始录制", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/**
 * 取景引导框：一个 16:9 的虚线感边框 + 一行提示，告诉用户「屏幕要整个落在框里」。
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
                    .padding(horizontal = 14.dp)
                    .aspectRatio(16f / 9f)
                    .border(
                        width = 2.dp,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.9f),
                        shape = RoundedCornerShape(12.dp)
                    )
            )
            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                color = Color.Black.copy(alpha = 0.45f),
                shape = RoundedCornerShape(50)
            ) {
                Text(
                    text = "把屏幕放进取景框内 · 四边别出框",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

/** 录制中底部控制面板：计时胶囊（含呼吸红点）+ 抓拍计数胶囊 + 抓拍/停止按钮。 */
@Composable
private fun RecordingControlPanel(
    durationFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    imageCount: Int,
    isCapturingPpt: Boolean,
    lastCaptureFailed: Boolean,
    floatButtonShown: Boolean,
    onCapture: () -> Unit,
    onStop: () -> Unit
) {
    // 订阅下沉 + 量化：源每 100ms 更新，显示精度只有秒，
    // map 到秒级 + distinctUntilChanged，重组从 10Hz 降到 1Hz 且仅限本面板。
    val durationSec by remember(durationFlow) {
        durationFlow.map { it / 1000 }.distinctUntilChanged()
    }.collectAsState(initial = 0L)
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Bottom,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.padding(bottom = 40.dp)
        ) {
            // 计时胶囊：呼吸红点 + 计时
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp)
                ) {
                    LiveRecDot()
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        formatDuration(durationSec * 1000),
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // 抓拍计数 / 状态胶囊
            Surface(
                shape = RoundedCornerShape(50),
                color = if (lastCaptureFailed) MaterialTheme.colorScheme.errorContainer
                        else MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = when {
                        isCapturingPpt -> "拍摄中..."
                        lastCaptureFailed -> "拍照失败，请重试"
                        else -> "已拍 $imageCount 张 PPT"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (lastCaptureFailed) MaterialTheme.colorScheme.onErrorContainer
                            else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(32.dp)
            ) {
                FloatingActionButton(
                    onClick = onCapture,
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary,
                    modifier = Modifier.size(72.dp)
                ) {
                    Icon(
                        Icons.Default.Camera,
                        contentDescription = "抓拍",
                        modifier = Modifier.size(36.dp)
                    )
                }

                // 悬浮按钮【确实在显示】→ 停止入口由 overlay 控制面板提供,
                // Compose 不再显示,保证「替代大按钮」;
                // 悬浮按钮没显示(无权限 / 服务启动失败)→ 保留 Compose
                // 停止按钮作为 fallback,确保录制始终可以停止。
                if (!floatButtonShown) {
                    FloatingActionButton(
                        onClick = onStop,
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = "停止",
                            modifier = Modifier.size(36.dp)
                        )
                    }
                }
            }
        }
    }
}

/** 呼吸红色圆点 —— 录制进行中的可视信号。 */
@Composable
private fun LiveRecDot() {
    val transition = rememberInfiniteTransition(label = "recDot")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "recDotAlpha"
    )
    Box(
        modifier = Modifier
            .size(12.dp)
            .background(
                MaterialTheme.colorScheme.error.copy(alpha = alpha),
                CircleShape
            )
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
