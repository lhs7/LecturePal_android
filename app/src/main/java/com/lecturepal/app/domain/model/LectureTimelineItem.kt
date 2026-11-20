package com.lecturepal.app.domain.model

/**
 * 时间轴条目
 *
 * 讲座录制过程中所有事件都绑定到时间轴。
 * 回放时通过时间轴实现"点击字幕跳转时间"、"点击 PPT 跳转音频位置"。
 *
 * type 取值：
 * - AUDIO_START    录音开始
 * - AUDIO_STOP     录音结束
 * - PPT_CAPTURE    PPT 拍照
 * - PPT_CORRECT    PPT 矫正完成
 * - SUBTITLE       字幕生成
 * - AI_RESULT      AI 分析结果
 * - SESSION_START  讲座开始
 * - SESSION_STOP   讲座结束
 */
data class LectureTimelineItem(
    val id: String,
    val lectureId: String,
    /** 事件类型 */
    val type: String,
    /** 事件发生时间（毫秒，从 Session 开始到事件发生的偏移量） */
    val timestampMs: Long,
    /** 关联数据（图片路径、字幕文本、AI 结果等） */
    val data: String = "",
    /** 扩展元数据（JSON 格式，可选） */
    val metadata: String = "",
    /** 创建时间戳 */
    val createTime: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_AUDIO_START = "AUDIO_START"
        const val TYPE_AUDIO_STOP = "AUDIO_STOP"
        const val TYPE_PPT_CAPTURE = "PPT_CAPTURE"
        const val TYPE_PPT_CORRECT = "PPT_CORRECT"
        const val TYPE_SUBTITLE = "SUBTITLE"
        const val TYPE_AI_RESULT = "AI_RESULT"
        const val TYPE_SESSION_START = "SESSION_START"
        const val TYPE_SESSION_STOP = "SESSION_STOP"

        /** 格式化时间戳为 HH:mm:ss.SSS 格式 */
        fun formatTimestamp(ms: Long): String {
            val totalSeconds = ms / 1000
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            val millis = ms % 1000
            return String.format("%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
        }
    }
}