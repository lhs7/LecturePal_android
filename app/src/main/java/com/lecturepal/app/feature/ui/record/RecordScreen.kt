package com.lecturepal.app.feature.ui.record

import androidx.camera.view.PreviewView
import com.lecturepal.app.MainActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel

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
    val duration = viewModel.recordedDuration.collectAsState()
    val imageCount = viewModel.imageCount.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    val context = LocalContext.current

    androidx.compose.runtime.LaunchedEffect(Unit) {
        val activity = context as MainActivity
        activity.setVolumeKeyCallback {
            if (viewModel.uiState.value is RecordViewModel.UiState.Recording) {
                viewModel.captureImage()
            }
        }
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
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("点击开始录制", fontSize = 20.sp)
                        FloatingActionButton(onClick = {
                            requestPermissions { granted ->
                                if (granted) {
                                    viewModel.startRecording()
                                } else {
                                    viewModel.onPermissionsDenied()
                                }
                            }
                        }) {
                            Icon(Icons.Default.Camera, contentDescription = "开始")
                        }
                    }
                }
                RecordViewModel.UiState.Recording, RecordViewModel.UiState.CameraReady -> {
                    Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                        CameraPreview(
                            modifier = Modifier.fillMaxWidth().height(280.dp),
                            onPreviewViewReady = { view ->
                                previewView = view
                                viewModel.initializeCamera(lifecycleOwner, view)
                            }
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxSize(),
                            verticalArrangement = Arrangement.Bottom,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                                modifier = Modifier.padding(bottom = 32.dp)
                            ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface.copy(0.8f),
                                modifier = Modifier.padding(16.dp)
                            ) {
                                Text(
                                    formatDuration(duration.value),
                                    fontSize = 36.sp,
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }

                            Text(
                                "已抓拍 ${imageCount.value} 张",
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(0.9f),
                                modifier = Modifier.padding(bottom = 16.dp)
                            )

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(32.dp)
                            ) {
                                FloatingActionButton(
                                    onClick = { viewModel.captureImage() },
                                    containerColor = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(72.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Camera,
                                        contentDescription = "抓拍",
                                        modifier = Modifier.size(36.dp)
                                    )
                                }

                                FloatingActionButton(
                                    onClick = { viewModel.stopRecording() },
                                    containerColor = MaterialTheme.colorScheme.error,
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
                RecordViewModel.UiState.Processing -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Text("处理中...", fontSize = 18.sp)
                    }
                }
                is RecordViewModel.UiState.Completed -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("录制完成", fontSize = 20.sp)
                        Text("时长: ${formatDuration(duration.value)}", fontSize = 16.sp)
                        Text("图片: ${imageCount.value}张", fontSize = 16.sp)
                        FloatingActionButton(onClick = onRecordingComplete) {
                            Text("确定")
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
                        FloatingActionButton(onClick = onBack) {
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
                            FloatingActionButton(onClick = {
                                requestPermissions { granted ->
                                    if (granted) {
                                        viewModel.startRecording()
                                    } else {
                                        viewModel.onPermissionsDenied()
                                    }
                                }
                            }) {
                                Text("重试")
                            }
                            FloatingActionButton(onClick = onBack) {
                                Text("返回")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    onPreviewViewReady: (PreviewView) -> Unit
) {
    val context = LocalContext.current

    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                onPreviewViewReady(this)
            }
        },
        modifier = modifier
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