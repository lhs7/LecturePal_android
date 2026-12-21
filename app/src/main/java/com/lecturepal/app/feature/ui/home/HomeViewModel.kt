package com.lecturepal.app.feature.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.isMediaFileMissing
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val lectureManageUseCase: LectureManageUseCase,
    private val captureImageRepo: ICaptureImageRepo
) : ViewModel() {

    /**
     * 讲座列表。**初始值是 null 而不是空列表**：冷启动时 Room 查询 + 迁移检查
     * 要几百毫秒，若先给 emptyList 再换成真实数据，首页会先闪一下「还没有讲座记录」
     * 的空状态（真机 2026-12-17 截图时遇到），观感像丢数据。null = 还没查到。
     */
    val sessions: StateFlow<List<LectureSession>?> =
        lectureManageUseCase.getAllSessions()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * 首页缩略图：lectureId → 第一张 PPT 的本地路径。
     *
     * 订阅 sessions 再查一次 capture_images，而不是另开一个 Flow：
     * 录制 / 矫正 / 删除都会改动 lecture_sessions（imageCount、processingStatus
     * 或整行消失），列表一变就重查，缩略图和卡片永远同批刷新。
     * 查询是主键 + orderIndex 索引上的小结果集，几十场讲座也只是一次毫秒级读。
     */
    val thumbnails: StateFlow<Map<String, String>> =
        sessions
            .mapLatest { list ->
                if (list.isNullOrEmpty()) emptyMap() else captureImageRepo.getFirstImagePaths()
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /**
     * 库里记了视频路径、磁盘上却没有文件的会话。
     *
     * 首页卡片此前只按库表字段显示状态（2026-12-21）：详情页已经改成「先问磁盘」，
     * 首页仍写「已合成」，同一场讲座两个页面两种说法。判据与详情页共用
     * `isMediaFileMissing`，别再在这里另写 `File(path).exists()`。
     * 每场一次 stat，几十场的列表在 IO 线程上也是毫秒级，且只在列表变化时重算。
     */
    val videoMissingIds: StateFlow<Set<String>> =
        sessions
            .mapLatest { list ->
                if (list.isNullOrEmpty()) emptySet()
                else withContext(Dispatchers.IO) {
                    list.filter { isMediaFileMissing(it.videoPath) }
                        .map { it.lectureId }
                        .toSet()
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    suspend fun deleteSession(lectureId: String) {
        lectureManageUseCase.deleteSession(lectureId)
    }

    /**
     * 多选删除（长按进入选择模式后批量删）。
     *
     * 逐个调用 `deleteSession` 而不是新写一条批量 SQL：删除要连带清会话目录、
     * 矫正图、字幕与 `ai_results`，那套逻辑已经在 `LectureManageUseCase` 里，
     * 复制一份 SQL 只会让「删了课存储不降」的坑多一个入口。
     * 单条失败不中断后面的（某场目录已被手动删掉时不能把整批卡住）。
     */
    suspend fun deleteSessions(lectureIds: Collection<String>) {
        lectureIds.forEach { lectureManageUseCase.deleteSession(it) }
    }

    suspend fun updateTitle(lectureId: String, title: String) {
        lectureManageUseCase.updateSessionTitle(lectureId, title)
    }
}
