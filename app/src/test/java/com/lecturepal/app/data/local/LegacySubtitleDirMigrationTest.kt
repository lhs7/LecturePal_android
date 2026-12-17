package com.lecturepal.app.data.local

import android.content.Context
import com.lecturepal.app.data.local.dao.LectureSessionDao
import com.lecturepal.app.data.local.entity.LectureSessionEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 旧共享字幕目录 `files/subtitles/` 的搬迁。
 *
 * 这里锁的是**顺序**：先复制 → 再写 DB → 最后删旧文件。
 * 反过来（先删/先 rename 再写库）一旦 DB 写失败就是永久死链，
 * 字幕在播放器里再也出不来，而用户看不出发生了什么。
 */
class LegacySubtitleDirMigrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var root: File
    private lateinit var legacyDir: File
    private lateinit var dao: LectureSessionDao
    private lateinit var migration: LegacySubtitleDirMigration

    @Before
    fun setUp() {
        root = tempFolder.newFolder("files")
        legacyDir = File(root, "subtitles").apply { mkdirs() }

        val context = mockk<Context>()
        every { context.filesDir } returns root

        dao = mockk()
        val database = mockk<LectureDatabase>()
        every { database.lectureSessionDao() } returns dao

        val storage = mockk<ScopedStorageDataSource>()
        every { storage.createSubtitleFile(any(), any()) } answers {
            val lectureId = firstArg<String>()
            val extension = secondArg<String>()
            File(root, "lecture/$lectureId").apply { mkdirs() }.resolve("subtitles.$extension")
        }

        migration = LegacySubtitleDirMigration(context, database, storage)
    }

    private fun session(id: String, srt: String? = null, vtt: String? = null) = LectureSessionEntity(
        lectureId = id,
        title = "线性代数",
        durationMs = 0L,
        startTime = 0L,
        endTime = 0L,
        audioPath = "",
        videoPath = null,
        imageCount = 0,
        summaryText = null,
        isCompleted = true,
        isVideoGenerated = false,
        subtitleSrtPath = srt,
        subtitleVttPath = vtt
    )

    private fun legacyFile(name: String, content: String = "x"): File =
        File(legacyDir, name).apply { writeText(content) }

    @Test
    fun `旧字幕搬进会话目录并改写 DB 路径`() = runTest {
        val srt = legacyFile("lecture_abcd1234.srt")
        val vtt = legacyFile("lecture_abcd1234.vtt")
        coEvery { dao.getSessionsWithLegacySubtitlePaths() } returns
            listOf(session("lec1", srt.absolutePath, vtt.absolutePath))
        coEvery { dao.updateSubtitlePaths(any(), any(), any()) } returns Unit

        migration.migrateIfNeeded()

        val newSrt = File(root, "lecture/lec1/subtitles.srt")
        val newVtt = File(root, "lecture/lec1/subtitles.vtt")
        assertTrue("SRT 应落到会话目录", newSrt.exists())
        assertTrue("VTT 应落到会话目录", newVtt.exists())
        assertFalse("旧 SRT 应删掉", srt.exists())
        assertFalse("旧 VTT 应删掉", vtt.exists())
        assertFalse("旧目录空了应删除", legacyDir.exists())
        coVerify { dao.updateSubtitlePaths("lec1", newSrt.absolutePath, newVtt.absolutePath) }
    }

    @Test
    fun `DB 更新失败时撤掉新文件并保留旧文件`() = runTest {
        val srt = legacyFile("lecture_abcd1234.srt")
        coEvery { dao.getSessionsWithLegacySubtitlePaths() } returns
            listOf(session("lec1", srt.absolutePath, null))
        coEvery { dao.updateSubtitlePaths(any(), any(), any()) } throws IllegalStateException("db locked")

        migration.migrateIfNeeded()

        assertTrue("旧文件必须留着（DB 还指着它）", srt.exists())
        assertFalse("复制出来的新文件要撤掉", File(root, "lecture/lec1/subtitles.srt").exists())
        assertTrue("旧目录不能被当成残留清空", legacyDir.isDirectory)
    }

    @Test
    fun `旧目录里没有 DB 引用的残留会被清掉`() = runTest {
        val orphan = legacyFile("lecture_dead.srt")
        coEvery { dao.getSessionsWithLegacySubtitlePaths() } returns emptyList()

        migration.migrateIfNeeded()

        assertFalse(orphan.exists())
        assertFalse(legacyDir.exists())
    }

    @Test
    fun `新布局的会话完全不动`() = runTest {
        // 行还在表里（理论上不该被这个查询命中），但路径已经在会话目录
        val inSession = File(root, "lecture/lec1").apply { mkdirs() }.resolve("subtitles.srt")
            .apply { writeText("WEBVTT") }
        coEvery { dao.getSessionsWithLegacySubtitlePaths() } returns
            listOf(session("lec1", inSession.absolutePath, null))

        migration.migrateIfNeeded()

        assertTrue(inSession.exists())
        coVerify(exactly = 0) { dao.updateSubtitlePaths(any(), any(), any()) }
    }

    @Test
    fun `没有旧目录时不查库`() = runTest {
        legacyDir.deleteRecursively()

        migration.migrateIfNeeded()

        coVerify(exactly = 0) { dao.getSessionsWithLegacySubtitlePaths() }
    }
}
