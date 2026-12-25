package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.ai.AiProviderRegistry
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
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
 * 锁定 AiAnalysisUseCase 的取消语义。
 *
 * 取消（页面退出、Worker 被停）与「分析失败」是两件事：取消必须原样抛出，
 * 不得写 aiState=FAILED、不得返回 Result.failure、不得落库覆盖上一次成功的结果。
 * 所有用例都在真实挂起点上取消（stub 内先 cancel 当前协程，再 awaitCancellation），
 * 不是构造一个 CancellationException 对象丢给被测代码。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AiAnalysisUseCaseCancellationTest {

    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var aiResultRepo: IAiResultRepo
    private lateinit var encryptedPrefs: EncryptedPrefsManager
    private val providers = mutableMapOf<AiProviderType, AiProvider>()

    private lateinit var useCase: AiAnalysisUseCase

    /** updateProcessingState 的调用记录：[id, status, progress, stage, stageDetail, transcriptionState, aiState] */
    private val stateUpdates = mutableListOf<List<Any?>>()

    /** 被测协程，由 stub 在挂起点上取消 */
    private lateinit var job: Job

    @Before
    fun setUp() {
        subtitleRepo = mockk(relaxed = true)
        lectureRepo = mockk(relaxed = true)
        aiResultRepo = mockk(relaxed = true)
        encryptedPrefs = mockk(relaxed = true)
        AiProviderType.implemented.forEach { type ->
            val provider = mockk<AiProvider>(relaxed = true)
            every { provider.type } returns type
            providers[type] = provider
        }
        useCase = AiAnalysisUseCase(
            subtitleRepo, lectureRepo, aiResultRepo, encryptedPrefs,
            AiProviderRegistry(encryptedPrefs, providers.values.toSet())
        )
        coEvery {
            lectureRepo.updateProcessingState(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            stateUpdates += args.toList()
            Result.success<Unit>()
        }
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

    private fun configuredProvider(type: AiProviderType = AiProviderType.OPEN_AI): AiProvider {
        val provider = providers.getValue(type)
        every { provider.isConfigured } returns true
        return provider
    }

    private fun subtitle() = Subtitle(
        subtitleId = "sub-1",
        lectureId = LECTURE_ID,
        text = "极限的定义",
        startTimeMs = 0L,
        endTimeMs = 1_000L,
        confidence = 0.9f,
        orderIndex = 0,
        createTime = 0L
    )

    @Test
    fun analyzeLecture_cancellationDoesNotWriteFailedState() = runTest {
        val provider = configuredProvider()
        coEvery { subtitleRepo.getSubtitlesByLectureId(any()) } returns listOf(subtitle())
        coEvery { provider.analyze(any()) } coAnswers { cancelHere() }

        val result = runAndCancel { useCase.analyzeLecture(LECTURE_ID) }

        assertNull("取消不得返回 Result，尤其不能是 failure", result)
        assertTrue(
            "取消不得写 aiState=FAILED，实际: $stateUpdates",
            stateUpdates.none { it[6] == LectureSession.ProcessingSubState.FAILED }
        )
        coVerify(exactly = 0) { aiResultRepo.saveAnalysis(any(), any(), any()) }
    }

    @Test
    fun analyzeWithProvider_cancellationPropagates() = runTest {        val provider = configuredProvider()
        coEvery { subtitleRepo.getSubtitlesByLectureId(any()) } returns listOf(subtitle())
        coEvery { provider.analyze(any()) } coAnswers { cancelHere() }

        val result = runAndCancel {
            useCase.analyzeWithProvider(LECTURE_ID, AiProviderType.OPEN_AI)
        }

        assertNull("重新分析被取消时不得返回 failure", result)
        coVerify(exactly = 0) { aiResultRepo.saveAnalysis(any(), any(), any()) }
    }

    @Test
    fun askQuestion_cancellationPropagates() = runTest {
        val provider = configuredProvider()
        coEvery { subtitleRepo.getSubtitlesByLectureId(any()) } returns listOf(subtitle())
        coEvery { provider.askQuestion(any(), any()) } coAnswers { cancelHere() }

        val result = runAndCancel { useCase.askQuestion(LECTURE_ID, "什么是极限？") }

        assertNull("问答被取消时不得返回 failure", result)
    }

    @Test
    fun getAnalysisResult_cancellationPropagates() = runTest {
        coEvery { aiResultRepo.getLatestAnalysis(any()) } coAnswers { cancelHere() }

        val result = runAndCancel { useCase.getAnalysisResult(LECTURE_ID) }

        assertNull("读取结果被取消时不得返回 failure", result)
    }

    @Test
    fun testConnection_cancellationPropagates() = runTest {
        val provider = configuredProvider()
        coEvery { provider.generateSummary(any(), any()) } coAnswers { cancelHere() }

        val result = runAndCancel { useCase.testConnection(AiProviderType.OPEN_AI) }

        assertNull("测试连接被取消时不得显示成连接失败", result)
    }

    @Test
    fun configureProvider_cancellationDoesNotBecomeFailure() = runTest {
        // saveApiKey 是同步调用，取消只可能来自外层作用域（进入/退出 withContext 时），
        // 这个用例锁的是可观察契约：取消不得变成「配置失败」
        every { encryptedPrefs.saveApiKey(any(), any()) } answers {
            job.cancel()
            true
        }

        val result = runAndCancel { useCase.configureProvider(AiProviderType.OPEN_AI, "key") }

        assertNull("保存被取消时不得返回 failure", result)
    }

    @Test
    fun analyzeLecture_businessErrorStillReturnsFailureAndWritesFailedState() = runTest {
        val provider = configuredProvider()
        coEvery { subtitleRepo.getSubtitlesByLectureId(any()) } returns listOf(subtitle())
        coEvery { provider.analyze(any()) } throws IOException("network down")

        val result = useCase.analyzeLecture(LECTURE_ID)

        assertFalse("业务异常必须返回失败", result.isSuccess)
        assertEquals(500, result.errorCode)
        assertTrue(
            "业务异常必须回写 aiState=FAILED，实际: $stateUpdates",
            stateUpdates.any { it[6] == LectureSession.ProcessingSubState.FAILED }
        )
    }

    private companion object {
        const val LECTURE_ID = "lecture-ai-cancel"
    }
}
