package com.lecturepal.app.domain.usecase

import com.lecturepal.app.data.ai.OpenAiAgentLlmClient
import com.lecturepal.app.domain.agent.AgentCitations
import com.lecturepal.app.domain.agent.AgentEvent
import com.lecturepal.app.domain.agent.AgentLlmClient
import com.lecturepal.app.domain.agent.AgentMessage
import com.lecturepal.app.domain.agent.AgentQaTurn
import com.lecturepal.app.domain.agent.AgentRuntime
import com.lecturepal.app.domain.agent.AgentToolSpec
import com.lecturepal.app.domain.agent.AgentTurn
import com.lecturepal.app.domain.agent.LectureAgentTools
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「问这节课」的 Agent 入口（P0：单讲座问答）。
 *
 * 与旧的 [AiAnalysisUseCase.askQuestion] 的区别：
 * 旧路径是「一次检索 + 一次生成」，模型看不到完整上下文、也不会自己决定查什么；
 * 这里把检索能力做成**工具**交给模型，由它决定检索什么词、要不要读整段、
 * 要不要再查一次。
 *
 * 降级策略：Claude / Gemini 走的是各自的原生协议（不是 OpenAI 兼容），
 * 本轮的 function calling 只实现了 OpenAI 兼容一侧，因此它们退回单轮问答——
 * 用户仍能提问，只是没有工具轨迹。等协议适配器补齐再统一。
 */
@Singleton
class AgentQaUseCase @Inject constructor(
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo,
    private val aiAnalysisUseCase: AiAnalysisUseCase,
    private val openAiAgentClient: OpenAiAgentLlmClient
) {

    /**
     * @param history 本节课此前已完成的问答（按时间正序），用于接住追问。
     *   失败气泡不要传进来——「问答失败: 网络异常」对模型是噪音，不是上下文。
     *   裁剪在 [AgentRuntime] 里统一做。
     */
    fun ask(
        lectureId: String,
        question: String,
        history: List<AgentQaTurn> = emptyList()
    ): Flow<AgentEvent> = flow {
        if (question.isBlank()) {
            emit(AgentEvent.Failed("问题不能为空"))
            return@flow
        }
        if (!aiAnalysisUseCase.isAnyProviderConfigured()) {
            emit(AgentEvent.Failed("请先在设置页配置 AI API Key"))
            return@flow
        }

        val type = aiAnalysisUseCase.getActiveProviderType()
        // 只有 OpenAI 兼容协议才走工具调用；Claude / Gemini 的原生协议适配器还没写。
        // 用枚举上的 isOpenAiCompatible 判断，新接的国产厂商自动获得 Agent 能力，
        // 不必回来改这里（此前写死 OPEN_AI / SENSENOVA 两个值）。
        if (!type.isOpenAiCompatible) {
            emitAll(fallbackSingleShot(lectureId, question, history))
            return@flow
        }

        val tools = LectureAgentTools(lectureId, subtitleRepo, lectureRepo).all
        val client = object : AgentLlmClient {
            override suspend fun nextTurn(
                messages: List<AgentMessage>,
                tools: List<AgentToolSpec>,
                toolChoice: String
            ): AgentTurn = openAiAgentClient.nextTurn(type, messages, tools, toolChoice)
        }
        emitAll(AgentRuntime(client = client, tools = tools).run(question, history))
    }

    /**
     * 非 OpenAI 兼容厂商的单轮降级：仍然用原来的「相关段落 + 一次生成」。
     *
     * 注意这里**不**回灌工具错误——没有工具，失败就是失败。
     * 历史以纯文本前缀塞进 context：这几家走的是原生协议，没有消息数组可用。
     */
    private fun fallbackSingleShot(
        lectureId: String,
        question: String,
        history: List<AgentQaTurn>
    ): Flow<AgentEvent> = flow {
        val result = aiAnalysisUseCase.askQuestion(lectureId, question, history)
        if (result.isSuccess && result.data != null) {
            val answer = result.data.answer
            emit(AgentEvent.Completed(answer, AgentCitations.extract(answer)))
        } else {
            emit(AgentEvent.Failed(result.message ?: "AI 问答失败"))
        }
    }
}
