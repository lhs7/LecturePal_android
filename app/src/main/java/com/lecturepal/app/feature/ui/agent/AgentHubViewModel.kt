package com.lecturepal.app.feature.ui.agent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * 「问讲忆」首页的数据：只读讲座列表。
 *
 * 初始值同样是 null（不是空列表），理由和 HomeViewModel 一样：
 * 首次查询要几百毫秒，先给空列表会闪一下「还没有可以提问的讲座」。
 */
@HiltViewModel
class AgentHubViewModel @Inject constructor(
    lectureManageUseCase: LectureManageUseCase
) : ViewModel() {

    val sessions: StateFlow<List<LectureSession>?> =
        lectureManageUseCase.getAllSessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
}
