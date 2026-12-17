package com.lecturepal.app.domain.repository

import com.lecturepal.app.domain.model.LectureSearchHit
import com.lecturepal.app.domain.model.Subtitle

interface ISubtitleRepo {
    suspend fun getSubtitlesByLectureId(lectureId: String): List<Subtitle>
    suspend fun getSubtitleById(id: String): Subtitle?
    suspend fun saveSubtitle(subtitle: Subtitle)

    /** 原子替换某场讲座的全部字幕（先删后插，同一事务） */
    suspend fun replaceSubtitles(lectureId: String, subtitles: List<Subtitle>)

    /**
     * 跨讲座搜索字幕文本。
     *
     * 入参是用户原始输入，转义（`%` / `_` / `\`）由实现层负责——不要把转义
     * 责任漏给调用方，否则每多一个调用点就多一次「搜 50% 命中全库」的机会。
     */
    suspend fun searchSubtitles(query: String, limit: Int = 200): List<LectureSearchHit>

    suspend fun deleteSubtitlesByLectureId(lectureId: String)
}