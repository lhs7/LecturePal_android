package com.lecturepal.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索结果卡片上的「命中片段」。
 *
 * 摘要可能几百字，直接塞进卡片会把列表撑爆；规则是围绕关键词前后各 40 字裁剪，
 * 摘要没命中就退到命中的重点 / 关键词，保证卡片上一定能看到关键词本身。
 */
class AiSearchHitTest {

    private fun hit(
        summary: String,
        keyPoints: List<String> = emptyList(),
        keywords: List<String> = emptyList()
    ) = AiSearchHit(
        lectureId = "lec1",
        lectureTitle = "线性代数",
        lectureStartTime = 0L,
        summary = summary,
        keyPoints = keyPoints,
        keywords = keywords
    )

    @Test
    fun `摘要命中时截取关键词附近的一段并补省略号`() {
        val prefix = "前置内容".repeat(20) // 80 字，确保关键词落在中间
        val suffix = "后置内容".repeat(20)
        val snippet = hit(summary = prefix + "矩阵的秩" + suffix).snippet("矩阵")

        assertTrue("关键词必须在片段里", snippet.contains("矩阵"))
        assertTrue("左侧被裁掉要补省略号", snippet.startsWith("…"))
        assertTrue("右侧被裁掉要补省略号", snippet.endsWith("…"))
        assertTrue("片段应显著短于原文", snippet.length < 120)
    }

    @Test
    fun `短摘要命中时原样返回不加省略号`() {
        val snippet = hit(summary = "本讲介绍矩阵的秩").snippet("矩阵")

        assertEquals("本讲介绍矩阵的秩", snippet)
    }

    @Test
    fun `摘要没命中时退到命中的重点`() {
        val snippet = hit(
            summary = "与本查询无关的摘要",
            keyPoints = listOf("矩阵的秩的定义")
        ).snippet("矩阵")

        assertEquals("矩阵的秩的定义", snippet)
    }

    @Test
    fun `摘要和重点都没命中时退到关键词`() {
        val snippet = hit(
            summary = "无关摘要",
            keyPoints = listOf("无关重点"),
            keywords = listOf("矩阵", "秩")
        ).snippet("矩阵")

        assertEquals("关键词：矩阵", snippet)
    }

    @Test
    fun `空查询直接返回完整摘要`() {
        assertEquals("完整摘要", hit(summary = "完整摘要").snippet("  "))
    }

    @Test
    fun `匹配不区分大小写`() {
        val snippet = hit(summary = "Lecture about MATRIX").snippet("matrix")

        assertEquals("Lecture about MATRIX", snippet)
    }
}
