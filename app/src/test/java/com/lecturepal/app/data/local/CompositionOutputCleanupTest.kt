package com.lecturepal.app.data.local

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 会话目录里「上一轮合成产物」的识别。
 *
 * 真机事故（2026-12-17，vivo V2057A）：同一个会话目录里堆了三份
 * `slideshow_<ts>.mp4`（5.47MB × 3）。原因是清理逻辑只删 `final_` 前缀，
 * 而**没有字幕的讲座根本不跑 Pass 2**，`finalPath` 就是 Pass 1 的
 * `slideshow_*.mp4` —— 于是每重合一次就多留一份，谁也删不掉。
 */
class CompositionOutputCleanupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `成片与幻灯片中间产物都算旧产物`() {
        assertTrue(ScopedStorageDataSource.isStaleCompositionOutput("final_1797520216170.mp4"))
        assertTrue(ScopedStorageDataSource.isStaleCompositionOutput("slideshow_1797520201854.mp4"))
    }

    @Test
    fun `原始素材绝不参与清理`() {
        assertFalse(ScopedStorageDataSource.isStaleCompositionOutput("video_1797520186990.mp4"))
        assertFalse(ScopedStorageDataSource.isStaleCompositionOutput("audio_1797520186821.aac"))
        assertFalse(ScopedStorageDataSource.isStaleCompositionOutput("image_1797520192006.jpg"))
    }

    @Test
    fun `只有 mp4 才算，同前缀的其它文件不动`() {
        assertFalse(ScopedStorageDataSource.isStaleCompositionOutput("slideshow_notes.txt"))
        assertFalse(ScopedStorageDataSource.isStaleCompositionOutput("final_"))
    }

    @Test
    fun `无字幕重合后只留下本次产物`() {
        val dir = tempFolder.newFolder("legacy")
        val keep = File(dir, "slideshow_1797520873193.mp4").apply { writeText("new") }
        File(dir, "slideshow_1797520201854.mp4").writeText("old1")
        File(dir, "slideshow_1797520216170.mp4").writeText("old2")
        File(dir, "final_1797500000000.mp4").writeText("old3")
        val video = File(dir, "video_1797520186990.mp4").apply { writeText("raw") }
        val audio = File(dir, "audio_1797520186821.aac").apply { writeText("raw") }

        // 与 Media3ComposeDataSource.cleanupOldFinals 相同的判据
        dir.listFiles()
            ?.filter {
                it.isFile &&
                    ScopedStorageDataSource.isStaleCompositionOutput(it.name) &&
                    it.absolutePath != keep.absolutePath
            }
            ?.forEach { it.delete() }

        assertEquals(
            "会话目录里应只剩本次产物 + 原始素材",
            listOf("audio_1797520186821.aac", "slideshow_1797520873193.mp4", "video_1797520186990.mp4"),
            dir.listFiles()!!.map { it.name }.sorted()
        )
        assertTrue(keep.exists() && video.exists() && audio.exists())
    }
}
