package com.lecturepal.app.data.repository

import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.entity.SubtitleEntity
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ISubtitleRepo
import javax.inject.Inject

class SubtitleRepoImpl @Inject constructor(
    private val database: LectureDatabase
) : ISubtitleRepo {

    override suspend fun getSubtitlesByLectureId(lectureId: String): List<Subtitle> {
        return database.subtitleDao().getSubtitlesByLectureId(lectureId).map { it.toDomain() }
    }

    override suspend fun getSubtitleById(id: String): Subtitle? {
        return database.subtitleDao().getSubtitleById(id)?.toDomain()
    }

    override suspend fun saveSubtitle(subtitle: Subtitle) {
        database.subtitleDao().upsertSubtitle(subtitle.toEntity())
    }

    override suspend fun replaceSubtitles(lectureId: String, subtitles: List<Subtitle>) {
        database.subtitleDao().replaceSubtitlesByLectureId(
            lectureId, subtitles.map { it.toEntity() }
        )
    }

    override suspend fun deleteSubtitle(id: String) {
        database.subtitleDao().deleteSubtitleById(id)
    }

    override suspend fun deleteSubtitlesByLectureId(lectureId: String) {
        database.subtitleDao().deleteSubtitlesByLectureId(lectureId)
    }

    override suspend fun countSubtitlesByLectureId(lectureId: String): Int {
        return database.subtitleDao().countSubtitlesByLectureId(lectureId)
    }

    private fun SubtitleEntity.toDomain(): Subtitle {
        return Subtitle(
            subtitleId = subtitleId,
            lectureId = lectureId,
            text = text,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            confidence = confidence,
            orderIndex = orderIndex,
            createTime = createTime
        )
    }

    private fun Subtitle.toEntity(): SubtitleEntity {
        return SubtitleEntity(
            subtitleId = subtitleId,
            lectureId = lectureId,
            text = text,
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            confidence = confidence,
            orderIndex = orderIndex,
            createTime = createTime
        )
    }
}