package com.lecturepal.app.domain.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型输出清洗测试（2026-12-22 加）。
 *
 * 用例取自真机数据（概率论课 40e1f5a6）：模型返回的「重点」是
 * `- **事件AB恰好发生一个的表示方法**`，旧代码用 `dropWhile { it == '*' }`
 * 剥前缀，结果存进库的是 `事件AB恰好发生一个的表示方法**`——开头干净、结尾留星号。
 */
class AiOutputFormatTest {

    @Test
    fun `重点条目两头的加粗星号都要去掉`() {
        val raw = "- **事件AB恰好发生一个的表示方法**\n" +
            "- **条件概率为零时的结论**\n" +
            "- **概率加法公式的应用**"
        assertEquals(
            listOf("事件AB恰好发生一个的表示方法", "条件概率为零时的结论", "概率加法公式的应用"),
            AiOutputFormat.cleanKeyPoints(raw, 5)
        )
    }

    @Test
    fun `只有结尾星号的残留也去掉`() {
        assertEquals(
            listOf("条件概率为零时的结论"),
            AiOutputFormat.cleanKeyPoints("- 条件概率为零时的结论**", 5)
        )
    }

    @Test
    fun `编号列表与项目符号都能剥`() {
        val raw = "1. 事件运算\n2. 条件概率\n* 独立性\n• 全概率公式"
        assertEquals(
            listOf("事件运算", "条件概率", "独立性", "全概率公式"),
            AiOutputFormat.cleanKeyPoints(raw, 5)
        )
    }

    @Test
    fun `引导句不算重点`() {
        val raw = "本节课有 3 个重点：\n- 事件运算\n- 条件概率\n- 独立性"
        assertEquals(
            listOf("事件运算", "条件概率", "独立性"),
            AiOutputFormat.cleanKeyPoints(raw, 5)
        )
    }

    @Test
    fun `没有项目符号时整行都当重点`() {
        assertEquals(
            listOf("事件运算", "条件概率"),
            AiOutputFormat.cleanKeyPoints("事件运算\n条件概率", 5)
        )
    }

    @Test
    fun `数量上限生效`() {
        val raw = "- a\n- b\n- c\n- d"
        assertEquals(listOf("a", "b"), AiOutputFormat.cleanKeyPoints(raw, 2))
    }

    @Test
    fun `关键词按中文顿号与逗号拆开`() {
        val raw = "随机事件、事件运算，概率；条件概率\n独立性"
        assertEquals(
            listOf("随机事件", "事件运算", "概率", "条件概率", "独立性"),
            AiOutputFormat.cleanKeywords(raw, 10)
        )
    }

    @Test
    fun `关键词里的连字符要保留`() {
        // 旧实现 replace("-", "") 会把 Chi-square 变成 Chisquare
        assertEquals(
            listOf("Chi-square", "t-检验"),
            AiOutputFormat.cleanKeywords("**Chi-square**、t-检验", 10)
        )
    }

    @Test
    fun `格式约定里包含禁止 LaTeX 的要求`() {
        assertTrue(AiOutputFormat.AI_OUTPUT_FORMAT_RULE.contains("Unicode"))
        assertTrue(AiOutputFormat.AI_OUTPUT_FORMAT_RULE.contains("LaTeX"))
        assertFalse(AiOutputFormat.AI_OUTPUT_FORMAT_RULE.contains("$"))
    }
}
