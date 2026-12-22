package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 硅基流动（SiliconFlow）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：中国站 `https://api.siliconflow.cn/v1`（海外是 `api.siliconflow.com`）。
 * - 模型名必须带厂商前缀，例如 `Qwen/Qwen3-8B`、`deepseek-ai/DeepSeek-V3`；
 *   只写 `Qwen3-8B` 会 404——这是它最常见的报错来源。
 */
@Singleton
class SiliconFlowProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.SILICONFLOW

    override val defaultEndpoint: String = "https://api.siliconflow.cn/v1/chat/completions"
}
