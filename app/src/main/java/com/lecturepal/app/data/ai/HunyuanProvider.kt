package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 腾讯混元。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://api.hunyuan.cloud.tencent.com/v1`，Key 在腾讯云控制台的
 *   「大模型知识引擎 / 混元 API Key」创建。
 * - 模型：`hunyuan-turbos-latest` 的 `-latest` 别名会跟随后端升级，适合长期使用。
 */
@Singleton
class HunyuanProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.HUNYUAN

    override val defaultEndpoint: String =
        "https://api.hunyuan.cloud.tencent.com/v1/chat/completions"
}
