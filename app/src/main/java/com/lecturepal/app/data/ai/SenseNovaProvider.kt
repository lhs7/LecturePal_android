package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiProviderType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 商汤日日新（SenseNova）。OpenAI 兼容协议，实现见 [OpenAiCompatibleProvider]。
 *
 * 接入要点（2026-12-19 查证，官方文档 www.sensenova.cn/docs）：
 * - **两套地址**：Token Plan 走 `https://token.sensenova.cn/v1`（模型名形如
 *   `sensenova-6.8-flash-lite`）；老开放平台走 `https://api.sensenova.cn/v1`
 *   （模型名形如 `SenseChat-5`）。同一个 Key 只对其中一套有效，所以默认取
 *   Token Plan，用户在设置页可自行改 Base URL（基类会拼接 `/chat/completions`）。
 * - **鉴权**：兼容模式直接用 `Authorization: Bearer <API Key>`；如果拿到的是
 *   AK/SK 而不是单串 Key，说明走的是原生签名协议，本实现不支持。
 * - **返回结构**：`choices[0].message.content` 与 OpenAI 一致，可以共用解析；
 *   额外字段 `message.reasoning`（思考过程）本实现忽略。
 * - 实名认证后才能创建 Key，公测期有免费额度（每模型约 1500 次/5 小时）。
 */
@Singleton
class SenseNovaProvider @Inject constructor(
    encryptedPrefs: EncryptedPrefsManager
) : OpenAiCompatibleProvider(encryptedPrefs) {

    override val type: AiProviderType = AiProviderType.SENSENOVA

    override val defaultEndpoint: String = "https://token.sensenova.cn/v1/chat/completions"
}
