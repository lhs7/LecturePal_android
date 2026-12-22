package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 所有已实现厂商的唯一查询入口。
 *
 * 厂商集合由 Hilt 多绑定汇总，顺序统一取 `AiProviderType.implemented`（国产在前）。
 * 新增一家只需三处改动：枚举 + Provider 类 + `AiProviderModule` 一行绑定。
 * 调用方不得各自维护 provider 分支或优先级列表，否则会出现「设置页显示已配置、
 * 分析却提示未配置」。
 *
 * 「当前厂商」优先取设置页保存的那一家（[EncryptedPrefsManager.getCurrentProvider]），
 * 未保存时才按枚举顺序取第一个已配置的厂商。仅按固定顺序查找会在用户同时保存多个
 * Key 时选错厂商：设置页选商汤，请求却发往 OpenAI。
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
