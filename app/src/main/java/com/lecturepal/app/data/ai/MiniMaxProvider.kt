package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MiniMax。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：国内站 `https://api.minimaxi.com/v1`；国际站 `https://api.minimax.io/v1`，
 *   Key 不通用，用户可在设置页改。
 * - 模型：`MiniMax-M2.7`（`-highspeed` 是同能力的高速版，价格翻倍）。
 */
@Singleton
class MiniMaxProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.MINIMAX

    override val defaultEndpoint: String = "https://api.minimaxi.com/v1/chat/completions"
}
