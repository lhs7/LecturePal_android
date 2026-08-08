package com.lecturepal.app.feature.ui.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.usecase.AudioSliceUseCase
import com.lecturepal.app.domain.usecase.CapturePptUseCase
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import com.lecturepal.app.domain.usecase.LocalAiSummaryUseCase
import com.lecturepal.app.domain.usecase.VideoComposeUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlaybackViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase,
    private val videoComposeUseCase: VideoComposeUseCase,
    private val localAiSummaryUseCase: LocalAiSummaryUseCase,
    private val audioSliceUseCase: AudioSliceUseCase,
    private val capturePptUseCase: CapturePptUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState

    private val _composeProgress = MutableStateFlow(0)
    val composeProgress: StateFlow<Int> = _composeProgress

    private val _subtitles = MutableStateFlow<List<Subtitle>>(emptyList())
    val subtitles: StateFlow<List<Subtitle>> = _subtitles

    private val _audioSlices = MutableStateFlow<List<AudioSlice>>(emptyList())
    val audioSlices: StateFlow<List<AudioSlice>> = _audioSlices

    private val _captureImages = MutableStateFlow<List<CaptureImage>>(emptyList())
    val captureImages: StateFlow<List<CaptureImage>> = _captureImages

    sealed class UiState {
        object Loading : UiState()
        data class Loaded(val session: LectureSession) : UiState()
        object Composing : UiState()
        data class Failed(val message: String) : UiState()
        object SliceAudio : UiState()
        object GenerateSubtitles : UiState()
        object CorrectImages : UiState()
    }

    fun loadSession(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getSessionById(lectureId)
            if (result.isSuccess && result.data != null) {
                _uiState.value = UiState.Loaded(result.data)
                loadSubtitles(lectureId)
                loadAudioSlices(lectureId)
                loadCaptureImages(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    private fun loadSubtitles(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getSubtitlesByLectureId(lectureId)
            if (result.isSuccess) {
                _subtitles.value = result.data ?: emptyList()
            }
        }
    }

    private fun loadAudioSlices(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = audioSliceUseCase.getSlicesByLectureId(lectureId)
            if (result.isSuccess) {
                _audioSlices.value = result.data ?: emptyList()
            }
        }
    }

    private fun loadCaptureImages(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = lectureManageUseCase.getImagesByLectureId(lectureId)
            if (result.isSuccess) {
                _captureImages.value = result.data ?: emptyList()
            }
        }
    }

    fun composeVideo(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.Composing
            _composeProgress.value = 0

            val sessionResult = lectureManageUseCase.getSessionById(lectureId)
            if (sessionResult.isSuccess && sessionResult.data != null) {
                val session = sessionResult.data
                val result = localAiSummaryUseCase.generateSubtitles(lectureId, "")
                if (result.isSuccess) {
                    localAiSummaryUseCase.generateSummary(lectureId)
                    loadSession(lectureId)
                } else {
                    _uiState.value = UiState.Failed(result.message)
                }
            } else {
                _uiState.value = UiState.Failed("无法获取讲座会话")
            }
        }
    }

    fun generateSubtitles(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.GenerateSubtitles

            val result = localAiSummaryUseCase.generateSubtitles(lectureId, "")
            if (result.isSuccess) {
                loadSubtitles(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun sliceAudio(lectureId: String, startTimeMs: Long, endTimeMs: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.SliceAudio

            val result = audioSliceUseCase.sliceAudio(lectureId, startTimeMs, endTimeMs)
            if (result.isSuccess) {
                loadAudioSlices(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun correctImages(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.CorrectImages

            val result = capturePptUseCase.correctAllImages(lectureId)
            if (result.isSuccess) {
                loadCaptureImages(lectureId)
                loadSession(lectureId)
            } else {
                _uiState.value = UiState.Failed(result.message)
            }
        }
    }

    fun deleteAudioSlice(sliceId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            audioSliceUseCase.deleteSlice(sliceId)
            loadAudioSlices((_uiState.value as? UiState.Loaded)?.session?.lectureId ?: "")
        }
    }

    fun exportSubtitlesToSrt(lectureId: String, outputPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            localAiSummaryUseCase.exportSubtitlesToSrt(lectureId, outputPath)
        }
    }
}