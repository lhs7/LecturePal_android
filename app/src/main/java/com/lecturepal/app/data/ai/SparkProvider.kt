package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 讯飞星火。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * - Base URL：`https://spark-api-open.xf-yun.com/v1`（通用 HTTP 版）。
 * - 鉴权：Bearer 里放的是控制台的 **APIPassword**，不是 APPID / APIKey。
 * - 模型：`4.0Ultra` / `generalv3.5`(Max) / `generalv3`(Pro) / `lite`(免费)。
 */
@Singleton
class SparkProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.SPARK

    override val defaultEndpoint: String =
        "https://spark-api-open.xf-yun.com/v1/chat/completions"
}
