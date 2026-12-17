package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.AiSearchHit
import com.lecturepal.app.domain.model.LectureSearchHit
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一次搜索的完整结果：标题命中 + 字幕片段命中 + AI 笔记命中。 */
data class LectureSearchResult(
    val query: String,
    val sessions: List<LectureSession>,
    val subtitleHits: List<LectureSearchHit>,
    val aiHits: List<AiSearchHit> = emptyList()
) {
    val isEmpty: Boolean
        get() = sessions.isEmpty() && subtitleHits.isEmpty() && aiHits.isEmpty()
}

/**
 * 跨讲座搜索。
 *
 * 竞品（Otter / 通义听悟 / 飞书妙记）的标配是「在所有课的逐字稿里搜关键词」——
 * 到期末攒了几十场讲座，能不能一下搜到「三羧酸循环」决定这份记录是笔记还是杂物。
 * 这里同时搜讲座标题与字幕正文，标题命中直接进详情，字幕命中定位到具体一条。
 */
class LectureSearchUseCase @Inject constructor(
    private val lectureRepo: ILectureRepo,
    private val subtitleRepo: ISubtitleRepo,
    private val aiResultRepo: IAiResultRepo
) {

    suspend fun search(query: String, limit: Int = 200): Result<LectureSearchResult> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return Result.success(LectureSearchResult(trimmed, emptyList(), emptyList()))
        }
        return withContext(Dispatchers.IO) {
            try {
                Result.success(
                    LectureSearchResult(
                        query = trimmed,
                        sessions = lectureRepo.searchSessionsByTitle(trimmed),
                        subtitleHits = subtitleRepo.searchSubtitles(trimmed, limit),
                        // AI 笔记是可选内容（可能一场都没配 Key）：它查询失败
                        // 不该让整次搜索报错，退化成空列表即可
                        aiHits = runCatching { aiResultRepo.searchAnalyses(trimmed) }
                            .getOrDefault(emptyList())
                    )
                )
            } catch (e: Exception) {
                android.util.Log.e("LectureSearchUseCase", "Search failed: ${e.message}", e)
                Result.failure(500, e.message ?: "搜索失败")
            }
        }
    }
}
