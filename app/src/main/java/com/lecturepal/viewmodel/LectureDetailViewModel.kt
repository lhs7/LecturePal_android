package com.lecturepal.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.model.LectureSession
import com.lecturepal.model.LectureStatus
import com.lecturepal.model.SlideRecord
import com.lecturepal.model.SubtitleRecord
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * 讲座详情页 ViewModel
 * Phase 1: 使用模拟数据，后续接入 Repository
 */
@HiltViewModel
class LectureDetailViewModel @Inject constructor() : ViewModel() {

    sealed class UiState {
        object Loading : UiState()
        data class Loaded(
            val session: LectureSession,
            val slides: List<SlideRecord>,
            val subtitles: List<SubtitleRecord>
        ) : UiState()
        data class Error(val message: String) : UiState()
    }

    private val _uiState = MutableStateFlow<UiState>(UiState.Loading)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun loadLecture(lectureId: String) {
        viewModelScope.launch {
            _uiState.value = UiState.Loading
            // Phase 1: 模拟数据
            val mockSession = generateMockSession(lectureId)
            val mockSlides = generateMockSlides(lectureId)
            val mockSubtitles = generateMockSubtitles(lectureId)
            _uiState.value = UiState.Loaded(mockSession, mockSlides, mockSubtitles)
        }
    }

    private fun generateMockSession(lectureId: String): LectureSession {
        return LectureSession(
            id = lectureId,
            title = "Android架构设计模式",
            createTime = System.currentTimeMillis() - 86400000,
            duration = 5400000,
            summary = "本次讲座深入讲解了Android开发中常用的架构设计模式，包括MVC、MVP、MVVM、MVI等模式的优缺点和适用场景。重点分析了MVVM在Jetpack Compose中的实践方式，以及如何通过数据流管理实现UI与业务逻辑的解耦。",
            status = LectureStatus.COMPLETED,
            videoPath = "/storage/lectures/lecture_001.mp4"
        )
    }

    private fun generateMockSlides(lectureId: String): List<SlideRecord> {
        return listOf(
            SlideRecord(
                id = UUID.randomUUID().toString(), lectureId = lectureId,
                imagePath = "", captureTime = 0, audioTimestamp = 30000
            ),
            SlideRecord(
                id = UUID.randomUUID().toString(), lectureId = lectureId,
                imagePath = "", captureTime = 0, audioTimestamp = 120000
            ),
            SlideRecord(
                id = UUID.randomUUID().toString(), lectureId = lectureId,
                imagePath = "", captureTime = 0, audioTimestamp = 300000
            )
        )
    }

    private fun generateMockSubtitles(lectureId: String): List<SubtitleRecord> {
        return listOf(
            SubtitleRecord("1", lectureId, "欢迎大家参加今天的讲座，我们来聊聊Android架构设计模式。", 0, 3000),
            SubtitleRecord("2", lectureId, "首先看一下传统的MVC架构，它在Android中存在的问题。", 3000, 8000),
            SubtitleRecord("3", lectureId, "MVP模式通过Presenter层解决了部分问题，但仍有不足。", 8000, 14000),
            SubtitleRecord("4", lectureId, "MVVM是目前最推荐的方式，结合Jetpack组件效果更好。", 14000, 20000),
            SubtitleRecord("5", lectureId, "MVI模式则提供了更严格的状态管理和单向数据流。", 20000, 26000),
            SubtitleRecord("6", lectureId, "下面我们通过一个实际项目来对比这些架构的差异。", 26000, 32000)
        )
    }
}