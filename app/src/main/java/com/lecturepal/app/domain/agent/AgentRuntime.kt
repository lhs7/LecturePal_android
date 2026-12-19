package com.lecturepal.app.domain.agent

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Agent 运行时：一个「模型说话 → 调工具 → 把结果回灌 → 再说」的循环。
 *
 * 这是整个 Agent 里唯一有控制流的地方，所以约束全部写死在这里，
 * 不交给 Prompt 去「祈祷模型自觉」：
 *
 * 1. **步数上限**（[maxSteps]）：每轮工具调用算一步，防止模型无限自问自答；
 * 2. **工具调用预算**（[maxToolCalls]）：一轮可能返回多个调用，累计超预算直接终止；
 * 3. **工具异常不致命**：错误文本回灌给模型，让它自己换参数重试（与「网络错误
 *    直接失败」区分开——前者是模型可纠正的，后者不是）；
 * 4. **空回答判定失败**：模型偶尔会只返回空白，静默当成功会让用户看到空气泡。
 *
 * 刻意不做的：流式输出（Provider 侧未统一）、多 Agent、向量检索。
 * 依据见 docs/AGENT-ARCHITECTURE.md 3.2。
 */
class AgentRuntime(
    private val client: AgentLlmClient,
    private val tools: List<AgentTool>,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val maxToolCalls: Int = DEFAULT_MAX_TOOL_CALLS,
    private val systemPrompt: String = DEFAULT_SYSTEM_PROMPT
) {

    private val specs = tools.map {
        AgentToolSpec(name = it.name, description = it.description, parametersJson = it.parametersJson)
    }

    private val toolsByName = tools.associateBy { it.name }

    fun run(question: String): Flow<AgentEvent> = flow {
        val messages = mutableListOf<AgentMessage>(
            AgentMessage.System(systemPrompt),
            AgentMessage.User(question)
        )
        val executed = mutableListOf<AgentStep>()
        var toolCallsUsed = 0
        var step = 0

        while (step < maxSteps) {
            currentCoroutineContext().ensureActive()

            val turn = client.nextTurn(messages, specs)
            val calls = turn.toolCalls

            if (calls.isEmpty()) {
                val answer = turn.content?.trim().orEmpty()
                if (answer.isEmpty()) {
                    emit(AgentEvent.Failed("AI 没有返回内容，请换个问法再试一次"))
                    return@flow
                }
                emit(
                    AgentEvent.Completed(
                        answer = answer,
                        citations = AgentCitations.extract(answer),
                        steps = executed.toList()
                    )
                )
                return@flow
            }

            if (toolCallsUsed + calls.size > maxToolCalls) {
                emit(AgentEvent.Failed("工具调用超出预算（上限 ${maxToolCalls} 次），请把问题问得更具体一些"))
                return@flow
            }

            messages += AgentMessage.Assistant(turn.content.orEmpty(), calls)

            for (call in calls) {
                currentCoroutineContext().ensureActive()
                emit(AgentEvent.ToolStarted(call.name, describeToolCall(call.name, call.arguments)))

                val tool = toolsByName[call.name]
                val outcome: Pair<Boolean, String> = if (tool == null) {
                    false to "错误：没有名为 ${call.name} 的工具，可用工具：${tools.joinToString(", ") { it.name }}"
                } else {
                    try {
                        true to tool.execute(call.arguments)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // 🔴 工具报错不终止循环：把错误当工具结果回灌，模型通常能自己纠正
                        // 参数（例如把 "秩" 的空结果换成近义提问）。终止反而让一次
                        // 可恢复的失误变成整轮失败。
                        false to "错误：${e.message ?: "工具执行失败"}"
                    }
                }
                val ok = outcome.first
                val result = outcome.second

                toolCallsUsed++
                val summary = result.replace('\n', ' ').trim().take(SUMMARY_PREVIEW)
                executed += AgentStep(tool = call.name, label = describeToolCall(call.name, call.arguments), ok = ok)
                emit(AgentEvent.ToolFinished(call.name, ok, summary))
                messages += AgentMessage.Tool(callId = call.id, name = call.name, content = result)
            }
            step++
        }

        emit(AgentEvent.Failed("超过最大推理步数（${maxSteps} 步），已停止"))
    }

    /** 给 UI 的一句话描述，避免把整段 JSON 参数怼到用户脸上。 */
    private fun describeToolCall(name: String, args: Map<String, Any?>): String {
        val detail = when (name) {
            LectureAgentTools.TOOL_SEARCH_SUBTITLES -> args["query"]?.toString()
            LectureAgentTools.TOOL_GET_TRANSCRIPT -> {
                val start = args["start"]?.toString()?.let { parseClock(it) }
                val end = args["end"]?.toString()?.let { parseClock(it) }
                when {
                    start != null && end != null ->
                        "${AgentCitations.formatTime(start)}–${AgentCitations.formatTime(end)}"
                    start != null -> "从 ${AgentCitations.formatTime(start)} 起"
                    else -> "全文"
                }
            }
            else -> null
        }
        return if (detail.isNullOrBlank()) name else "$name：$detail"
    }

    companion object {
        const val DEFAULT_MAX_STEPS = 5
        const val DEFAULT_MAX_TOOL_CALLS = 8
        private const val SUMMARY_PREVIEW = 120

        /** 工具结果摘要的长度（事件里展示用，不参与模型上下文）。 */
        const val SUMMARY_PREVIEW_LENGTH = SUMMARY_PREVIEW

        const val DEFAULT_SYSTEM_PROMPT = """你是一个讲座复习助手，正在帮助用户理解一节课堂录像。

规则：
1. 先用工具查证，再回答。不要凭常识编造课上没讲过的内容。
2. 引用具体内容时必须带上时间戳，格式为 [MM:SS]（例如 [12:34]），用户点击可以跳转到视频那一刻。
3. 如果工具查不到相关内容，直接说「这节课的转写里没有提到」，并给出你建议用户换个问法的方向。
4. 回答用中文，简洁、分点，不要复述整段原文。"""
    }
}
