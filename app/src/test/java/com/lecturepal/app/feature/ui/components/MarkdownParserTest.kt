package com.lecturepal.app.feature.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Markdown 块解析的行为测试（2026-12-19 加）。
 *
 * 只测解析、不测排版：排版靠真机截图看，解析规则（哪些行算列表、哪些算标题）
 * 是纯函数，必须锁住——真机上「  - 子项」曾因为没去首部空白被当成段落，
 * 把减号原样显示出来。
 */
class MarkdownParserTest {

    @Test
    fun `缩进的子项也按列表解析`() {
        val blocks = parseMarkdownBlocks(
            """
            1. 四个必考定理
               - 静电场高斯定理
               - 安培环路定理
            """.trimIndent()
        )

        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Numbered)
        assertTrue(blocks[1] is MarkdownBlock.Bullet)
        assertEquals("静电场高斯定理", (blocks[1] as MarkdownBlock.Bullet).text)
    }

    @Test
    fun `整行加粗单独成行时当小标题`() {
        val blocks = parseMarkdownBlocks("**五、计算题方法**")

        val heading = blocks.single() as MarkdownBlock.Heading
        assertEquals(3, heading.level)
        assertEquals("五、计算题方法", heading.text)
    }

    @Test
    fun `不认识的行宁可当段落也不吞掉`() {
        val blocks = parseMarkdownBlocks("这是一句普通的话\n第二行接着写")

        val paragraph = blocks.single() as MarkdownBlock.Paragraph
        assertEquals("这是一句普通的话\n第二行接着写", paragraph.text)
    }
}
