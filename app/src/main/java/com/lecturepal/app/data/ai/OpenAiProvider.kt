package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * OpenAI 官方端点。协议实现见 [OpenAiCompatibleProvider]。
 *
 * apiKey/model 由基类实时从 [EncryptedPrefsManager] 读取，不要在这里加
 * `configure()` 或内存字段：旧实现那套写法导致「杀进程后 isConfigured 变 false」
 * 与「设置页改模型不生效」两个 bug，以上两条约束必须保留。
 */
@Singleton
class OpenAiProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.OPEN_AI

    override val defaultEndpoint: String = "https://api.openai.com/v1/chat/completions"
}
