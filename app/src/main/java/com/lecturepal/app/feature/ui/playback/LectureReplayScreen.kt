package com.lecturepal.app.feature.ui.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp

import androidx.hilt.navigation.compose.hiltViewModel

import com.lecturepal.app.feature.ui.playback.LectureReplayViewModel.UiState
import java.io.File

@RequiresApi(Build.VERSION_CODES.Q)
@Composable
fun LectureReplayScreen(viewModel: LectureReplayViewModel = hiltViewModel()) {
    val uiState by viewModel.uiState.collectAsState()
    val progress by viewModel.progress.collectAsState()
    val context = LocalContext.current

    var startMs by remember { mutableStateOf("0") }
    var endMs by remember { mutableStateOf("10000") }
    var outputFileName by remember { mutableStateOf("lecture_composed") }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            VideoPlayer(viewModel)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "讲座回放处理",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                StateDisplay(uiState, progress)

                ActionButtons(
                    viewModel,
                    context,
                    startMs,
                    endMs,
                    outputFileName
                )

                InputFields(
                    startMs = startMs,
                    endMs = endMs,
                    outputFileName = outputFileName,
                    onStartMsChange = { startMs = it },
                    onEndMsChange = { endMs = it },
                    onOutputFileNameChange = { outputFileName = it }
                )
            }
        }
    }
}

@Composable
fun VideoPlayer(viewModel: LectureReplayViewModel) {
    Box(
        modifier = Modifier
            .size(width = 400.dp, height = 225.dp)
            .background(androidx.compose.ui.graphics.Color.Black),
        contentAlignment = Alignment.Center
    ) {
        Text("视频播放区域", color = androidx.compose.ui.graphics.Color.White)
    }
}

@Composable
fun StateDisplay(uiState: UiState, progress: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        when (uiState) {
            is UiState.Idle -> {
                Text("选择功能开始处理", style = MaterialTheme.typography.bodyMedium)
            }
            is UiState.Loading -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(48.dp))
                    Text(uiState.message, modifier = Modifier.padding(top = 8.dp))
                    if (progress > 0f) {
                        Text("进度: ${(progress * 100).toInt()}%", modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            is UiState.Success -> {
                Text(uiState.message, color = androidx.compose.ui.graphics.Color.Green)
            }
            is UiState.Error -> {
                Text(uiState.message, color = androidx.compose.ui.graphics.Color.Red)
            }
        }
    }
}

@Composable
fun ActionButtons(
    viewModel: LectureReplayViewModel,
    context: Context,
    startMs: String,
    endMs: String,
    outputFileName: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = {
                viewModel.currentVideoUri?.let {
                    viewModel.trimAudio(it, startMs.toLongOrNull() ?: 0, endMs.toLongOrNull() ?: 10000)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("音频切片")
        }

        Button(
            onClick = {
                val bitmap = BitmapFactory.decodeResource(context.resources, android.R.drawable.ic_menu_gallery)
                viewModel.correctPerspective(bitmap)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("图片透视矫正")
        }

        Button(
            onClick = {
                viewModel.currentVideoUri?.let {
                    viewModel.generateSubtitle(it)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("生成字幕")
        }

        Button(
            onClick = {
                val videoUris = viewModel.currentVideoUri?.let { listOf(it) } ?: emptyList()
                viewModel.composeVideo(
                    videoUris = videoUris,
                    imageUris = emptyList(),
                    bgMusicUri = null,
                    outputFileName = outputFileName
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("合成视频")
        }

        Button(
            onClick = { viewModel.resetState() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("重置状态")
        }
    }
}

@Composable
fun InputFields(
    startMs: String,
    endMs: String,
    outputFileName: String,
    onStartMsChange: (String) -> Unit,
    onEndMsChange: (String) -> Unit,
    onOutputFileNameChange: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.material3.OutlinedTextField(
            value = startMs,
            onValueChange = onStartMsChange,
            label = { Text("开始时间 (ms)") },
            modifier = Modifier.fillMaxWidth()
        )

        androidx.compose.material3.OutlinedTextField(
            value = endMs,
            onValueChange = onEndMsChange,
            label = { Text("结束时间 (ms)") },
            modifier = Modifier.fillMaxWidth()
        )

        androidx.compose.material3.OutlinedTextField(
            value = outputFileName,
            onValueChange = onOutputFileNameChange,
            label = { Text("输出文件名") },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun getSampleVideoUri(context: Context): Uri {
    return try {
        val sampleVideo = File(context.filesDir, "sample_video.mp4")
        if (!sampleVideo.exists()) {
            context.assets.open("sample_video.mp4").use { input ->
                sampleVideo.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        Uri.fromFile(sampleVideo)
    } catch (e: Exception) {
        android.util.Log.e("LectureReplayScreen", "Failed to create sample video: ${e.message}")
        Uri.parse("android.resource://${context.packageName}/raw/sample")
    }
}