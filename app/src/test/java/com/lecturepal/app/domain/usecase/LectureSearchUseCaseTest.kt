package com.lecturepal.app.domain.usecase

import com.lecturepal.app.domain.model.AiSearchHit
import com.lecturepal.app.domain.model.LectureSearchHit
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 跨讲座搜索的三路合并：标题 / 字幕 / AI 笔记。
 *
 * 重点锁「AI 查询失败不能拖垮整次搜索」——AI 笔记是可选内容，很多讲座根本
 * 没配 Key，ai_results 表为空甚至读失败时，标题与字幕命中仍要正常返回。
 */
class LectureSearchUseCaseTest {

    private lateinit var lectureRepo: ILectureRepo
    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var aiResultRepo: IAiResultRepo
    private lateinit var useCase: LectureSearchUseCase

    @Before
    fun setUp() {
        lectureRepo = mockk()
        subtitleRepo = mockk()
        aiResultRepo = mockk()
        useCase = LectureSearchUseCase(lectureRepo, subtitleRepo, aiResultRepo)
    }

    private fun subtitle(text: String) = Subtitle(
        subtitleId = "s1",
        lectureId = "lec1",
        text = text,
        startTimeMs = 1000L,
        endTimeMs = 2000L,
        confidence = 0.9f,
        orderIndex = 0,
        createTime = 0L
    )

    private fun aiHit() = AiSearchHit(
        lectureId = "lec1",
        lectureTitle = "线性代数",
        lectureStartTime = 1_766_000_000_000L,
        summary = "本讲介绍矩阵的秩",
        keyPoints = listOf("秩的定义")
    )

    @Test
    fun `空白查询直接返回空结果且不查库`() = runTest {
        val result = useCase.search("   ")

        assertTrue(result.isSuccess)
        assertTrue(result.data!!.isEmpty)
        coVerify(exactly = 0) { lectureRepo.searchSessionsByTitle(any()) }
        coVerify(exactly = 0) { subtitleRepo.searchSubtitles(any(), any()) }
        coVerify(exactly = 0) { aiResultRepo.searchAnalyses(any()) }
    }

    @Test
    fun `三路命中合并进同一个结果`() = runTest {
        val session = mockk<LectureSession>(relaxed = true)
        val subtitleHit = LectureSearchHit(
            subtitle = subtitle("矩阵的秩"),
            lectureTitle = "线性代数",
            lectureStartTime = 1_766_000_000_000L
        )
        coEvery { lectureRepo.searchSessionsByTitle("矩阵") } returns listOf(session)
        coEvery { subtitleRepo.searchSubtitles("矩阵", 200) } returns listOf(subtitleHit)
        coEvery { aiResultRepo.searchAnalyses("矩阵") } returns listOf(aiHit())

        val result = useCase.search("矩阵")

        assertTrue(result.isSuccess)
        val data = result.data!!
        assertEquals(1, data.sessions.size)
        assertEquals(1, data.subtitleHits.size)
        assertEquals(1, data.aiHits.size)
        assertFalse(data.isEmpty)
    }

    @Test
    fun `只有 AI 笔记命中时结果不为空`() = runTest {
        coEvery { lectureRepo.searchSessionsByTitle("秩") } returns emptyList()
        coEvery { subtitleRepo.searchSubtitles("秩", 200) } returns emptyList()
        coEvery { aiResultRepo.searchAnalyses("秩") } returns listOf(aiHit())

        val result = useCase.search("秩")

        assertTrue(result.isSuccess)
        assertFalse(result.data!!.isEmpty)
    }

    @Test
    fun `AI 查询抛异常时降级为空列表而不是整次失败`() = runTest {
        coEvery { lectureRepo.searchSessionsByTitle("矩阵") } returns emptyList()
        coEvery { subtitleRepo.searchSubtitles("矩阵", 200) } returns
            listOf(LectureSearchHit(subtitle("矩阵"), "线性代数", 0L))
        coEvery { aiResultRepo.searchAnalyses("矩阵") } throws IllegalStateException("db closed")

        val result = useCase.search("矩阵")

        assertTrue(result.isSuccess)
        assertTrue(result.data!!.aiHits.isEmpty())
        assertEquals(1, result.data!!.subtitleHits.size)
    }

    @Test
    fun `标题查询抛异常时整次搜索返回失败`() = runTest {
        coEvery { lectureRepo.searchSessionsByTitle("矩阵") } throws IllegalStateException("boom")

        val result = useCase.search("矩阵")

        assertFalse(result.isSuccess)
        assertEquals(500, result.errorCode)
    }
}
