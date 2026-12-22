package com.lecturepal.app.di

import com.lecturepal.app.data.ai.ClaudeAiProvider
import com.lecturepal.app.data.ai.DeepSeekProvider
import com.lecturepal.app.data.ai.DoubaoProvider
import com.lecturepal.app.data.ai.ErnieProvider
import com.lecturepal.app.data.ai.GeminiAiProvider
import com.lecturepal.app.data.ai.HunyuanProvider
import com.lecturepal.app.data.ai.MiniMaxProvider
import com.lecturepal.app.data.ai.MoonshotProvider
import com.lecturepal.app.data.ai.OpenAiProvider
import com.lecturepal.app.data.ai.QwenProvider
import com.lecturepal.app.data.ai.SenseNovaProvider
import com.lecturepal.app.data.ai.SiliconFlowProvider
import com.lecturepal.app.data.ai.SparkProvider
import com.lecturepal.app.data.ai.ZhipuProvider
import com.lecturepal.app.domain.ai.AiProvider
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.multibindings.IntoSet
import dagger.hilt.components.SingletonComponent

/**
 * 把每个已实现的厂商汇总进 `Set<AiProvider>`，由 [com.lecturepal.app.data.ai.AiProviderRegistry]
 * 按 `AiProviderType` 枚举顺序消费。
 *
 * **新增厂商只改这里一行**，不要再去 UseCase 里补 when 分支——那正是旧代码
 * 接一家要改四处、漏改就「已配置却提示未配置」的原因。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AiProviderModule {

    @Binds
    @IntoSet
    abstract fun bindSenseNova(provider: SenseNovaProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindDeepSeek(provider: DeepSeekProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindQwen(provider: QwenProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindZhipu(provider: ZhipuProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindMoonshot(provider: MoonshotProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindDoubao(provider: DoubaoProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindErnie(provider: ErnieProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindHunyuan(provider: HunyuanProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindSpark(provider: SparkProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindMiniMax(provider: MiniMaxProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindSiliconFlow(provider: SiliconFlowProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindOpenAi(provider: OpenAiProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindClaude(provider: ClaudeAiProvider): AiProvider

    @Binds
    @IntoSet
    abstract fun bindGemini(provider: GeminiAiProvider): AiProvider
}
