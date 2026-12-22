package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 文心一言（百度智能云千帆 v2）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://qianfan.baidubce.com/v2`（v2 才是 OpenAI 兼容入口，
 *   老版 `/wenxinworkshop/...` 是另一套原生协议，不要填错）。
 * - Key：新版 Bearer API Key 形如 `bce-v3/ALTAK-…/…`，要**整串**粘贴。
 */
@Singleton
class ErnieProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.ERNIE

    override val defaultEndpoint: String = "https://qianfan.baidubce.com/v2/chat/completions"
}
