package com.lecturepal.app.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 热词解析的行为测试（2026-12-19 加）。
 *
 * 锁住三件事：中英文标点都能当分隔符、重复词只留一份、超过上限截断。
 * 这三条一旦退化，用户填了 60 个词却只有一半生效，界面上还显示「已保存」。
 */
class AsrPrefsTest {

    @Test
    fun `中英文逗号和换行都能分隔`() {
        val parsed = AsrPrefs.parseHotwords("解析几何,傅里叶变换，泰勒展开\n拉格朗日")
        assertEquals(
            listOf("解析几何", "傅里叶变换", "泰勒展开", "拉格朗日"),
            parsed
        )
    }

    @Test
    fun `空白与重复词被剔除`() {
        val parsed = AsrPrefs.parseHotwords(" 解析几何 , ,解析几何,  微积分 ")
        assertEquals(listOf("解析几何", "微积分"), parsed)
    }

    @Test
    fun `超过上限截断到六十个`() {
        val raw = (1..80).joinToString(",") { "术语$it" }
        assertEquals(AsrPrefs.MAX_HOTWORDS, AsrPrefs.parseHotwords(raw).size)
    }

    @Test
    fun `空输入返回空列表`() {
        assertEquals(emptyList<String>(), AsrPrefs.parseHotwords("   "))
    }

    /**
     * stream 热词文本的格式是 sherpa cjkchar 的硬要求：一行一个词组、词组内每个字用
     * 空格分开。写错格式时 sherpa 不会报错，只是热词静默不生效——所以要锁死这个字符串。
     */
    @Test
    fun `热词文本一行一个词组且每个字用空格分隔`() {
        val text = AsrPrefs.buildHotwordsText(listOf("解析几何", "泰勒展开"))
        assertEquals("解 析 几 何\n泰 勒 展 开", text)
    }

    @Test
    fun `没有热词时文本为空串`() {
        assertEquals("", AsrPrefs.buildHotwordsText(emptyList()))
    }
}
