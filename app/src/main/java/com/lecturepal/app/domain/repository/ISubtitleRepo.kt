package com.lecturepal.app.domain.repository

import com.lecturepal.app.domain.model.Subtitle

interface ISubtitleRepo {
    suspend fun getSubtitlesByLectureId(lectureId: String): List<Subtitle>
    suspend fun getSubtitleById(id: String): Subtitle?
    suspend fun saveSubtitle(subtitle: Subtitle)

    /** 原子替换某场讲座的全部字幕（先删后插，同一事务） */
    suspend fun replaceSubtitles(lectureId: String, subtitles: List<Subtitle>)

    suspend fun deleteSubtitle(id: String)
    suspend fun deleteSubtitlesByLectureId(lectureId: String)
    suspend fun countSubtitlesByLectureId(lectureId: String): Int
}