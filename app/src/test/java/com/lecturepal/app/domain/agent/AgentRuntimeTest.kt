package com.lecturepal.app.domain.agent

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 运行时的行为测试（2026-12-19 加）。
 *
 * 用 FakeLlmClient 驱动，不碰网络与 API Key：Agent 的价值一半在 Prompt，
 * 另一半在**运行时约束**（步数、预算、错误回灌），后者必须锁死在单测里——
 * 这些路径用真模型很难稳定复现，一旦退化就是线上无限循环或账单爆炸。
 */
class AgentRuntimeTest {

    // ---- 测试替身 ----

    private class FakeLlmClient(
        private val turns: List<AgentTurn>,
        /** `tool_choice="none"`（收尾请求）时返回的内容，空串用来测「收尾也没回答」。 */
        private val finalAnswer: String = "（收尾回答）"
    ) : AgentLlmClient {
        var calls = 0
            private set
        val seenMessages = mutableListOf<List<AgentMessage>>()
        val seenToolChoices = mutableListOf<String>()

        override suspend fun nextTurn(
            messages: List<AgentMessage>,
            tools: List<AgentToolSpec>,
            toolChoice: String
        ): AgentTurn {
            seenMessages += messages.toList()
            seenToolChoices += toolChoice
            calls++
            if (toolChoice == "none") return AgentTurn(content = finalAnswer)
            return turns.getOrNull(calls - 1) ?: AgentTurn(content = "（测试用尽）")
        }
    }

    private class FakeTool(
        override val name: String,
        private val result: String,
        private val failWith: Exception? = null,
        override val description: String = "fake tool",
        override val parametersJson: String = """{"type":"object","properties":{}}"""
    ) : AgentTool {
        var invocations = 0
            private set

        override suspend fun execute(arguments: Map<String, Any?>): String {
            invocations++
            failWith?.let { throw it }
            return result
        }
    }

    private fun call(name: String, vararg args: Pair<String, Any?>): AgentToolCall =
        AgentToolCall(id = "call_$name", name = name, arguments = args.toMap())

    // ---- 正常路径 ----

    @Test
    fun `不调工具时直接返回回答`() = runTest {
        val client = FakeLlmClient(listOf(AgentTurn(content = "这节课讲了矩阵的秩。")))
        val events = AgentRuntime(client, emptyList()).run("讲了什么").toList()

        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("这节课讲了矩阵的秩。", completed.answer)
        assertTrue("不应产生工具步骤", completed.steps.isEmpty())
        assertEquals("只应调用一次模型", 1, client.calls)
    }

    @Test
    fun `回答里的时间戳被抽成引用`() = runTest {
        val client = FakeLlmClient(listOf(AgentTurn(content = "秩的定义见 [12:34]，例子在 [1:02:03]。")))
        val events = AgentRuntime(client, emptyList()).run("秩").toList()

        val citations = events.filterIsInstance<AgentEvent.Completed>().single().citations
        assertEquals(listOf(754_000L, 3_723_000L), citations.map { it.startMs })
        assertEquals(listOf("12:34", "1:02:03"), citations.map { it.label })
    }

    @Test
    fun `时间区间引用取起点`() = runTest {
        // 商汤真机会写「[00:29-00:55]」这种区间；只认单点会一条引用都抽不出来
        val client = FakeLlmClient(
            listOf(AgentTurn(content = "重点见 [00:29-00:55]，补充在 [1:02:03~1:05:00]。"))
        )
        val events = AgentRuntime(client, emptyList()).run("重点").toList()

        val citations = events.filterIsInstance<AgentEvent.Completed>().single().citations
        assertEquals(listOf(29_000L, 3_723_000L), citations.map { it.startMs })
    }

    @Test
    fun `调用工具后把结果回灌给模型`() = runTest {
        val tool = FakeTool(LectureAgentTools.TOOL_SEARCH_SUBTITLES, "[00:10] 秩是线性无关列的最大个数")
        val client = FakeLlmClient(
            listOf(
                AgentTurn(content = null, toolCalls = listOf(call(tool.name, "query" to "秩"))),
                AgentTurn(content = "秩是线性无关列的最大个数 [00:10]。")
            )
        )

        val events = AgentRuntime(client, listOf(tool)).run("秩是什么").toList()

        assertEquals(1, tool.invocations)
        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals(1, completed.steps.size)
        assertEquals(LectureAgentTools.TOOL_SEARCH_SUBTITLES, completed.steps.single().tool)

        // 第二轮请求必须带上 role=tool 的结果，否则模型无从得知查到了什么
        val secondRound = client.seenMessages[1]
        val toolMessage = secondRound.filterIsInstance<AgentMessage.Tool>().single()
        assertTrue(toolMessage.content.contains("线性无关列的最大个数"))
    }

    @Test
    fun `一轮多个工具调用全部执行`() = runTest {
        val a = FakeTool("tool_a", "A 的结果")
        val b = FakeTool("tool_b", "B 的结果")
        val client = FakeLlmClient(
            listOf(
                AgentTurn(content = null, toolCalls = listOf(call("tool_a"), call("tool_b"))),
                AgentTurn(content = "都查到了")
            )
        )

        val events = AgentRuntime(client, listOf(a, b)).run("问题").toList()

        assertEquals(1, a.invocations)
        assertEquals(1, b.invocations)
        val started = events.filterIsInstance<AgentEvent.ToolStarted>().map { it.name }
        assertEquals(listOf("tool_a", "tool_b"), started)
        assertEquals(2, events.filterIsInstance<AgentEvent.Completed>().single().steps.size)
    }

    // ---- 多轮追问 ----

    @Test
    fun `追问时把历史按 问题-回答 回放进消息列表`() = runTest {
        val client = FakeLlmClient(listOf(AgentTurn(content = "第三点是可逆矩阵。")))
        val history = listOf(
            AgentQaTurn("这节课讲了什么", "讲了矩阵的秩。"),
            AgentQaTurn("第一点是什么", "秩的定义。")
        )

        AgentRuntime(client, emptyList()).run("第三点呢", history).toList()

        val sent = client.seenMessages.single()
        // system + 2 轮 × (user, assistant) + 当前提问
        assertEquals(6, sent.size)
        assertEquals("这节课讲了什么", (sent[1] as AgentMessage.User).content)
        assertEquals("讲了矩阵的秩。", (sent[2] as AgentMessage.Assistant).content)
        assertEquals("第三点呢", (sent.last() as AgentMessage.User).content)
        assertTrue("历史里不该出现工具消息", sent.none { it is AgentMessage.Tool })
    }

    @Test
    fun `历史超过上限时只回放最近几轮`() = runTest {
        val client = FakeLlmClient(listOf(AgentTurn(content = "好")))
        val history = List(10) { AgentQaTurn("问题$it", "答案$it") }

        AgentRuntime(client, emptyList()).run("继续", history).toList()

        val userTexts = client.seenMessages.single()
            .filterIsInstance<AgentMessage.User>()
            .map { it.content }
        assertEquals(AgentHistory.MAX_TURNS + 1, userTexts.size)
        // 保留的是最近 6 轮：10 轮里从「问题4」开始，最旧的 4 轮被丢掉
        assertEquals("问题${10 - AgentHistory.MAX_TURNS}", userTexts.first())
        assertEquals("继续", userTexts.last())
    }

    // ---- 异常路径 ----

    @Test
    fun `工具抛异常不终止循环_错误回灌给模型`() = runTest {
        val tool = FakeTool("broken", "", failWith = IllegalStateException("数据库超时"))
        val client = FakeLlmClient(
            listOf(
                AgentTurn(content = null, toolCalls = listOf(call("broken"))),
                AgentTurn(content = "我换了一种查法，答案是 42")
            )
        )

        val events = AgentRuntime(client, listOf(tool)).run("问题").toList()

        val finished = events.filterIsInstance<AgentEvent.ToolFinished>().single()
        assertTrue("工具失败应标记为 ok=false", !finished.ok)
        assertTrue(finished.summary.contains("数据库超时"))

        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("我换了一种查法，答案是 42", completed.answer)
        assertTrue("失败步骤也要记录下来", completed.steps.single().ok.not())

        val toolMessage = client.seenMessages[1].filterIsInstance<AgentMessage.Tool>().single()
        assertTrue(toolMessage.content.startsWith("错误："))
    }

    @Test
    fun `模型调用了不存在的工具时给出可用列表`() = runTest {
        val tool = FakeTool("real_tool", "ok")
        val client = FakeLlmClient(
            listOf(
                AgentTurn(content = null, toolCalls = listOf(call("ghost_tool"))),
                AgentTurn(content = "好的，我改用 real_tool")
            )
        )

        val events = AgentRuntime(client, listOf(tool)).run("问题").toList()

        val toolMessage = client.seenMessages[1].filterIsInstance<AgentMessage.Tool>().single()
        assertTrue(toolMessage.content.contains("没有名为 ghost_tool 的工具"))
        assertTrue(toolMessage.content.contains("real_tool"))
        assertTrue(events.any { it is AgentEvent.Completed })
    }

    @Test
    fun `超过最大步数时用已有资料收尾`() = runTest {
        val tool = FakeTool("loop_tool", "again")
        val endless = List(10) { AgentTurn(content = null, toolCalls = listOf(call("loop_tool"))) }
        val client = FakeLlmClient(endless, finalAnswer = "基于已查到的内容：……")

        val events = AgentRuntime(client, listOf(tool), maxSteps = 3, maxToolCalls = 100)
            .run("问题").toList()

        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("基于已查到的内容：……", completed.answer)
        assertTrue("不应再判失败", events.none { it is AgentEvent.Failed })
        assertEquals("3 步 + 1 次收尾", 4, client.calls)
        assertEquals(3, tool.invocations)
        assertEquals("收尾请求必须禁止再调工具", "none", client.seenToolChoices.last())
    }

    @Test
    fun `超过工具调用预算时一次都不执行并直接收尾`() = runTest {
        val tool = FakeTool("budget_tool", "ok")
        val client = FakeLlmClient(
            listOf(AgentTurn(content = null, toolCalls = listOf(call("budget_tool"), call("budget_tool")))),
            finalAnswer = "先按已知信息回答"
        )

        val events = AgentRuntime(client, listOf(tool), maxSteps = 10, maxToolCalls = 1)
            .run("问题").toList()

        val completed = events.filterIsInstance<AgentEvent.Completed>().single()
        assertEquals("先按已知信息回答", completed.answer)
        assertEquals("超预算时一次都不该执行", 0, tool.invocations)
        assertEquals(listOf("auto", "none"), client.seenToolChoices)
    }

    @Test
    fun `收尾也没有回答才判定失败`() = runTest {
        val tool = FakeTool("budget_tool", "ok")
        val client = FakeLlmClient(
            listOf(AgentTurn(content = null, toolCalls = listOf(call("budget_tool"), call("budget_tool")))),
            finalAnswer = "  "
        )

        val events = AgentRuntime(client, listOf(tool), maxSteps = 10, maxToolCalls = 1)
            .run("问题").toList()

        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertTrue(failed.message.contains("工具调用已用完"))
    }

    @Test
    fun `模型返回空白回答判定为失败`() = runTest {
        val client = FakeLlmClient(listOf(AgentTurn(content = "   ")))
        val events = AgentRuntime(client, emptyList()).run("问题").toList()

        val failed = events.filterIsInstance<AgentEvent.Failed>().single()
        assertTrue(failed.message.contains("没有返回内容"))
    }
}
