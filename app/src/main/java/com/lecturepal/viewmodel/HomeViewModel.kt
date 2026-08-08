package com.lecturepal.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.model.LectureSession
import com.lecturepal.model.LectureStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * 首页 ViewModel
 * Phase 1: 使用模拟数据，后续接入 Repository
 */
@HiltViewModel
class HomeViewModel @Inject constructor() : ViewModel() {

    private val _sessions = MutableStateFlow<List<LectureSession>>(emptyList())
    val sessions: StateFlow<List<LectureSession>> = _sessions.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    init {
        loadSessions()
    }

    private fun loadSessions() {
        viewModelScope.launch {
            _isLoading.value = true
            // Phase 1: 模拟数据，后续接入 Room 数据库
            _sessions.value = generateMockSessions()
            _isLoading.value = false
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            _sessions.value = _sessions.value.filter { it.id != sessionId }
        }
    }

    fun refreshSessions() {
        loadSessions()
    }

    fun createNewSession(): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val newSession = LectureSession(
            id = id,
            title = "新讲座 ${formatDate(now)}",
            createTime = now,
            status = LectureStatus.RECORDING
        )
        _sessions.value = listOf(newSession) + _sessions.value
        return id
    }

    private fun generateMockSessions(): List<LectureSession> {
        val now = System.currentTimeMillis()
        return listOf(
            LectureSession(
                id = UUID.randomUUID().toString(),
                title = "Android架构设计模式",
                createTime = now - 86400000,
                duration = 5400000,
                summary = "讲解了MVP、MVVM、MVI等架构模式在Android中的实践",
                status = LectureStatus.COMPLETED
            ),
            LectureSession(
                id = UUID.randomUUID().toString(),
                title = "Kotlin协程深入理解",
                createTime = now - 172800000,
                duration = 3600000,
                summary = "协程上下文、作用域、异常处理机制",
                status = LectureStatus.COMPLETED
            ),
            LectureSession(
                id = UUID.randomUUID().toString(),
                title = "Jetpack Compose实战",
                createTime = now - 259200000,
                duration = 7200000,
                status = LectureStatus.PROCESSING
            ),
            LectureSession(
                id = UUID.randomUUID().toString(),
                title = "Flutter跨平台开发",
                createTime = now - 345600000,
                duration = 1800000,
                status = LectureStatus.COMPLETED
            ),
            LectureSession(
                id = UUID.randomUUID().toString(),
                title = "系统架构设计评审",
                createTime = now - 432000000,
                duration = 900000,
                status = LectureStatus.FAILED
            )
        )
    }

    private fun formatDate(timestamp: Long): String {
        val sdf = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.getDefault())
        return sdf.format(java.util.Date(timestamp))
    }
}