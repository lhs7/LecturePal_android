package com.lecturepal.app.data.local

import android.util.Log
import com.lecturepal.app.domain.model.DefaultLectureTitle
import com.lecturepal.app.domain.repository.ILectureRepo
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把历史占位标题「未命名讲座」改成带日期时间的默认标题（2026-12-19 加）。
 *
 * 背景：默认标题此前硬编码成「未命名讲座」，录几场之后首页是一列一模一样的行，
 * 只能靠缩略图和时长猜（用户反馈）。新代码已经改成 [DefaultLectureTitle]，
 * 但**老数据不会自己变**——这里做一次性改名，让已有讲座也能一眼分开。
 *
 * 安全约束：
 *  - 只改标题**正好等于**占位串的行；用户自己改过的标题（哪怕只差一个字）一律不动。
 *  - 走 `updateTitle`（定向 UPDATE），不整行回写——否则会覆盖并发写入的
 *    合成结果 / 处理进度（last-writer-wins）。
 *  - 幂等：改完标题就不再匹配占位串，下次启动自然跳过，不需要 flag。
 */
@Singleton
class LegacyTitleRename @Inject constructor(
    private val lectureRepo: ILectureRepo
) {
    companion object {
        private const val TAG = "LecturePal_TitleRename"

        /** 2026-12-19 之前新建讲座固定使用的占位标题。 */
        const val PLACEHOLDER_TITLE = "未命名讲座"
    }

    suspend fun renameIfNeeded() {
        try {
            val sessions = lectureRepo.getAllSessions().first()
            val legacy = sessions.filter { it.title.trim() == PLACEHOLDER_TITLE }
            if (legacy.isEmpty()) return

            var renamed = 0
            legacy.forEach { session ->
                val timestamp = if (session.startTime > 0L) session.startTime else session.createTime
                val newTitle = DefaultLectureTitle.of(timestamp)
                if (lectureRepo.updateTitle(session.lectureId, newTitle).isSuccess) {
                    renamed++
                }
            }
            Log.d(TAG, "TITLE_RENAME count=$renamed total=${legacy.size}")
        } catch (e: Exception) {
            // 改名失败不影响任何主流程：用户仍能手动改名
            Log.e(TAG, "TITLE_RENAME_FAILED: ${e.message}", e)
        }
    }
}
