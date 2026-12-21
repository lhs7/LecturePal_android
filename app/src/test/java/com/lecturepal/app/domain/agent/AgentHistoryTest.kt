package com.lecturepal.app.domain.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多轮追问的历史裁剪（2026-12-21 加）。
 *
 * 这些用例锁的是「预算从哪头丢」：追问永远只关心最近几轮，
 * 裁剪一旦写反（从最新开始丢），用户问「第三点呢」时模型拿到的
 * 恰恰是最早那几句无关内容，表现为答非所问，而且很难从日志里看出来。
 */
class AgentHistoryTest {

    private fun turn(q: String, a: String) = AgentQaTurn(question = q, answer = a)

    @Test
    fun `空历史返回空`() {
        assertTrue(AgentHistory.trim(emptyList()).isEmpty())
    }

    @Test
    fun `只保留最近若干轮且保持时间正序`() {
        val history = List(10) { turn("问题$it", "答案$it") }

        val kept = AgentHistory.trim(history, maxTurns = 3, maxChars = 10_000)

        assertEquals(listOf("问题7", "问题8", "问题9"), kept.map { it.question })
    }

    @Test
    fun `字符预算用尽时从最旧的整轮开始丢`() {
        // 每轮 6 个字符（问题 3 + 答案 3），预算 10 只放得下一轮
        val history = listOf(turn("问题一", "答案一"), turn("问题二", "答案二"), turn("问题三", "答案三"))

        val kept = AgentHistory.trim(history, maxTurns = 10, maxChars = 10)

        assertEquals(listOf("问题三"), kept.map { it.question })
    }

    @Test
    fun `单轮就超预算时截断答案但保留问题`() {
        val history = listOf(turn("第三点呢", "很长的回答".repeat(50)))

        val kept = AgentHistory.trim(history, maxTurns = 10, maxChars = 20)

        assertEquals("第三点呢", kept.single().question)
        assertTrue("答案要被截断", kept.single().answer.length < 20)
        assertTrue("截断要留可见痕迹", kept.single().answer.endsWith("…"))
    }

    @Test
    fun `空白问答不进入上下文`() {
        val history = listOf(
            turn("有效问题", "有效回答"),
            turn("   ", "只有答案"),
            turn("只有问题", "")
        )

        val kept = AgentHistory.trim(history)

        assertEquals(listOf("有效问题"), kept.map { it.question })
    }
}
