package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.repository.ICaptureImageRepo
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
 * LectureManageUseCase 的结果映射逻辑。
 * 重点：不存在的会话要映射成 404 而非透传底层结果；列表接口 null 要降级为空列表。
 */
class LectureManageUseCaseTest {

    private lateinit var lectureRepo: ILectureRepo
    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var captureImageRepo: ICaptureImageRepo
    private lateinit var useCase: LectureManageUseCase

    @Before
    fun setUp() {
        lectureRepo = mockk()
        subtitleRepo = mockk()
        captureImageRepo = mockk()
        useCase = LectureManageUseCase(lectureRepo, subtitleRepo, captureImageRepo)
    }

    @Test
    fun `getSessionById 存在时返回成功`() = runTest {
        val session = mockk<LectureSession>()
        coEvery { lectureRepo.getSessionById("id1") } returns Result.success(session)
        val result = useCase.getSessionById("id1")
        assertTrue(result.isSuccess)
        assertEquals(session, result.data)
    }

    @Test
    fun `getSessionById 不存在时映射为 404`() = runTest {
        coEvery { lectureRepo.getSessionById("missing") } returns Result.failure(0, "底层错误")
        val result = useCase.getSessionById("missing")
        assertFalse(result.isSuccess)
        assertEquals(404, result.errorCode)
    }

    @Test
    fun `updateSessionTitle 会话存在时更新并保存`() = runTest {
        val original = testSession("id1", "旧标题")
        coEvery { lectureRepo.getSessionById("id1") } returns Result.success(original)
        coEvery { lectureRepo.saveSession(any()) } returns Result.success()

        val result = useCase.updateSessionTitle("id1", "新标题")

        assertTrue(result.isSuccess)
        assertEquals("新标题", result.data?.title)
        // 验证确实用新标题保存了
        coVerify { lectureRepo.saveSession(match { it.title == "新标题" }) }
    }

    @Test
    fun `updateSessionTitle 会话不存在时返回 404 且不保存`() = runTest {
        coEvery { lectureRepo.getSessionById("missing") } returns Result.failure(0, "x")
        val result = useCase.updateSessionTitle("missing", "标题")
        assertFalse(result.isSuccess)
        assertEquals(404, result.errorCode)
        coVerify(exactly = 0) { lectureRepo.saveSession(any()) }
    }

    @Test
    fun `getProcessingSessions 底层返回 null 时降级为空列表`() = runTest {
        coEvery { lectureRepo.getProcessingSessions() } returns Result.success(null)
        val result = useCase.getProcessingSessions()
        assertTrue(result.isSuccess)
        assertEquals(emptyList<LectureSession>(), result.data)
    }

    @Test
    fun `getFailedSessions 返回底层列表`() = runTest {
        val list = listOf(testSession("a", "A"), testSession("b", "B"))
        coEvery { lectureRepo.getFailedSessions() } returns Result.success(list)
        val result = useCase.getFailedSessions()
        assertTrue(result.isSuccess)
        assertEquals(2, result.data?.size)
    }

    @Test
    fun `deleteSession 成功`() = runTest {
        coEvery { lectureRepo.deleteSession("id1") } returns Result.success()
        val result = useCase.deleteSession("id1")
        assertTrue(result.isSuccess)
        coVerify { lectureRepo.deleteSession("id1") }
    }

    @Test
    fun `deleteSession 抛异常时返回 500`() = runTest {
        coEvery { lectureRepo.deleteSession("boom") } throws RuntimeException("db locked")
        val result = useCase.deleteSession("boom")
        assertFalse(result.isSuccess)
        assertEquals(500, result.errorCode)
    }

    /** 构造一个最小合法的 LectureSession（必填字段给占位值），避免 mock data class。 */
    private fun testSession(id: String, title: String) = LectureSession(
        lectureId = id,
        title = title,
        durationMs = 0L,
        startTime = 0L,
        endTime = 0L,
        audioPath = "",
        videoPath = null,
        imageCount = 0,
        summaryText = null,
        isCompleted = false,
        isVideoGenerated = false,
        processingStatus = "",
        processingProgress = 0,
        processingStage = "",
        processingStageDetail = "",
        lastError = "",
        errorCode = 0,
        createTime = 0L
    )
}

