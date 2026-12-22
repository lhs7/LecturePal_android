package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Kimi（月之暗面 Moonshot）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：国内站 `https://api.moonshot.cn/v1`；国际站是 `api.moonshot.ai`，Key 不通用。
 * - 模型：K2 系列（`kimi-k2.6` 等）2026 年底下线，新接入直接用 `kimi-k3`。
 */
@Singleton
class MoonshotProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.MOONSHOT

    override val defaultEndpoint: String = "https://api.moonshot.cn/v1/chat/completions"
}
