package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 通义千问（阿里云百炼 / DashScope）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://dashscope.aliyuncs.com/compatible-mode/v1`（中国内地站）。
 *   新加坡站的 Key 与地址不通用（`dashscope-intl.aliyuncs.com`），用户可在设置页改。
 * - 模型：`qwen-plus` 是稳定别名，会跟着平台升级；也可填 `qwen3.5-plus` 等具体版本。
 */
@Singleton
class QwenProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.QWEN

    override val defaultEndpoint: String =
        "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
}
