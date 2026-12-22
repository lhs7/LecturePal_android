package com.lecturepal.app.feature.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import com.lecturepal.R
import com.lecturepal.app.domain.ai.AiProviderType

/**
 * 厂商 Logo（2026-12-22 加）。
 *
 * 路径直接取自 LobeHub Icons 的品牌图形（MIT 许可），**没有自己重画**：
 * 用户明确要求「原版有的就不要自己生成」。这些是单色路径，统一用
 * `LocalContentColor` 着色，跟着选中的胶囊/菜单项走，不额外引入品牌色，
 * 以免破坏「学院笔记本」色板（CLAUDE.md 的硬编码 hex 约束）。
 *
 * 未接入的厂商（目前只有百川）没有对应资源，退回通用的 AI 图标。
 */
@Composable
fun ProviderLogo(
    provider: AiProviderType,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current
) {
    val res = providerLogoRes(provider)
    if (res != null) {
        Icon(
            painter = painterResource(res),
            contentDescription = null,
            modifier = modifier,
            tint = tint
        )
    } else {
        Icon(
            imageVector = Icons.Default.AutoAwesome,
            contentDescription = null,
            modifier = modifier,
            tint = tint
        )
    }
}

private fun providerLogoRes(provider: AiProviderType): Int? = when (provider) {
    AiProviderType.SENSENOVA -> R.drawable.ic_provider_sensenova
    AiProviderType.DEEPSEEK -> R.drawable.ic_provider_deepseek
    AiProviderType.QWEN -> R.drawable.ic_provider_qwen
    AiProviderType.ZHIPU -> R.drawable.ic_provider_zhipu
    AiProviderType.MOONSHOT -> R.drawable.ic_provider_moonshot
    AiProviderType.DOUBAO -> R.drawable.ic_provider_doubao
    AiProviderType.ERNIE -> R.drawable.ic_provider_ernie
    AiProviderType.HUNYUAN -> R.drawable.ic_provider_hunyuan
    AiProviderType.SPARK -> R.drawable.ic_provider_spark
    AiProviderType.MINIMAX -> R.drawable.ic_provider_minimax
    AiProviderType.SILICONFLOW -> R.drawable.ic_provider_siliconflow
    AiProviderType.OPEN_AI -> R.drawable.ic_provider_openai
    AiProviderType.CLAUDE -> R.drawable.ic_provider_claude
    AiProviderType.GEMINI -> R.drawable.ic_provider_gemini
    AiProviderType.BAICHUAN -> null
}
