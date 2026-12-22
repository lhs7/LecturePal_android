package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.data.ai.AiProviderRegistry
import com.lecturepal.app.domain.ai.AiProvider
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
 * 锁定 AiAnalysisUseCase + AiProviderRegistry 的 provider 选择逻辑。
 *
 * 🔴 这里是历史 bug 区：此前未实现的 provider（DeepSeek/Qwen/智谱等）会在
 * providerFor() 里被误映射到 openAiProvider——用户选"DeepSeek"实际存的是
 * OpenAI 的 key、发的是 OpenAI 的地址。现用单测锁死：
 *   - 未实现的 providerType → analyzeWithProvider / testConnection 返回失败"暂未实现"
 *   - 已实现但没填 Key → "请先配置"，绝不能落到"暂未实现"
 *   - getActiveProviderType 优先设置页保存的厂商，其次按枚举顺序（国产在前），
 *     全部未配置时回退 OPEN_AI
 *
 * 2026-12-22 起厂商由 Hilt 多绑定汇总，测试里用接口 mock 组成同一个 Set，
 * 不再逐个 import 具体 Provider 类——新增厂商不需要回来改这个文件。
 */
class AiAnalysisUseCaseTest {

    private lateinit var subtitleRepo: ISubtitleRepo
    private lateinit var lectureRepo: ILectureRepo
    private lateinit var aiResultRepo: IAiResultRepo
    private lateinit var encryptedPrefs: EncryptedPrefsManager
    private val providerMocks = mutableMapOf<AiProviderType, AiProvider>()

    private lateinit var useCase: AiAnalysisUseCase

    @Before
    fun setUp() {
        subtitleRepo = mockk(relaxed = true)
        lectureRepo = mockk(relaxed = true)
        aiResultRepo = mockk(relaxed = true)
        encryptedPrefs = mockk(relaxed = true)
        // relaxed mock 的 isConfigured 默认 false，与「没填 Key」等价
        AiProviderType.implemented.forEach { type ->
            val provider = mockk<AiProvider>(relaxed = true)
            every { provider.type } returns type
            providerMocks[type] = provider
        }
        val registry = AiProviderRegistry(encryptedPrefs, providerMocks.values.toSet())
        useCase = AiAnalysisUseCase(
            subtitleRepo, lectureRepo, aiResultRepo, encryptedPrefs, registry
        )
    }

    private fun configure(type: AiProviderType) {
        every { providerMocks.getValue(type).isConfigured } returns true
    }

    // ---- providerFor：未实现的 provider 不得误映射 ----

    @Test
    fun `analyzeWithProvider 未实现的 provider 返回暂未实现`() = runTest {
        val result = useCase.analyzeWithProvider("lec1", AiProviderType.BAICHUAN)
        assertFalse(result.isSuccess)
        assertEquals(400, result.errorCode)
        assertTrue(result.message.contains("暂未实现"))
    }

    @Test
    fun `testConnection 未实现的 provider 返回暂未实现`() = runTest {
        val result = useCase.testConnection(AiProviderType.BAICHUAN)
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
    fun `已实现但未配置时提示请先配置而不是暂未实现`() = runTest {
        // 这一条锁住 2026-12-22 新接入的国产厂商：枚举标了 isImplemented=true，
        // 但用户还没填 Key，提示必须是「请先配置」，不能又掉回「暂未实现」。
        val result = useCase.analyzeWithProvider("lec1", AiProviderType.DEEPSEEK)
        assertFalse(result.isSuccess)
        assertFalse(result.message.contains("暂未实现"))
        assertTrue(result.message.contains("请先配置"))
    }

    @Test
    fun `SENSENOVA 已实现 不会返回暂未实现`() = runTest {
        val result = useCase.analyzeWithProvider("lec1", AiProviderType.SENSENOVA)
        assertFalse(result.isSuccess)
        assertFalse(result.message.contains("暂未实现"))
        assertTrue(result.message.contains("请先配置"))
    }

    // ---- getActiveProviderType：当前厂商优先，其次枚举顺序，全未配置回退 OPEN_AI ----

    @Test
    fun `仅 SenseNova 配置时返回 SENSENOVA`() {
        configure(AiProviderType.SENSENOVA)
        assertEquals(AiProviderType.SENSENOVA, useCase.getActiveProviderType())
        assertTrue(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `全部未配置时 getActiveProviderType 回退 OPEN_AI`() {
        assertEquals(AiProviderType.OPEN_AI, useCase.getActiveProviderType())
        assertFalse(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `仅 OpenAI 配置时返回 OPEN_AI`() {
        configure(AiProviderType.OPEN_AI)
        assertEquals(AiProviderType.OPEN_AI, useCase.getActiveProviderType())
        assertTrue(useCase.isAnyProviderConfigured())
    }

    @Test
    fun `仅 Claude 配置时返回 CLAUDE`() {
        configure(AiProviderType.CLAUDE)
        assertEquals(AiProviderType.CLAUDE, useCase.getActiveProviderType())
    }

    @Test
    fun `仅 Gemini 配置时返回 GEMINI`() {
        configure(AiProviderType.GEMINI)
        assertEquals(AiProviderType.GEMINI, useCase.getActiveProviderType())
    }

    @Test
    fun `设置页当前厂商已配置时优先它`() {
        // 用户同时存了 OpenAI 与智谱的 Key，设置页最后保存的是智谱：
        // 分析必须走智谱，否则会出现「设置页显示智谱、实际发去 OpenAI」。
        configure(AiProviderType.OPEN_AI)
        configure(AiProviderType.ZHIPU)
        every { encryptedPrefs.getCurrentProvider() } returns AiProviderType.ZHIPU.name

        assertEquals(AiProviderType.ZHIPU, useCase.getActiveProviderType())
    }

    @Test
    fun `当前厂商没填 Key 时按枚举顺序回退`() {
        // 当前厂商被清空 Key 后不能继续指向它，否则分析必报 401
        configure(AiProviderType.DEEPSEEK)
        every { encryptedPrefs.getCurrentProvider() } returns AiProviderType.ZHIPU.name

        assertEquals(AiProviderType.DEEPSEEK, useCase.getActiveProviderType())
    }
}
