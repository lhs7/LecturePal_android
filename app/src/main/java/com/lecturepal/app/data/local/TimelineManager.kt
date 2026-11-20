package com.lecturepal.app.data.local

import android.os.SystemClock
import android.util.Log
import com.lecturepal.app.domain.model.LectureTimelineItem
import com.lecturepal.app.domain.repository.ILectureRepo
import javax.inject.Inject
import javax.inject.Singleton
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 时间轴管理器
 *
 * 讲座录制过程中所有事件都记录到时间轴：
 * - AUDIO_START / AUDIO_STOP
 * - PPT_CAPTURE / PPT_CORRECT
 * - SUBTITLE
 * - AI_RESULT
 * - SESSION_START / SESSION_STOP
 *
 * 回放时通过时间轴实现"点击字幕跳转时间"、"点击 PPT 跳转音频位置"。
 * 时间轴数据在录制结束后持久化到数据库。
 */
@Singleton
class TimelineManager @Inject constructor(
    private val lectureRepo: ILectureRepo
) {

    private val TAG = "LecturePal_Timeline"

    // 内存中的时间轴条目（录制期间）
    private val items = CopyOnWriteArrayList<LectureTimelineItem>()

    // Session 开始时间（elapsedRealtime，用于计算偏移量）
    private var sessionStartElapsedRealtimeMs: Long = 0L

    /** 当前时间轴中的条目数 */
    val count: Int get() = items.size

    /** 获取所有时间轴条目 */
    val allItems: List<LectureTimelineItem> get() = items.toList()

    /**
     * 初始化时间轴
     *
     * @param lectureId 讲座 ID
     * @param sessionStartMs Session 开始时间（ms）
     */
    fun initialize(lectureId: String, sessionStartMs: Long) {
        items.clear()
        sessionStartElapsedRealtimeMs = SystemClock.elapsedRealtime()
        Log.d(TAG, "TIMELINE_INIT lectureId=$lectureId startElapsedMs=$sessionStartElapsedRealtimeMs")
    }

    /**
     * 记录事件到时间轴
     *
     * @param lectureId 讲座 ID
     * @param type 事件类型（LectureTimelineItem.TYPE_xxx）
     * @param data 关联数据
     * @param metadata 扩展元数据（可选）
     * @return 创建的时间轴条目
     */
    fun recordEvent(
        lectureId: String,
        type: String,
        data: String = "",
        metadata: String = ""
    ): LectureTimelineItem {
        val timestampMs = if (sessionStartElapsedRealtimeMs > 0) {
            SystemClock.elapsedRealtime() - sessionStartElapsedRealtimeMs
        } else {
            0L
        }

        val item = LectureTimelineItem(
            id = UUID.randomUUID().toString(),
            lectureId = lectureId,
            type = type,
            timestampMs = timestampMs,
            data = data,
            metadata = metadata
        )
        items.add(item)
        Log.d(TAG, "RECORD type=$type timestampMs=$timestampMs data=$data")
        return item
    }

    /**
     * 获取指定类型的事件
     */
    fun getEventsByType(type: String): List<LectureTimelineItem> {
        return items.filter { it.type == type }
    }

    /**
     * 获取 PPT 拍照事件列表
     */
    fun getPptCaptureEvents(): List<LectureTimelineItem> {
        return getEventsByType(LectureTimelineItem.TYPE_PPT_CAPTURE)
    }

    /**
     * 获取字幕事件列表
     */
    fun getSubtitleEvents(): List<LectureTimelineItem> {
        return getEventsByType(LectureTimelineItem.TYPE_SUBTITLE)
    }

    /**
     * 根据时间戳查找最近的事件
     *
     * @param timestampMs 目标时间（ms）
     * @return 最近的事件（在目标时间之前或等于）
     */
    fun findNearestEventBefore(timestampMs: Long): LectureTimelineItem? {
        return items
            .filter { it.timestampMs <= timestampMs }
            .maxByOrNull { it.timestampMs }
    }

    /**
     * 根据时间戳查找最近的 PPT 图片
     *
     * @param timestampMs 目标时间（ms）
     * @return 最近的 PPT 图片路径（在目标时间之前或等于）
     */
    fun findNearestPptImageBefore(timestampMs: Long): String? {
        return items
            .filter { it.type == LectureTimelineItem.TYPE_PPT_CAPTURE && it.timestampMs <= timestampMs }
            .maxByOrNull { it.timestampMs }
            ?.data
            ?.takeIf { it.isNotEmpty() }
    }

    /**
     * 清除时间轴
     */
    fun clear() {
        items.clear()
        sessionStartElapsedRealtimeMs = 0L
        Log.d(TAG, "TIMELINE_CLEARED")
    }
}