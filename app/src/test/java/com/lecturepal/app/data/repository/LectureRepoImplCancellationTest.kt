package com.lecturepal.app.data.repository

import android.content.Context
import com.lecturepal.app.core.DispatcherProvider
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.dao.AiResultDao
import com.lecturepal.app.data.local.dao.LectureSessionDao
import com.lecturepal.app.domain.model.LectureSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 锁定 LectureRepoImpl 的取消语义。
 *
 * 取消（页面退出、Worker 被停）不是数据库错误：必须原样抛出，不得包装成
 * 「查询失败 / 保存失败 / 更新失败 / 删除失败」，也不得返回 Result.failure。
 * 用例都在 DAO 的真实挂起点上取消（stub 内先 cancel 当前协程，再 awaitCancellation）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LectureRepoImplCancellationTest {

    private lateinit var database: LectureDatabase
    private lateinit var dao: LectureSessionDao
    private lateinit var aiResultDao: AiResultDao
    private lateinit var repo: LectureRepoImpl

    /** 被测协程，由 DAO stub 在挂起点上取消 */
    private lateinit var job: Job

    @Before
    fun setUp() {
        dao = mockk(relaxed = true)
        aiResultDao = mockk(relaxed = true)
        database = mockk(relaxed = true)
        every { database.lectureSessionDao() } returns dao
        every { database.aiResultDao() } returns aiResultDao

        // 仓库层的取消语义与调度器无关，用 Unconfined 让 withContext 内联执行，
        // 这样 stub 里的取消一定在同一个调用栈上抛出
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
        }
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns File(System.getProperty("java.io.tmpdir") ?: ".")
        repo = LectureRepoImpl(database, dispatchers, context)
    }

    /** 在真实挂起点上取消：先取消当前协程，再挂起等它抛出取消异常 */
    private suspend fun cancelHere(): Nothing {
        job.cancel()
        awaitCancellation()
    }

    private suspend fun <T> TestScope.runAndCancel(call: suspend () -> T): T? {
        var result: T? = null
        job = launch { result = call() }
        advanceUntilIdle()
        job.join()
        assertTrue("取消必须向上传播", job.isCancelled)
        return result
    }

    @Test
    fun getSessionById_cancellationPropagates() = runTest {
        coEvery { dao.getSessionById(any()) } coAnswers { cancelHere() }

        val result = runAndCancel { repo.getSessionById(LECTURE_ID) }

        assertNull("取消不得返回 Result（尤其不能是「数据库查询失败」）", result)
    }

    @Test
    fun saveSession_cancellationPropagates() = runTest {
        coEvery { dao.upsertSession(any()) } coAnswers { cancelHere() }

        val result = runAndCancel { repo.saveSession(session()) }

        assertNull("取消不得返回「保存失败」", result)
    }

    @Test
    fun updateProcessingState_cancellationPropagates() = runTest {
        coEvery {
            dao.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } coAnswers { cancelHere() }

        val result = runAndCancel {
            repo.updateProcessingState(LECTURE_ID, status = LectureSession.ProcessingStatus.IN_PROGRESS)
        }

        assertNull("取消不得返回「更新失败」", result)
    }

    @Test
    fun getInterruptedSessions_cancellationPropagates() = runTest {
        coEvery { dao.getInterruptedSessions() } coAnswers { cancelHere() }

        val result = runAndCancel { repo.getInterruptedSessions() }

        assertNull("恢复查询被取消时不得返回「查询失败」", result)
    }

    @Test
    fun deleteSessionWithFiles_cancellationDoesNotDeleteRows() = runTest {
        // 取消发生在「读会话行」这一步：DB 行与 ai_results 都还没动
        coEvery { dao.getSessionById(any()) } coAnswers { cancelHere() }

        val result = runAndCancel { repo.deleteSessionWithFiles(LECTURE_ID) }

        assertNull("取消不得返回「删除失败」", result)
        coVerify(exactly = 0) { dao.deleteSessionById(any()) }
        coVerify(exactly = 0) { aiResultDao.deleteResultsByLectureId(any()) }
    }

    @Test
    fun getSessionById_businessErrorStillReturnsFailure() = runTest {
        coEvery { dao.getSessionById(any()) } throws RuntimeException("db closed")

        val result = repo.getSessionById(LECTURE_ID)

        assertFalse("数据库异常仍必须返回失败", result.isSuccess)
        assertEquals(500, result.errorCode)
        assertTrue(
            "失败原因必须指明是数据库查询，实际: ${result.message}",
            result.message.contains("数据库查询失败")
        )
    }

    private fun session() = LectureSession(
        lectureId = LECTURE_ID,
        title = "12月25日 10:00 的讲座",
        durationMs = 0L,
        startTime = 0L,
        endTime = 0L,
        audioPath = "",
        videoPath = null,
        imageCount = 0,
        summaryText = null,
        isCompleted = false,
        isVideoGenerated = false,
        processingStatus = LectureSession.ProcessingStatus.PENDING,
        processingProgress = 0,
        processingStage = LectureSession.ProcessingStatus.PENDING,
        processingStageDetail = "",
        lastError = "",
        errorCode = 0,
        createTime = 0L
    )

    private companion object {
        const val LECTURE_ID = "lecture-repo-cancel"
    }
}
