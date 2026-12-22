package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 所有已实现厂商的**唯一查询入口**（2026-12-22 加）。
 *
 * 🔴 此前 `AiAnalysisUseCase` 里有四个各写一遍的 when 分支
 * （getActiveProvider / getActiveProviderType / isAnyProviderConfigured / providerFor），
 * 接一家新厂商要改四处，漏一处就会出现「设置页显示已配好、分析却说未配置」。
 * 现在厂商由 Hilt 多绑定汇总成集合，顺序统一取 `AiProviderType.implemented`
 * （国产在前），新增一家只需：枚举 + Provider 类 + `AiProviderModule` 一行绑定。
 *
 * 「当前厂商」优先取设置页保存的那一家（[EncryptedPrefsManager.getCurrentProvider]），
 * 其次才按枚举顺序找第一个已配置的。此前只按固定顺序找，用户同时存了 OpenAI 与
 * 商汤两个 Key 时，设置页选商汤、实际却发去了 OpenAI。
 */
@Singleton
class AiProviderRegistry @Inject constructor(
    private val encryptedPrefs: EncryptedPrefsManager,
    providers: Set<@JvmSuppressWildcards AiProvider>
) {

    private val byType: Map<AiProviderType, AiProvider> = providers.associateBy { it.type }

    /** 按枚举顺序（国产在前）排列的已实现厂商。 */
    val implemented: List<AiProvider> = AiProviderType.implemented.mapNotNull { byType[it] }

    fun provider(type: AiProviderType): AiProvider? =
        if (type.isImplemented) byType[type] else null

    fun activeType(): AiProviderType {
        val current = encryptedPrefs.getCurrentProvider()?.let { id ->
            AiProviderType.entries.find { it.name == id }
        }
        if (current != null && byType[current]?.isConfigured == true) return current
        return implemented.firstOrNull { it.isConfigured }?.type ?: AiProviderType.OPEN_AI
    }

    /** 当前生效的 Provider；一个都没配置时回退 OpenAI（沿用旧行为，便于提示"请先配置"）。 */
    fun active(): AiProvider = byType[activeType()] ?: implemented.first()

    fun isAnyConfigured(): Boolean = implemented.any { it.isConfigured }
}
