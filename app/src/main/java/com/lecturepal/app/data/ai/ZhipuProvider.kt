package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 智谱 GLM（BigModel）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL 填到 `/api/paas/v4` 为止，基类再拼 `/chat/completions`。
 * - 模型：`glm-4.6` 是当前主力；`glm-4-flash` 有免费额度，可在设置页换。
 */
@Singleton
class ZhipuProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.ZHIPU

    override val defaultEndpoint: String = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
}
