package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.ai.AiAnalysisResult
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
 * Markdown 笔记导出。
 *
 * 重点锁两件事：① 拼出来的 Markdown 结构（AI 有/无、字幕排序、时间戳格式）；
 * ② 没内容时不能导出空文件。落盘走 ScopedStorageDataSource，用 mock 隔离
 * MediaStore（JVM 单测里没有 ContentResolver）。
 */
class ExportNotesUseCaseTest {

    private lateinit var lectureRepo: ILectureRepo
    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var aiResultRepo: IAiResultRepo
    private lateinit var storage: ScopedStorageDataSource
    private lateinit var useCase: ExportNotesUseCase

    @Before
    fun setUp() {
        lectureRepo = mockk()
        subtitleRepo = mockk()
        aiResultRepo = mockk()
        storage = mockk(relaxed = true)
        useCase = ExportNotesUseCase(lectureRepo, subtitleRepo, aiResultRepo, storage)
    }

    private fun session(title: String = "线性代数 · 第三讲", durationMs: Long = 5_400_000L) =
        LectureSession(
            lectureId = "lec1",
            title = title,
            durationMs = durationMs,
            startTime = 1_766_000_000_000L,
            endTime = 1_766_005_400_000L,
            audioPath = "/data/a.aac",
            videoPath = null,
            imageCount = 12,
            summaryText = null,
            isCompleted = true,
            isVideoGenerated = false,
            processingStatus = LectureSession.ProcessingStatus.COMPLETED,
            processingProgress = 100,
            processingStage = "",
            processingStageDetail = "",
            lastError = "",
            errorCode = 0,
            createTime = 0L
        )

    private fun subtitle(startMs: Long, text: String, speaker: String = "") = Subtitle(
        subtitleId = "s_$startMs",
        lectureId = "lec1",
        text = text,
        startTimeMs = startMs,
        endTimeMs = startMs + 2000L,
        confidence = 0.9f,
        orderIndex = 0,
        createTime = 0L,
        speakerLabel = speaker
    )

    @Test
    fun `无 AI 结果时只导标题与逐字稿`() {
        val md = LectureNotesFormatter.build(
            session = session(),
            subtitles = listOf(subtitle(3000L, "今天讲矩阵")),
            analysis = null
        )
        assertTrue(md.startsWith("# 线性代数 · 第三讲"))
        assertTrue(md.contains("时长 1 小时 30 分"))
        assertTrue(md.contains("字幕 1 条"))
        assertTrue(md.contains("## 逐字稿"))
        assertTrue(md.contains("- **00:03** 今天讲矩阵"))
        assertFalse("没有 AI 结果就不该出现摘要标题", md.contains("## 摘要"))
    }

    @Test
    fun `有 AI 结果时输出摘要 重点 关键词三节`() {
        val md = LectureNotesFormatter.build(
            session = session(),
            subtitles = listOf(subtitle(0L, "第一句")),
            analysis = AiAnalysisResult(
                summary = "本讲介绍矩阵的秩。",
                keyPoints = listOf("秩的定义", "秩的求法"),
                keywords = listOf("矩阵", "秩")
            )
        )
        assertTrue(md.contains("## 摘要"))
        assertTrue(md.contains("本讲介绍矩阵的秩。"))
        assertTrue(md.contains("1. 秩的定义"))
        assertTrue(md.contains("2. 秩的求法"))
        assertTrue(md.contains("`矩阵` · `秩`"))
        // 逐字稿永远在最后，方便复制粘贴后直接接着记
        assertTrue(md.indexOf("## 逐字稿") > md.indexOf("## 关键词"))
    }

    @Test
    fun `逐字稿按开始时间排序且跨小时时间戳正确`() {
        val md = LectureNotesFormatter.build(
            session = session(),
            subtitles = listOf(
                subtitle(3_723_000L, "后一句"),
                subtitle(5_000L, "前一句")
            ),
            analysis = null
        )
        assertTrue(md.indexOf("前一句") < md.indexOf("后一句"))
        assertTrue(md.contains("- **00:05** 前一句"))
        assertTrue(md.contains("- **1:02:03** 后一句"))
    }

    @Test
    fun `说话人标签以粗体方括号前缀输出`() {
        val md = LectureNotesFormatter.build(
            session = session(),
            subtitles = listOf(subtitle(1000L, "大家好", speaker = "speaker_0")),
            analysis = null
        )
        assertTrue(md.contains("- **00:01** **【speaker_0】** 大家好"))
    }

    @Test
    fun `空字幕时给出占位而不是空段落`() {
        val md = LectureNotesFormatter.build(
            session = session(),
            subtitles = emptyList(),
            analysis = AiAnalysisResult(summary = "只有摘要")
        )
        assertTrue(md.contains("_（这场讲座还没有生成字幕）_"))
    }

    @Test
    fun `导出成功返回保存路径`() = runTest {
        coEvery { lectureRepo.getSessionById("lec1") } returns Result.success(session())
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns listOf(subtitle(0L, "内容"))
        coEvery { aiResultRepo.getLatestAnalysis("lec1") } returns null
        coEvery { storage.buildNotesDisplayName("线性代数 · 第三讲") } returns "讲忆_线性代数_第三讲_1.md"
        coEvery { storage.saveTextToDownloads(any(), any()) } returns "Download/讲忆/讲忆_线性代数_第三讲_1.md"

        val result = useCase.export("lec1")

        assertTrue(result.isSuccess)
        assertEquals("Download/讲忆/讲忆_线性代数_第三讲_1.md", result.data)
        coVerify { storage.saveTextToDownloads("讲忆_线性代数_第三讲_1.md", match { it.contains("内容") }) }
    }

    @Test
    fun `既无字幕也无 AI 结果时拒绝导出空文件`() = runTest {
        coEvery { lectureRepo.getSessionById("lec1") } returns Result.success(session())
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns emptyList()
        coEvery { aiResultRepo.getLatestAnalysis("lec1") } returns null

        val result = useCase.export("lec1")

        assertFalse(result.isSuccess)
        assertEquals(400, result.errorCode)
        coVerify(exactly = 0) { storage.saveTextToDownloads(any(), any()) }
    }

    @Test
    fun `写下载目录失败时返回失败而不是假成功`() = runTest {
        coEvery { lectureRepo.getSessionById("lec1") } returns Result.success(session())
        coEvery { subtitleRepo.getSubtitlesByLectureId("lec1") } returns listOf(subtitle(0L, "内容"))
        coEvery { aiResultRepo.getLatestAnalysis("lec1") } returns null
        coEvery { storage.buildNotesDisplayName(any()) } returns "notes.md"
        coEvery { storage.saveTextToDownloads(any(), any()) } returns null

        val result = useCase.export("lec1")

        assertFalse(result.isSuccess)
        assertEquals(500, result.errorCode)
    }
}
