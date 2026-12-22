package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 豆包（火山方舟 / 火山引擎）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://ark.cn-beijing.volces.com/api/v3`（华北北京）。
 * - 模型：可以填官方模型 ID（如 `doubao-seed-2.1-pro`），也可以填控制台创建的
 *   **推理接入点**（`ep-` 开头）。后者更稳——官方模型 ID 会随版本更新换名。
 */
@Singleton
class DoubaoProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.DOUBAO

    override val defaultEndpoint: String =
        "https://ark.cn-beijing.volces.com/api/v3/chat/completions"
}
