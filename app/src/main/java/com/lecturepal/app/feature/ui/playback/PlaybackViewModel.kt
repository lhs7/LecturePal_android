package com.lecturepal.app.feature.ui.playback

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.Media3ComposeDataSource
import com.lecturepal.app.data.service.ComposeForegroundService
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.usecase.AudioSliceUseCase
import com.lecturepal.app.domain.usecase.CapturePptUseCase
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import com.lecturepal.app.domain.usecase.LocalAiSummaryUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PlaybackViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase,
    private val localAiSummaryUseCase: LocalAiSummaryUseCase,
    private val audioSliceUseCase: AudioSliceUseCase,
    private val capturePptUseCase: CapturePptUseCase,
    private val media3ComposeDataSource: Media3ComposeDataSource,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState

    private val _rebuildProgress = MutableStateFlow(0)
    val rebuildProgress: StateFlow<Int> = _rebuildProgress

    private val _subtitles = MutableStateFlow<List<Subtitle>>(emptyList())
    val subtitles: StateFlow<List<Subtitle>> = _subtitles

    private val _audioSlices = MutableStateFlow<List<AudioSlice>>(emptyList())
    val audioSlices: StateFlow<List<AudioSlice>> = _audioSlices

    private val _captureImages = MutableStateFlow<List<CaptureImage>>(emptyList())
    val captureImages: StateFlow<List<CaptureImage>> = _captureImages

    sealed class UiState {
        object Loading : UiState()
        data class Loaded(val session: LectureSession) : UiState()
        object Rebuilding : UiState()
        data class Failed(val message: String) : UiState()
        object SliceAudio : UiState()
        object GenerateSubtitles : UiState()
        object CorrectImages : UiState()
        object Composing : UiState()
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

    /**
     * 重新生成字幕与摘要（从已有音频重跑 ASR）。
     *
     * 🔴 此前这个方法叫 composeVideo、UI 按钮叫「合成视频」，但实际做的是重跑
     * 字幕+摘要——用户点「合成视频」永远不会生成视频，且 isVideoGenerated 恒为
     * false，导致反复重试。现在改名为真实行为。
     *
     * 真正的视频合成由 [composeVideo] 启动 [ComposeForegroundService] 完成
     * （Media3 Transformer：幻灯片+音频→MP4，再烧录字幕），结果回写
     * lecture_sessions.videoPath / isVideoGenerated。
     */
    fun rebuildSubtitlesAndSummary(lectureId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.value = UiState.Rebuilding
            _rebuildProgress.value = 5

            val sessionResult = lectureManageUseCase.getSessionById(lectureId)
            if (sessionResult.isSuccess && sessionResult.data != null) {
                val result = localAiSummaryUseCase.generateSubtitles(lectureId, "")
                if (result.isSuccess) {
                    _rebuildProgress.value = 70
                    localAiSummaryUseCase.generateSummary(lectureId)
                    _rebuildProgress.value = 100
                    loadSubtitles(lectureId)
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

    /**
     * 启动视频合成。
     *
     * 实际合成跑在 [ComposeForegroundService]（后台 + 前台通知），本方法只负责：
     *   1. 启动服务
     *   2. 轮询 DB 直到 isVideoGenerated 置位（合成完成回写）
     *   3. 完成后刷新会话，播放页自动出现"播放视频"
     *
     * 用户中途离开本页面时 viewModelScope 会被取消，但服务仍在后台继续合成；
     * 重新进入时 loadSession 会读到最新状态。
     */
    fun composeVideo(lectureId: String) {
        viewModelScope.launch(Dispatchers.Main) {
            _uiState.value = UiState.Composing

            // 🔴 记住合成前的 videoPath。此前轮询用 isVideoGenerated 判断完成，
            // 但录制成功后 isVideoGenerated 已经是 true（LectureSessionManager:379），
            // 导致轮询第一次就通过——合成服务还没跑完就认为完成了，videoPath 还是原始录像。
            // 改为等 videoPath 变化：ComposeForegroundService 完成后会 updateVideoPath
            // 写入合成产物路径，与原始录像路径不同。
            val originalVideoPath = lectureManageUseCase.getSessionById(lectureId).data?.videoPath ?: ""

            val intent = Intent(context, ComposeForegroundService::class.java).apply {
                action = ComposeForegroundService.ACTION_START_COMPOSE
                putExtra(ComposeForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                _uiState.value = UiState.Failed("无法启动视频合成: ${e.message}")
                return@launch
            }

            // 轮询等待合成完成（最长约 15 分钟，1 秒间隔）
            var finished = false
            var failedEarly = false
            var sawComposing = false
            var attempts = 0
            while (attempts < 900) {
                delay(1000)
                attempts++
                val session = lectureManageUseCase.getSessionById(lectureId).data
                // 合成完成的标志：videoPath 变成了与原始录像不同的路径
                if (session != null && !session.videoPath.isNullOrEmpty() &&
                    session.videoPath != originalVideoPath) {
                    finished = true
                    break
                }
                // 🔴 失败快速反馈：合成服务结束时 isComposing 会置 false。若已观察到
                // 合成进行中、随后结束但 videoPath 没变 → 判定失败，立即返回，
                // 不再让用户白等 15 分钟超时。另外服务 30 秒内都没进入合成状态
                // （启动失败/被系统拒绝）也判失败。
                if (media3ComposeDataSource.isComposing()) {
                    sawComposing = true
                } else if (sawComposing || attempts > 30) {
                    failedEarly = true
                    break
                }
            }

            if (finished) {
                loadSession(lectureId)
                loadCaptureImages(lectureId)
            } else if (failedEarly) {
                // 注意：不能先 loadSession——它会把 uiState 覆盖成 Loaded，
                // 失败提示就看不到了。
                _uiState.value = UiState.Failed("视频合成失败，请检查抓拍图片与音频后重试（详见通知）")
            } else {
                _uiState.value = UiState.Failed("视频合成超时，请稍后在通知中查看结果")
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

    fun updateTitle(lectureId: String, title: String) {
        viewModelScope.launch(Dispatchers.IO) {
            lectureManageUseCase.updateSessionTitle(lectureId, title)
            loadSession(lectureId)
        }
    }
}