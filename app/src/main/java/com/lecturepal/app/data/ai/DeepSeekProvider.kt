package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * DeepSeek。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://api.deepseek.com`（官方说明 `/v1` 只是兼容别名，与模型版本无关）；
 *   基类会拼上 `/chat/completions`。
 * - 模型：`deepseek-chat` 是 V3.2 的非思考模式，`deepseek-reasoner` 是思考模式。
 *   讲座摘要/问答用 `deepseek-chat` 就够，思考模式更慢也更贵。
 */
@Singleton
class DeepSeekProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.DEEPSEEK

    override val defaultEndpoint: String = "https://api.deepseek.com/v1/chat/completions"
}
