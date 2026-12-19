package com.lecturepal.app.domain.agent

/**
 * 工具的副作用等级（docs/AGENT-ARCHITECTURE.md 2.2）。
 *
 * 分级不是为了好看，而是运行时策略的依据：
 * - [READ_ONLY] 可以直接执行；
 * - [WRITE] / [DESTRUCTIVE] 必须先在 UI 上得到用户确认才能进 [AgentRuntime]。
 *
 * P0 只注册只读工具，写工具等确认 UI 落地后再放开。
 */
enum class AgentToolLevel { READ_ONLY, WRITE, DESTRUCTIVE }

/**
 * Agent 的一个「手」：名字 + JSON Schema + 执行器。
 *
 * 故意保持协议无关——参数用 `Map<String, Any?>`，schema 用 JSON 字符串。
 * 这样 domain 层不依赖 org.json（JVM 单测里 android.jar 的 org.json 是空壳，
 * 一调用就抛 "not mocked"），将来换 Claude / Gemini / MCP 也只需在 data 层
 * 做一次映射，domain 与运行时不动。
 */
interface AgentTool {
    val name: String

    /** 给模型看的一句话说明：什么时候该用它、返回什么。写不清楚模型就不会用。 */
    val description: String

    /** OpenAI function-calling 的 `parameters`，必须是合法的 JSON Schema 字符串。 */
    val parametersJson: String

    val level: AgentToolLevel get() = AgentToolLevel.READ_ONLY

    /**
     * 执行并返回给模型看的文本结果。
     *
     * 抛异常由 [AgentRuntime] 兜底成「工具错误」消息回灌给模型（让模型自己纠正
     * 参数），不会让整轮问答失败。
     */
    suspend fun execute(arguments: Map<String, Any?>): String
}

/** 模型看到的一行工具调用。 */
data class AgentToolCall(
    val id: String,
    val name: String,
    val arguments: Map<String, Any?>
)

/** 一次 LLM 往返的结果：要么是最终文本，要么是一批工具调用（通常二选一）。 */
data class AgentTurn(
    val content: String?,
    val toolCalls: List<AgentToolCall> = emptyList()
)

/** 传给模型的能力清单（与 [AgentTool] 分开，避免把执行器暴露给 data 层）。 */
data class AgentToolSpec(
    val name: String,
    val description: String,
    val parametersJson: String
)

/** 对话消息。结构对齐 OpenAI 的 system / user / assistant(tool_calls) / tool。 */
sealed interface AgentMessage {
    data class System(val content: String) : AgentMessage
    data class User(val content: String) : AgentMessage
    data class Assistant(
        val content: String,
        val toolCalls: List<AgentToolCall> = emptyList()
    ) : AgentMessage

    data class Tool(
        val callId: String,
        val name: String,
        val content: String
    ) : AgentMessage
}

/**
 * LLM 客户端：只负责「把消息和工具清单发出去，拿回下一轮」。
 *
 * 单测用 Fake 实现驱动运行时，不需要网络与 Key。
 */
interface AgentLlmClient {
    /**
     * @param toolChoice `"auto"` 让模型自己决定；`"none"` 禁止调用工具——
     *   运行时在「预算用尽 / 步数用尽」时用它逼模型拿现有资料收尾，
     *   比直接判失败对用户友好得多。
     */
    suspend fun nextTurn(
        messages: List<AgentMessage>,
        tools: List<AgentToolSpec>,
        toolChoice: String = "auto"
    ): AgentTurn
}
