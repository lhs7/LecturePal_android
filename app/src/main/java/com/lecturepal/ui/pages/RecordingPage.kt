package com.lecturepal.ui.pages

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lecturepal.service.CameraCaptureService
import com.lecturepal.service.CameraCaptureService.CameraState as ServiceCameraState
import com.lecturepal.ui.components.CameraPreview
import com.lecturepal.viewmodel.RecordingViewModel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingPage(
    onBack: () -> Unit,
    onRecordingComplete: (String) -> Unit,
    viewModel: RecordingViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val elapsedTime by viewModel.elapsedTime.collectAsState()
    val pptCount by viewModel.pptCount.collectAsState()
    val cameraState by viewModel.cameraState.collectAsState()
    val lastCapturedSlideUri by viewModel.lastCapturedSlideUri.collectAsState()
    val captureErrorCount by viewModel.captureErrorCount.collectAsState()
    val captureErrorMessage by viewModel.captureErrorMessage.collectAsState()
    val isVideoMode by viewModel.isVideoMode.collectAsState()
    val isVideoRecording by viewModel.isVideoRecording.collectAsState()

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var previewView by remember { mutableStateOf<PreviewView?>(null) }

    // 防止重复点击拍照
    var isCapturing by remember { mutableStateOf(false) }

    // 自动重置 isCapturing（超时保护，防止拍照失败后按钮永久禁用）
    LaunchedEffect(isCapturing) {
        if (isCapturing) {
            delay(2000)
            isCapturing = false
        }
    }

    // 拍照失败时立即重置 isCapturing，恢复按钮可点击
    LaunchedEffect(captureErrorCount) {
        if (captureErrorCount > 0) {
            isCapturing = false
        }
    }

    // 拍照失败时显示 Toast 提示
    LaunchedEffect(captureErrorMessage) {
        if (captureErrorMessage != null) {
            android.widget.Toast.makeText(
                context,
                captureErrorMessage,
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    // 拍照成功后的短暂闪光提示
    var showCaptureFlash by remember { mutableStateOf(false) }
    LaunchedEffect(lastCapturedSlideUri) {
        if (lastCapturedSlideUri != null) {
            showCaptureFlash = true
            isCapturing = false
            delay(300)
            showCaptureFlash = false
        }
    }

    // 权限请求：同时申请 CAMERA + RECORD_AUDIO
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val cameraGranted = permissions[Manifest.permission.CAMERA] == true
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
        if (cameraGranted && audioGranted) {
            viewModel.startRecording()
            if (previewView != null) {
                viewModel.initializeCamera(lifecycleOwner, previewView!!)
            }
        }
    }

    // 页面退出时释放相机、取消所有任务
    // 使用 lifecycleOwner.lifecycleScope 确保与 composable 生命周期一致
    DisposableEffect(lifecycleOwner) {
        onDispose {
            viewModel.cleanup()
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text("录制讲座") }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (uiState) {
                RecordingViewModel.UiState.Idle -> {
                    IdleContent(
                        isVideoMode = isVideoMode,
                        onToggleMode = { viewModel.toggleVideoMode() },
                        onStart = {
                            val permissions = mutableListOf(
                                Manifest.permission.CAMERA,
                                Manifest.permission.RECORD_AUDIO
                            )
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            permissionLauncher.launch(permissions.toTypedArray())
                        }
                    )
                }
                RecordingViewModel.UiState.Recording,
                RecordingViewModel.UiState.Paused -> {
                    if (isVideoMode) {
                        RecordingContent(
                            elapsedTime = elapsedTime,
                            pptCount = 0,
                            isPaused = false,
                            cameraState = cameraState,
                            lastCapturedSlideUri = null,
                            showCaptureFlash = false,
                            isVideoMode = true,
                            isVideoRecording = isVideoRecording,
                            onPreviewViewReady = { view ->
                                previewView = view
                                val cameraGranted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                val audioGranted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (cameraGranted && audioGranted) {
                                    viewModel.initializeCamera(lifecycleOwner, view)
                                } else {
                                    val permissions = mutableListOf(
                                        Manifest.permission.CAMERA,
                                        Manifest.permission.RECORD_AUDIO
                                    )
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    permissionLauncher.launch(permissions.toTypedArray())
                                }
                            },
                            onPauseResume = { /* no-op in video mode */ },
                            onCapturePpt = { /* no-op in video mode */ },
                            onStop = { viewModel.stopVideoRecording() }
                        )
                    } else {
                        RecordingContent(
                            elapsedTime = elapsedTime,
                            pptCount = pptCount,
                            isPaused = uiState is RecordingViewModel.UiState.Paused,
                            cameraState = cameraState,
                            lastCapturedSlideUri = lastCapturedSlideUri,
                            showCaptureFlash = showCaptureFlash,
                            isVideoMode = false,
                            isVideoRecording = false,
                            onPreviewViewReady = { view ->
                                previewView = view
                                val cameraGranted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                val audioGranted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (cameraGranted && audioGranted) {
                                    viewModel.initializeCamera(lifecycleOwner, view)
                                } else {
                                    val permissions = mutableListOf(
                                        Manifest.permission.CAMERA,
                                        Manifest.permission.RECORD_AUDIO
                                    )
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    permissionLauncher.launch(permissions.toTypedArray())
                                }
                            },
                            onPauseResume = {
                                if (uiState is RecordingViewModel.UiState.Paused) {
                                    viewModel.resumeRecording()
                                } else {
                                    viewModel.pauseRecording()
                                }
                            },
                            onCapturePpt = {
                                if (!isCapturing) {
                                    isCapturing = true
                                    viewModel.capturePpt()
                                }
                            },
                            onStop = { viewModel.stopRecording() }
                        )
                    }
                }
                RecordingViewModel.UiState.Processing -> {
                    // 处理中：等待录音文件写入完成
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            androidx.compose.material3.CircularProgressIndicator()
                            Spacer(modifier = Modifier.height(16.dp))
                            Text("保存录音文件中...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                RecordingViewModel.UiState.Completed -> {
                    CompletedContent(
                        elapsedTime = elapsedTime,
                        pptCount = pptCount,
                        onContinue = {
                            val sessionId = viewModel.getCurrentSessionId()
                            onRecordingComplete(sessionId)
                        }
                    )
                }
                is RecordingViewModel.UiState.Failed -> {
                    FailedContent(
                        message = (uiState as RecordingViewModel.UiState.Failed).message,
                        onBack = onBack
                    )
                }
            }
        }
    }
}

@Composable
private fun IdleContent(
    isVideoMode: Boolean,
    onToggleMode: () -> Unit,
    onStart: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "准备就绪",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (isVideoMode) "录制讲座视频" else "录制讲座音频 + 拍摄PPT",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(32.dp))

        // 模式切换
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.material3.FilterChip(
                selected = !isVideoMode,
                onClick = { if (isVideoMode) onToggleMode() },
                label = { Text("音频+PPT") }
            )
            androidx.compose.material3.FilterChip(
                selected = isVideoMode,
                onClick = { if (!isVideoMode) onToggleMode() },
                label = { Text("视频录制") }
            )
        }

        Spacer(modifier = Modifier.height(32.dp))

        FilledIconButton(
            onClick = onStart,
            modifier = Modifier.size(80.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = "开始录制",
                modifier = Modifier.size(40.dp),
                tint = Color.White
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (isVideoMode) "开始视频录制" else "开始录制",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RecordingContent(
    elapsedTime: Long,
    pptCount: Int,
    isPaused: Boolean,
    cameraState: ServiceCameraState,
    lastCapturedSlideUri: String?,
    showCaptureFlash: Boolean,
    isVideoMode: Boolean,
    isVideoRecording: Boolean,
    onPreviewViewReady: (PreviewView) -> Unit,
    onPauseResume: () -> Unit,
    onCapturePpt: () -> Unit,
    onStop: () -> Unit
) {
    val pulseColor by animateColorAsState(
        targetValue = if (isPaused) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        label = "pulseColor"
    )

    val isCameraOpened = cameraState == ServiceCameraState.OPENED

    Box(modifier = Modifier.fillMaxSize()) {
        // 相机预览（全屏背景，暂停时保持可见避免重新创建 PreviewView）
        CameraPreview(
            modifier = Modifier.fillMaxSize(),
            onReady = onPreviewViewReady
        )

        // 拍照闪光效果
        if (showCaptureFlash) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.6f))
            )
        }

        // 半透明遮罩 + 控制面板
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f)),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(48.dp))

            // 录制状态指示器
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (!isPaused && isVideoMode) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(Color.Red)
                    )
                    Text(
                        text = if (isVideoRecording) "视频录制中" else "视频待录制",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isVideoRecording) Color.Red else Color.White,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                } else if (!isPaused && !isVideoMode) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(pulseColor)
                    )
                    Text(
                        text = "录音中",
                        style = MaterialTheme.typography.titleMedium,
                        color = pulseColor,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                } else {
                    Text(
                        text = "已暂停",
                        style = MaterialTheme.typography.titleMedium,
                        color = pulseColor
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // 计时器
            Card(
                modifier = Modifier.padding(horizontal = 32.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f)
                ),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text(
                    text = formatDuration(elapsedTime),
                    fontSize = 48.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (!isVideoMode) {
                // PPT数量 + 最近一张缩略图（仅音频模式）
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "已拍摄 PPT: $pptCount 张",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White
                    )
                    if (lastCapturedSlideUri != null) {
                        Spacer(modifier = Modifier.width(12.dp))
                        AsyncImage(
                            model = ImageRequest.Builder(LocalContext.current)
                                .data(lastCapturedSlideUri)
                                .crossfade(true)
                                .build(),
                            contentDescription = "最近拍摄的PPT",
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Crop
                        )
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "拍摄成功",
                            tint = Color.Green.copy(alpha = 0.9f),
                            modifier = Modifier
                                .size(20.dp)
                                .padding(start = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            // 控制按钮
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (!isVideoMode) {
                    // 音频模式：拍摄PPT按钮
                    FilledIconButton(
                        onClick = onCapturePpt,
                        modifier = Modifier.size(80.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.secondary
                        ),
                        enabled = !isPaused && isCameraOpened
                    ) {
                        Icon(
                            Icons.Default.CameraAlt,
                            contentDescription = "拍摄PPT",
                            modifier = Modifier.size(40.dp),
                            tint = Color.White
                        )
                    }
                    Text(
                        text = "拍摄PPT",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.padding(top = 4.dp, bottom = 24.dp)
                    )

                    // 暂停/继续 和 停止按钮
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledIconButton(
                            onClick = onPauseResume,
                            modifier = Modifier.size(64.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary
                            )
                        ) {
                            Icon(
                                imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                contentDescription = if (isPaused) "继续" else "暂停",
                                modifier = Modifier.size(32.dp),
                                tint = Color.White
                            )
                        }
                        FilledIconButton(
                            onClick = onStop,
                            modifier = Modifier.size(64.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                Icons.Default.Stop,
                                contentDescription = "结束记录",
                                modifier = Modifier.size(32.dp),
                                tint = Color.White
                            )
                        }
                    }
                } else {
                    // 视频模式：仅停止按钮
                    FilledIconButton(
                        onClick = onStop,
                        modifier = Modifier.size(80.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        enabled = isVideoRecording
                    ) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = "停止录制",
                            modifier = Modifier.size(40.dp),
                            tint = Color.White
                        )
                    }
                    Text(
                        text = "停止录制",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.9f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(48.dp))
        }
    }
}

@Composable
private fun CompletedContent(
    elapsedTime: Long,
    pptCount: Int,
    onContinue: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "录制完成",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(16.dp))
        Card(
            modifier = Modifier.padding(horizontal = 32.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant
            ),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "录制时长: ${formatDuration(elapsedTime)}",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "拍摄 PPT: $pptCount 张",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
        Spacer(modifier = Modifier.height(32.dp))
        FilledIconButton(
            onClick = onContinue,
            modifier = Modifier.size(72.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = "继续",
                modifier = Modifier.size(36.dp),
                tint = Color.White
            )
        }
        Text(
            text = "进入处理",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun FailedContent(
    message: String,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "录制失败",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.error
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))
        FilledIconButton(
            onClick = onBack,
            modifier = Modifier.size(64.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Icon(
                Icons.Default.Stop,
                contentDescription = "返回",
                modifier = Modifier.size(32.dp),
                tint = Color.White
            )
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