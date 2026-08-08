package com.lecturepal.app.feature.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase
) : ViewModel() {

    val sessions: StateFlow<List<LectureSession>> =
        lectureManageUseCase.getAllSessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    suspend fun deleteSession(lectureId: String) {
        lectureManageUseCase.deleteSession(lectureId)
    }

    suspend fun updateTitle(lectureId: String, title: String) {
        lectureManageUseCase.updateSessionTitle(lectureId, title)
    }
}