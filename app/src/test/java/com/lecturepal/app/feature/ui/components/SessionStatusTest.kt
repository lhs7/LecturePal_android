package com.lecturepal.app.feature.ui.components

import com.lecturepal.app.domain.model.LectureSession
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 首页列表行的状态口径。
 *
 * 真机问题（2026-12-21）：详情页改成「先问磁盘」之后，首页卡片仍只按库表字段判，
 * 于是同一场讲座在首页写「已合成」、点进去写「视频丢失」。
 */
class SessionStatusTest {

    private fun session(
        videoPath: String?,
        status: String = LectureSession.ProcessingStatus.COMPLETED,
        videoGenerated: Boolean = true
    ) = LectureSession(
        lectureId = "lec-1",
        title = "12月21日 10:00 的讲座",
        durationMs = 60_000L,
        startTime = 0L,
        endTime = 60_000L,
        audioPath = "/data/files/lecture/lec-1/audio_1.aac",
        videoPath = videoPath,
        imageCount = 3,
        summaryText = null,
        isCompleted = true,
        isVideoGenerated = videoGenerated,
        processingStatus = status,
        processingProgress = 100,
        processingStage = "完成",
        processingStageDetail = "",
        lastError = "",
        errorCode = 0,
        createTime = 0L
    )

    @Test
    fun `文件丢了就写视频丢失，哪怕库表说已合成`() {
        val s = sessionStatus(session("/x/final_1.mp4"), videoMissing = true)
        assertEquals("视频丢失", s.label)
        assertEquals(ChipTone.Error, s.tone)
    }

    @Test
    fun `文件还在时保持已合成`() {
        val s = sessionStatus(session("/x/final_1.mp4"), videoMissing = false)
        assertEquals("已合成", s.label)
        assertEquals(ChipTone.Success, s.tone)
    }

    @Test
    fun `库表没有视频路径时不因缺失标记误判`() {
        // 没录到 / 没合成 = 待合成，不是「丢失」
        assertEquals("待合成", sessionStatus(session(null)).label)
    }

    @Test
    fun `原始录像丢了就不写待合成——合成按钮其实已经没东西可用`() {
        val raw = session("/x/video_1.mp4")   // 不是合成产物
        assertEquals("待合成", sessionStatus(raw).label)
        assertEquals("视频丢失", sessionStatus(raw, videoMissing = true).label)
    }

    @Test
    fun `处理中的会话不受缺失标记影响`() {
        val processing = session(null, LectureSession.ProcessingStatus.IN_PROGRESS, videoGenerated = false)
        assertEquals("处理中", sessionStatus(processing, videoMissing = true).label)
    }

    @Test
    fun `处理失败优先于缺失`() {
        val failed = session(null, LectureSession.ProcessingStatus.FAILED, videoGenerated = false)
        assertEquals("处理失败", sessionStatus(failed, videoMissing = true).label)
    }
}
