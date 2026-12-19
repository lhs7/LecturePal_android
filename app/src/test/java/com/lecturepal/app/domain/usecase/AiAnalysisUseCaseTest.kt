package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.data.ai.ClaudeAiProvider
import com.lecturepal.app.data.ai.GeminiAiProvider
import com.lecturepal.app.data.ai.OpenAiProvider
import com.lecturepal.app.data.ai.SenseNovaProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 锁定 AiAnalysisUseCase 的 provider 选择逻辑。
 *
 * 🔴 这里是历史 bug 区：此前未实现的 provider（DeepSeek/Qwen/智谱等）会在
 * providerFor() 里被误映射到 openAiProvider——用户选"DeepSeek"实际存的是
 * OpenAI 的 key、发的是 OpenAI 的地址。现用单测锁死：
 *   - 未实现的 providerType → analyzeWithProvider / testConnection 返回失败"暂未实现"
 *   - getActiveProviderType 按配置优先级返回，全部未配置时回退 OPEN_AI
 *
 * 三个 Provider 是具体类（非接口），用 mockk 放松 mock——只需 stub isConfigured，
 * 其余方法调用不会发生（未实现的分支在触达 provider 前就返回了）。
 */
class AiAnalysisUseCaseTest {

    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var aiResultRepo: IAiResultRepo
    private lateinit var encryptedPrefs: EncryptedPrefsManager
    private lateinit var openAi: OpenAiProvider
    private lateinit var claude: ClaudeAiProvider
    private lateinit var gemini: GeminiAiProvider
    private lateinit var senseNova: SenseNovaProvider

    private lateinit var useCase: AiAnalysisUseCase

    @Before
    fun setUp() {
        subtitleRepo = mockk(relaxed = true)
        lectureRepo = mockk(relaxed = true)
        aiResultRepo = mockk(relaxed = true)
        encryptedPrefs = mockk(relaxed = true)
        openAi = mockk(relaxed = true)
        claude = mockk(relaxed = true)
        gemini = mockk(relaxed = true)
        senseNova = mockk(relaxed = true)
        useCase = AiAnalysisUseCase(
            subtitleRepo, lectureRepo, aiResultRepo, encryptedPrefs,
            openAi, claude, gemini, senseNova
        )
    }

    // ---- providerFor：未实现的 provider 不得误映射 ----

    @Test
    fun `analyzeWithProvider 未实现的 provider 返回暂未实现`() = runTest {
        val result = useCase.analyzeWithProvider("lec1", AiProviderType.DEEPSEEK)
        assertFalse(result.isSuccess)
        assertEquals(400, result.errorCode)
        assertTrue(result.message.contains("暂未实现"))
    }

    @Test
    fun `testConnection 未实现的 provider 返回暂未实现`() = runTest {
        val result = useCase.testConnection(AiProviderType.QWEN)
        assertFalse(result.isSuccess)
        assertTrue(result.message.contains("暂未实现"))
    }

    @Test
    fun `所有未实现枚举都返回暂未实现`() = runTest {
        val unimplemented = AiProviderType.entries.filter { !it.isImplemented }
        // 防止将来误改 isImplemented 让这个守卫失效
        assertTrue(unimplemented.isNotEmpty())
        unimplemented.forEach { type ->
            val result = useCase.analyzeWithProvider("lec1", type)
            assertFalse("未实现 provider $type 不应成功", result.isSuccess)
            assertTrue(result.message.contains("暂未实现"))
        }
    }

    @Test
    fun `仅 SenseNova 配置时返回 SENSENOVA`() {
        every { openAi.isConfigured } returns false
        every { claude.isConfigured } returns false
        every { gemini.isConfigured } returns false
        every { senseNova.isConfigured } returns true
        assertEquals(AiProviderType.SENSENOVA, useCase.getActiveProviderType())
        assertTrue(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `SENSENOVA 已实现 不会返回暂未实现`() = runTest {
        // relaxed mock 的 isConfigured 为 false → 应该在「未配置」处停下，
        // 绝不能落到 providerFor 的 else 分支（那说明枚举没接上实现）。
        val result = useCase.analyzeWithProvider("lec1", AiProviderType.SENSENOVA)
        assertFalse(result.isSuccess)
        assertFalse(result.message.contains("暂未实现"))
        assertTrue(result.message.contains("请先配置"))
    }

    // ---- getActiveProviderType：按配置优先级，全未配置回退 OPEN_AI ----

    @Test
    fun `全部未配置时 getActiveProviderType 回退 OPEN_AI`() {
        every { openAi.isConfigured } returns false
        every { claude.isConfigured } returns false
        every { gemini.isConfigured } returns false
        assertEquals(AiProviderType.OPEN_AI, useCase.getActiveProviderType())
        assertFalse(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `仅 OpenAI 配置时返回 OPEN_AI`() {
        every { openAi.isConfigured } returns true
        every { claude.isConfigured } returns false
        every { gemini.isConfigured } returns false
        assertEquals(AiProviderType.OPEN_AI, useCase.getActiveProviderType())
        assertTrue(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `OpenAI 和 Claude 都配置时优先 OpenAI`() {
        every { openAi.isConfigured } returns true
        every { claude.isConfigured } returns true
        every { gemini.isConfigured } returns false
        assertEquals(AiProviderType.OPEN_AI, useCase.getActiveProviderType())
    }

    @Test
    fun `仅 Claude 配置时返回 CLAUDE`() {
        every { openAi.isConfigured } returns false
        every { claude.isConfigured } returns true
        every { gemini.isConfigured } returns false
        assertEquals(AiProviderType.CLAUDE, useCase.getActiveProviderType())
    }

    @Test
    fun `仅 Gemini 配置时返回 GEMINI`() {
        every { openAi.isConfigured } returns false
        every { claude.isConfigured } returns false
        every { gemini.isConfigured } returns true
        assertEquals(AiProviderType.GEMINI, useCase.getActiveProviderType())
    }
}
