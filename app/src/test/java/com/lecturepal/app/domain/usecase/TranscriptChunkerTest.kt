package com.lecturepal.app.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分块 / 检索的纯函数测试（2026-12-19 加）。
 *
 * 这些断言锁的是「内容不丢、块不超长、检索挑得中」三件事——
 * 分块错了会静默丢内容，用户在摘要里看不出来。
 */
class TranscriptChunkerTest {

    @Test
    fun `短文本原样返回一块`() {
        val text = "第一句话。第二句话。"
        assertEquals(listOf(text), TranscriptChunker.chunk(text, 100))
    }

    @Test
    fun `空文本返回空列表`() {
        assertTrue(TranscriptChunker.chunk("   ", 100).isEmpty())
    }

    @Test
    fun `长文本按句切块且每块不超上限`() {
        val sentence = "这是一个关于静电场与电势的测试句子。"
        val text = sentence.repeat(200) // 3600 字
        val chunks = TranscriptChunker.chunk(text, 300)

        assertTrue("应该切成多块", chunks.size > 1)
        chunks.forEach { assertTrue("块长 ${it.length} 超过 300", it.length <= 300) }
        // 内容不丢：所有非空白字符都在
        val joined = chunks.joinToString("").filter { !it.isWhitespace() }
        val expected = text.filter { !it.isWhitespace() }
        assertEquals(expected, joined)
    }

    @Test
    fun `没有标点的长文本按长度硬切且不丢字`() {
        val text = "啊".repeat(1000)
        val chunks = TranscriptChunker.chunk(text, 300)
        assertEquals(4, chunks.size) // 300 + 300 + 300 + 100
        assertEquals(1000, chunks.sumOf { it.length })
    }

    @Test
    fun `selectRelevant 短文本原样返回`() {
        val text = "磁场方向由右手螺旋定则决定。"
        assertEquals(text, TranscriptChunker.selectRelevant(text, "磁场方向是什么", 1000))
    }

    @Test
    fun `selectRelevant 长文本优先挑中关键词所在块`() {
        val irrelevant = "这是一段与问题无关的课堂闲聊内容。".repeat(40) // 760 字
        val relevant = "麦克斯韦方程组描述了电场与磁场的统一规律。".repeat(10)
        val text = irrelevant + relevant + irrelevant

        val picked = TranscriptChunker.selectRelevant(text, "麦克斯韦方程组是什么", 300)
        assertTrue("应该挑到含关键词的段落", picked.contains("麦克斯韦"))
    }

    @Test
    fun `selectRelevant 无命中时退回开头而不是空上下文`() {
        val text = "aaaa。".repeat(300) + "bbbb。".repeat(300)
        val picked = TranscriptChunker.selectRelevant(text, "完全无关的问题zzz", 200)
        assertTrue("不能返回空上下文", picked.isNotBlank())
    }
}
