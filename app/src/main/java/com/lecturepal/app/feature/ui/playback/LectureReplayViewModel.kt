package com.lecturepal.app.feature.ui.playback

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.usecase.AudioTrimUseCase
import com.lecturepal.app.domain.usecase.PerspectiveCorrectUseCase
import com.lecturepal.app.domain.usecase.SubtitleGenerateUseCase
import com.lecturepal.app.domain.usecase.VideoComposeUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
@HiltViewModel
class LectureReplayViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val audioTrimUseCase: AudioTrimUseCase,
    private val perspectiveCorrectUseCase: PerspectiveCorrectUseCase,
    private val subtitleGenerateUseCase: SubtitleGenerateUseCase,
    private val videoComposeUseCase: VideoComposeUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    var currentVideoUri: Uri? = null
    var currentImageUri: Uri? = null
    var currentAudioUri: Uri? = null

    fun trimAudio(srcUri: Uri, startMs: Long, endMs: Long) {
        _uiState.value = UiState.Loading("正在切片音频...")
        viewModelScope.launch(Dispatchers.IO) {
            val result = audioTrimUseCase(context, srcUri, startMs, endMs)
            _uiState.value = if (result.isSuccess) {
                UiState.Success("音频切片完成", result.data)
            } else {
                UiState.Error(result.message)
            }
        }
    }

    fun correctPerspective(bitmap: Bitmap) {
        _uiState.value = UiState.Loading("正在矫正图片...")
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val correctedBitmap = perspectiveCorrectUseCase(bitmap)
                _uiState.value = UiState.Success("图片矫正完成", correctedBitmap)
            } catch (e: Exception) {
                _uiState.value = UiState.Error(e.message ?: "图片矫正失败")
            }
        }
    }

    fun generateSubtitle(audioUri: Uri) {
        _uiState.value = UiState.Loading("正在生成字幕...")
        viewModelScope.launch(Dispatchers.Default) {
            val result = subtitleGenerateUseCase(audioUri) { progress ->
                _progress.value = progress
            }
            _uiState.value = if (result.isSuccess) {
                UiState.Success("字幕生成完成", result.data)
            } else {
                UiState.Error(result.message)
            }
        }
    }

    fun composeVideo(
        videoUris: List<Uri>,
        imageUris: List<Uri>,
        imageDurationMs: Long = 3000,
        bgMusicUri: Uri?,
        outputFileName: String
    ) {
        _uiState.value = UiState.Loading("正在合成视频...")
        viewModelScope.launch(Dispatchers.IO) {
            val result = videoComposeUseCase(context, videoUris, imageUris, imageDurationMs, bgMusicUri, outputFileName)
            _uiState.value = if (result.isSuccess) {
                UiState.Success("视频合成完成", result.data)
            } else {
                UiState.Error(result.message)
            }
        }
    }

    fun resetState() {
        _uiState.value = UiState.Idle
        _progress.value = 0f
    }

    sealed class UiState {
        object Idle : UiState()
        data class Loading(val message: String) : UiState()
        data class Success(val message: String, val data: Any?) : UiState()
        data class Error(val message: String) : UiState()
    }
}