package com.lecturepal.app.domain.model

/**
 * 一条字幕搜索结果。
 *
 * 带上讲座标题与开始时间，搜索页就能按讲座分组显示，不必为每条命中再查一次
 * lecture_sessions（N+1 查询）。
 */
data class LectureSearchHit(
    val subtitle: Subtitle,
    val lectureTitle: String,
    val lectureStartTime: Long
)
