package com.lecturepal.app.domain.usecase

import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SherpaSubtitleDataSource
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * LocalAiSummaryUseCase 的 SRT 导出逻辑。
 *
 * 重点锁纯逻辑：时间格式 HH:MM:SS,mmm、按 startTimeMs 排序、序号从 1 起、
 * 空字幕→失败。通过 exportSubtitlesToSrt 写临时文件后读回校验（避免测私有方法）。
 */
class LocalAiSummaryUseCaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var sherpa: SherpaSubtitleDataSource
    private lateinit var storage: ScopedStorageDataSource
    private lateinit var useCase: LocalAiSummaryUseCase

    @Before
    fun setUp() {
        subtitleRepo = mockk()
        lectureRepo = mockk(relaxed = true)
        sherpa = mockk()
        // 本测试只覆盖 SRT 导出（纯内存字符串），不触发字幕文件落盘
        storage = mockk(relaxed = true)
        useCase = LocalAiSummaryUseCase(subtitleRepo, lectureRepo, sherpa, storage)
    }

    private fun subtitle(startMs: Long, endMs: Long, text: String) = Subtitle(
        subtitleId = "s_$startMs",
        lectureId = "lec1",
        text = text,
        startTimeMs = startMs,
        endTimeMs = endMs,
        confidence = 0.9f,
        orderIndex = 0,
        createTime = 0L
    )

    @Test
    fun `exportSubtitlesToSrt 空字幕返回失败`() = runTest {
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns emptyList()
        val out = tempFolder.newFile("out.srt").absolutePath
        val result = useCase.exportSubtitlesToSrt("lec1", out)
        assertFalse(result.isSuccess)
        assertEquals(400, result.errorCode)
    }

    @Test
    fun `exportSubtitlesToSrt 时间格式为 HH-MM-SS-mmm`() = runTest {
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns listOf(
            subtitle(0L, 1500L, "第一句")
        )
        val out = tempFolder.newFile("fmt.srt").absolutePath
        val result = useCase.exportSubtitlesToSrt("lec1", out)
        assertTrue(result.isSuccess)
        val content = java.io.File(out).readText()
        // 0ms → 00:00:00,000；1500ms → 00:00:01,500
        assertTrue(content.contains("00:00:00,000 --> 00:00:01,500"))
    }

    @Test
    fun `exportSubtitlesToSrt 按开始时间排序且序号从1起`() = runTest {
        // 故意乱序传入，验证导出时按 startTimeMs 排序
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns listOf(
            subtitle(5000L, 6000L, "第二句"),
            subtitle(1000L, 2000L, "第一句")
        )
        val out = tempFolder.newFile("order.srt").absolutePath
        val result = useCase.exportSubtitlesToSrt("lec1", out)
        assertTrue(result.isSuccess)
        val content = java.io.File(out).readText()
        val firstIdx = content.indexOf("第一句")
        val secondIdx = content.indexOf("第二句")
        assertTrue("第一句应排在第二句前", firstIdx < secondIdx)
        // 序号：第一句=1，第二句=2
        assertTrue(content.contains("1\n00:00:01,000 --> 00:00:02,000\n第一句"))
        assertTrue(content.contains("2\n00:00:05,000 --> 00:00:06,000\n第二句"))
    }

    @Test
    fun `exportSubtitlesToSrt 跨小时时间正确`() = runTest {
        // 1h 1min 1s 500ms = 3661500ms
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns listOf(
            subtitle(3661500L, 3662000L, "跨小时")
        )
        val out = tempFolder.newFile("hour.srt").absolutePath
        val result = useCase.exportSubtitlesToSrt("lec1", out)
        assertTrue(result.isSuccess)
        val content = java.io.File(out).readText()
        assertTrue(content.contains("01:01:01,500 --> 01:01:02,000"))
    }
}
