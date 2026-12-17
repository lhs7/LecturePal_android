package com.lecturepal.app.data.repository

import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.escapeLike
import com.lecturepal.app.data.local.dao.SubtitleSearchRow
import com.lecturepal.app.data.local.entity.SubtitleEntity
import com.lecturepal.app.domain.model.LectureSearchHit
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

    override suspend fun searchSubtitles(query: String, limit: Int): List<LectureSearchHit> {
        val escaped = escapeLike(query)
        return database.subtitleDao().searchSubtitles(escaped, limit).map { it.toSearchHit() }
    }

    override suspend fun deleteSubtitlesByLectureId(lectureId: String) {
        database.subtitleDao().deleteSubtitlesByLectureId(lectureId)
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
            createTime = createTime,
            // 🔴 两个方向都必须带 speakerLabel：此前映射漏了它，DB 里 diarization
            // 写进去的说话人标签读出来永远是空串，再保存一次就被空串覆盖掉。
            speakerLabel = speakerLabel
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
            createTime = createTime,
            // 🔴 两个方向都必须带 speakerLabel：此前映射漏了它，DB 里 diarization
            // 写进去的说话人标签读出来永远是空串，再保存一次就被空串覆盖掉。
            speakerLabel = speakerLabel
        )
    }

    private fun SubtitleSearchRow.toSearchHit(): LectureSearchHit {
        return LectureSearchHit(
            subtitle = Subtitle(
                subtitleId = subtitleId,
                lectureId = lectureId,
                text = text,
                startTimeMs = startTimeMs,
                endTimeMs = endTimeMs,
                confidence = confidence,
                orderIndex = orderIndex,
                createTime = createTime,
                speakerLabel = speakerLabel
            ),
            lectureTitle = lectureTitle,
            lectureStartTime = lectureStartTime
        )
    }
}