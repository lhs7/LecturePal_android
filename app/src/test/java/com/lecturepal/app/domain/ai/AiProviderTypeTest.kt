package com.lecturepal.app.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 厂商元数据的守门测试（2026-12-22 加）。
 *
 * 接入一家新厂商时最容易漏的是「默认模型 / Base URL 填成空串」或「忘了把
 * isImplemented 改成 true」——前者只会在用户点保存后报 404，后者会让厂商
 * 在设置页直接消失。这些都用纯数据断言锁住，不碰网络。
 */
class AiProviderTypeTest {

    @Test
    fun `国产厂商排在海外厂商前面`() {
        val implemented = AiProviderType.implemented
        val lastDomestic = implemented.indexOfLast { it.region == AiProviderRegion.DOMESTIC }
        val firstOverseas = implemented.indexOfFirst { it.region == AiProviderRegion.OVERSEAS }

        assertTrue("至少要有国产厂商", lastDomestic >= 0)
        assertTrue("至少要有海外厂商", firstOverseas >= 0)
        assertTrue("国产必须排在海外之前", lastDomestic < firstOverseas)
    }

    @Test
    fun `已实现厂商都填了默认模型与 HTTPS 地址`() {
        AiProviderType.implemented.forEach { type ->
            assertTrue("${type.name} 缺 defaultModel", type.defaultModel.isNotBlank())
            assertTrue("${type.name} 缺 defaultBaseUrl", type.defaultBaseUrl.isNotBlank())
            assertTrue(
                "${type.name} 的 Base URL 必须是 https（明文 http 会被系统拦）",
                type.defaultBaseUrl.startsWith("https://")
            )
            // 基类统一拼 /chat/completions；默认值里再写一遍会拼成两遍
            assertFalse(
                "${type.name} 的 Base URL 不要带 /chat/completions",
                type.defaultBaseUrl.endsWith("/chat/completions")
            )
            assertTrue("${type.name} 缺 displayName", type.displayName.isNotBlank())
            assertTrue("${type.name} 缺 apiKeyUrl", type.apiKeyUrl.startsWith("https://"))
        }
    }

    @Test
    fun `厂商显示名不重复`() {
        val names = AiProviderType.implemented.map { it.displayName }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun `国产厂商数量与用户预期一致`() {
        // 2026-12-22 批量接入后：商汤/DeepSeek/通义/智谱/Kimi/豆包/文心/混元/星火/MiniMax/硅基流动
        val domestic = AiProviderType.implemented.count { it.region == AiProviderRegion.DOMESTIC }
        assertTrue("国产厂商少于 10 家说明枚举被误删：$domestic", domestic >= 10)
    }

    @Test
    fun `只有 Claude 和 Gemini 不是 OpenAI 兼容协议`() {
        val nonCompatible = AiProviderType.implemented.filter { !it.isOpenAiCompatible }
        assertEquals(
            listOf(AiProviderType.CLAUDE, AiProviderType.GEMINI),
            nonCompatible
        )
    }

    @Test
    fun `未实现的厂商不会出现在分组结果里`() {
        val grouped = AiProviderType.implementedByRegion().values.flatten()
        assertFalse(grouped.any { !it.isImplemented })
        assertFalse(grouped.contains(AiProviderType.BAICHUAN))
        // 分组覆盖全部已实现厂商，不重不漏
        assertEquals(AiProviderType.implemented.toSet(), grouped.toSet())
    }
}
