package com.lecturepal.app.feature.ui.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 图片查看器的数据源。
 *
 * 独立于 [PlaybackViewModel]：查看器是单独的导航目标，直接复用详情页的
 * ViewModel 会把整场会话（字幕 / 切片 / 合成状态）一起拉起来，没必要。
 * `null` = 加载中，与首页 sessions 的口径一致（避免闪一下空状态）。
 */
@HiltViewModel
class ImageViewerViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase
) : ViewModel() {

    private val _images = MutableStateFlow<List<CaptureImage>?>(null)
    val images: StateFlow<List<CaptureImage>?> = _images.asStateFlow()

    fun load(lectureId: String) {
        viewModelScope.launch {
            val result = lectureManageUseCase.getImagesByLectureId(lectureId)
            _images.value = result.data ?: emptyList()
        }
    }
}
