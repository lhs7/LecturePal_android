package com.lecturepal.app.domain.model

import com.lecturepal.app.data.local.ScopedStorageDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「这条会话的视频算不算合成好了」的口径。
 *
 * 真机问题（2026-12-21）：没有字幕的讲座合成完，成品是 Pass 1 的
 * `slideshow_<ts>.mp4`（Pass 2 不跑），而 `isComposedVideo` 当时只认 `final_`——
 * 于是详情页状态卡写「视频 待合成」、旁边「音频 已生成」、按钮写「播放原始录像」，
 * 明明能播却处处说没合成。清理逻辑（`isStaleCompositionOutput`）早就认两个前缀了，
 * 界面却认不得，两者必须共用一个判据。
 */
class LectureSessionCompositionTest {

    private fun session(videoPath: String?) = LectureSession(
        lectureId = "lec-1",
        title = "12月21日 10:00 的讲座",
        durationMs = 60_000L,
        startTime = 0L,
        endTime = 60_000L,
        audioPath = "/data/files/lecture/lec-1/audio_1797520186821.aac",
        videoPath = videoPath,
        imageCount = 3,
        summaryText = null,
        isCompleted = true,
        // 录制成功即为 true——它说的是「有摄像头录像」，不是「合成好了」
        isVideoGenerated = videoPath != null,
        processingStatus = LectureSession.ProcessingStatus.COMPLETED,
        processingProgress = 100,
        processingStage = "完成",
        processingStageDetail = "",
        lastError = "",
        errorCode = 0,
        createTime = 0L
    )

    @Test
    fun `有字幕的成片算已合成`() {
        assertTrue(session("/data/files/lecture/lec-1/final_1797520216170.mp4").isComposedVideo)
    }

    @Test
    fun `没有字幕时 slideshow 就是成品，也算已合成`() {
        assertTrue(session("/data/files/lecture/lec-1/slideshow_1797520201854.mp4").isComposedVideo)
    }

    @Test
    fun `原始摄像头录像不算合成`() {
        assertFalse(session("/data/files/lecture/lec-1/video_1797520186990.mp4").isComposedVideo)
    }

    @Test
    fun `没有视频文件不算合成`() {
        assertFalse(session(null).isComposedVideo)
        assertFalse(session("").isComposedVideo)
    }

    @Test
    fun `前缀判据只认两个产物前缀且必须是 mp4`() {
        assertTrue(LectureSession.isCompositionOutputName("final_1.mp4"))
        assertTrue(LectureSession.isCompositionOutputName("slideshow_1.mp4"))
        assertFalse(LectureSession.isCompositionOutputName("video_1.mp4"))
        assertFalse(LectureSession.isCompositionOutputName("audio_1.aac"))
        assertFalse(LectureSession.isCompositionOutputName("image_1.jpg"))
        assertFalse(LectureSession.isCompositionOutputName("slideshow_notes.txt"))
        assertFalse(LectureSession.isCompositionOutputName("final_"))
        assertFalse(LectureSession.isCompositionOutputName(null))
    }

    /**
     * 界面口径与清理口径必须是同一个函数。
     *
     * 两边各写一份时，只要有一边被改（历史上正是清理先加了 `slideshow_`、
     * 状态卡没跟上），就会出现「文件留着没人删 + 界面说没合成」。
     */
    @Test
    fun `状态判据与旧产物清理判据完全一致`() {
        val names = listOf(
            "final_1797520216170.mp4",
            "slideshow_1797520201854.mp4",
            "video_1797520186990.mp4",
            "audio_1797520186821.aac",
            "image_1797520192006.jpg",
            "slideshow_notes.txt",
            "final_"
        )
        names.forEach { name ->
            assertEquals(
                "两个判据对 $name 的说法不一致",
                LectureSession.isCompositionOutputName(name),
                ScopedStorageDataSource.isStaleCompositionOutput(name)
            )
        }
    }
}
