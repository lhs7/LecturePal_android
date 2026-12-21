package com.lecturepal.app.domain.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 「库里记的路径」与「磁盘上真有这个文件」是两件事。
 *
 * 真机证据（2026-12-21）：2026-12-20 的恢复只带回了 DB 行 + 图片 + 字幕，
 * 6 场里 5 场的音频与录像文件全没了，而状态卡照字段写「音频 已生成」。
 */
class MediaFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `空路径不算丢失——那是从没录到`() {
        assertFalse(isMediaFileMissing(null))
        assertFalse(isMediaFileMissing(""))
        assertFalse(isMediaFileMissing("   "))
    }

    @Test
    fun `文件在磁盘上时不算丢失`() {
        val file = tmp.newFile("audio_1.aac")
        file.writeBytes(ByteArray(128))
        assertTrue(isMediaFileMissing(file.absolutePath).not())
    }

    @Test
    fun `文件不存在时算丢失`() {
        assertTrue(isMediaFileMissing(File(tmp.root, "final_1.mp4").absolutePath))
    }

    @Test
    fun `0 字节的空壳文件也算丢失——exists 为 true 但播不了`() {
        val file = tmp.newFile("video_1.mp4")
        assertTrue(isMediaFileMissing(file.absolutePath))
    }
}
