package com.lecturepal.app.domain.agent

import com.lecturepal.app.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具层的纯函数测试：检索排序、时间解析、引用抽取。
 *
 * 这三处错任何一个都会让 Agent「看起来在工作，其实答非所问」——
 * 而且不会抛异常，只能靠断言锁住。
 */
class LectureAgentToolsTest {

    private fun subtitle(order: Int, text: String, startMs: Long) = Subtitle(
        subtitleId = "s$order",
        lectureId = "lecture",
        text = text,
        startTimeMs = startMs,
        endTimeMs = startMs + 3_000,
        confidence = 0.9f,
        orderIndex = order,
        createTime = 0L
    )

    private val subtitles = listOf(
        subtitle(0, "今天我们来复习线性代数", 0),
        subtitle(1, "矩阵的秩等于线性无关列的最大个数", 60_000),
        subtitle(2, "秩为零说明矩阵全是零元素", 90_000),
        subtitle(3, "下面讲行列式的计算方法", 120_000)
    )

    // ---- 检索 ----

    @Test
    fun `关键词命中排在前面`() {
        val ranked = rankSubtitles(subtitles, "秩", 2)
        assertEquals(2, ranked.size)
        assertTrue(ranked.all { it.text.contains("秩") })
    }

    @Test
    fun `多字符查询按命中数排序`() {
        val ranked = rankSubtitles(subtitles, "矩阵的秩", 2)
        assertEquals("矩阵的秩等于线性无关列的最大个数", ranked.first().text)
    }

    @Test
    fun `全部未命中时退回前几条而不是空`() {
        val ranked = rankSubtitles(subtitles, "量子力学", 2)
        assertEquals(listOf(subtitles[0], subtitles[1]), ranked)
    }

    @Test
    fun `空查询返回前几条`() {
        assertEquals(2, rankSubtitles(subtitles, "   ", 2).size)
        assertTrue(rankSubtitles(emptyList(), "秩", 3).isEmpty())
    }

    // ---- 时间解析 ----

    @Test
    fun `parseClock 支持分秒与时分秒`() {
        assertEquals(754_000L, parseClock("12:34"))
        assertEquals(3_723_000L, parseClock("1:02:03"))
        assertEquals(90_000L, parseClock("90"))
        assertNull(parseClock("十二点"))
    }

    @Test
    fun `formatTime 跨小时格式正确`() {
        assertEquals("00:05", AgentCitations.formatTime(5_000))
        assertEquals("12:34", AgentCitations.formatTime(754_000))
        assertEquals("1:02:03", AgentCitations.formatTime(3_723_000))
    }

    // ---- 引用抽取 ----

    @Test
    fun `重复时间戳只保留一个`() {
        val citations = AgentCitations.extract("见 [05:00]，再看 [05:00] 和 [07:30]。")
        assertEquals(listOf("05:00", "07:30"), citations.map { it.label })
    }

    @Test
    fun `没有时间戳时返回空列表`() {
        assertTrue(AgentCitations.extract("这段回答没有引用").isEmpty())
    }
}
