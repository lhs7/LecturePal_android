package com.lecturepal.app.feature.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 轻量 Markdown 渲染（2026-12-19 加）。
 *
 * 为什么不引 Markdown 库：LLM 回答里出现的格式 99% 只有这几种——
 * 标题、加粗、列表、引用、分隔线、行内代码。引一个完整库要带
 * AST + 图片/表格/链接处理，APK 已经 ~345MB，不值当。
 *
 * 为什么不直接让模型「别用 Markdown」：真机实测（商汤 6.8）模型照样会输出，
 * 而且表格/编号列表本来就是表达重点的好形式，把 ** 原样显示给用户才是丑。
 *
 * 解析与渲染分开：`parseMarkdownBlocks` 是纯函数（可单测），
 * [MarkdownText] 只负责把块映射成 Compose 排版。
 */

// ---- 块级结构 ----

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data class Bullet(val text: String) : MarkdownBlock
    data class Numbered(val number: String, val text: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data object Divider : MarkdownBlock
}

private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")
private val FULLY_BOLD = Regex("""^\*\*(.+?)\*\*$""")
private val DIVIDER = Regex("""^[-*_]{3,}$""")
private val BULLET = Regex("""^[-*+]\s+(.*)$""")
private val NUMBERED = Regex("""^(\d{1,2})[.)]\s+(.*)$""")
private val QUOTE = Regex("""^>\s?(.*)$""")

/**
 * 把 Markdown 文本拆成块。刻意保持"宽松"：
 * 不认识的行一律当段落，宁可少渲染一种格式，也不能吞掉内容。
 */
fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val paragraph = StringBuilder()

    fun flushParagraph() {
        val text = paragraph.toString().trim()
        if (text.isNotEmpty()) blocks += MarkdownBlock.Paragraph(text)
        paragraph.clear()
    }

    markdown.lineSequence().forEach { rawLine ->
        // 🔴 必须 trim 两头，不能只 trimEnd：模型给编号列表下面套子项时会写
        // 「  - 静电场高斯定理」（两个空格缩进），只去尾部空白的话 BULLET 的 ^ 锚点
        // 对不上，整行会退回段落，把「- 」原样显示出来（2026-12-19 真机截图）。
        val line = rawLine.trim()
        when {
            line.isBlank() -> flushParagraph()

            DIVIDER.matches(line.trim()) -> {
                flushParagraph()
                blocks += MarkdownBlock.Divider
            }

            HEADING.matches(line) -> {
                flushParagraph()
                val match = HEADING.matchEntire(line)!!
                blocks += MarkdownBlock.Heading(
                    level = match.groupValues[1].length,
                    text = match.groupValues[2].trim()
                )
            }

            // 模型很喜欢用「**一、xxx**」当小标题，单独成行时按标题处理，
            // 比一个通篇加粗的段落好看得多。
            FULLY_BOLD.matches(line.trim()) -> {
                flushParagraph()
                blocks += MarkdownBlock.Heading(level = 3, text = FULLY_BOLD.matchEntire(line.trim())!!.groupValues[1])
            }

            BULLET.matches(line) -> {
                flushParagraph()
                blocks += MarkdownBlock.Bullet(BULLET.matchEntire(line)!!.groupValues[1])
            }

            NUMBERED.matches(line) -> {
                flushParagraph()
                val match = NUMBERED.matchEntire(line)!!
                blocks += MarkdownBlock.Numbered(match.groupValues[1], match.groupValues[2])
            }

            QUOTE.matches(line) -> {
                flushParagraph()
                blocks += MarkdownBlock.Quote(QUOTE.matchEntire(line)!!.groupValues[1])
            }

            else -> {
                if (paragraph.isNotEmpty()) paragraph.append('\n')
                paragraph.append(line.trim())
            }
        }
    }
    flushParagraph()
    return blocks
}

// ---- 行内样式 ----

private val INLINE = Regex("""\*\*(.+?)\*\*|`([^`]+)`|(?<!\*)\*([^*\n]+)\*(?!\*)""")

/** 行内 Markdown：`**加粗**`、`` `代码` ``、`*斜体*`。 */
fun inlineMarkdown(text: String, codeStyle: SpanStyle): AnnotatedString = buildAnnotatedString {
    var last = 0
    INLINE.findAll(text).forEach { match ->
        append(text.substring(last, match.range.first))
        val bold = match.groups[1]
        val code = match.groups[2]
        val italic = match.groups[3]
        when {
            bold != null -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(bold.value) }
            code != null -> withStyle(codeStyle) { append(code.value) }
            italic != null -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic.value) }
        }
        last = match.range.last + 1
    }
    append(text.substring(last))
}

/**
 * 渲染 Markdown 正文。
 *
 * 字号取"能连续读十分钟"的档位（2026-12-19 二次调）：正文默认 bodyLarge
 * （16sp / 26sp 行高，比正文默认的 14sp 大一档），标题比正文只大 2~6sp，
 * 靠字重和主色区分层级——回答里的小标题如果比正文大太多，会像换了篇文档。
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    baseStyle: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurface,
    lineHeight: TextUnit = 24.sp
) {
    val codeStyle = SpanStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = baseStyle.fontSize * 0.92f,
        background = MaterialTheme.colorScheme.surfaceContainerHigh,
        color = MaterialTheme.colorScheme.onSurface
    )

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        parseMarkdownBlocks(markdown).forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> Text(
                    text = inlineMarkdown(block.text, codeStyle),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.Bold,
                    color = if (block.level <= 2) MaterialTheme.colorScheme.primary else color,
                    letterSpacing = 0.2.sp,
                    // 标题前多留一点空，块与块之间的节奏才立得住
                    modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp)
                )

                is MarkdownBlock.Paragraph -> Text(
                    text = inlineMarkdown(block.text, codeStyle),
                    style = baseStyle,
                    color = color,
                    lineHeight = lineHeight,
                    letterSpacing = 0.2.sp
                )

                is MarkdownBlock.Bullet -> Row(verticalAlignment = Alignment.Top) {
                    // 圆点用主题色小圆，和「重点」Tab 的编号徽标同一套语言
                    Box(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .size(5.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(3.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = inlineMarkdown(block.text, codeStyle),
                        style = baseStyle,
                        color = color,
                        lineHeight = lineHeight,
                        letterSpacing = 0.2.sp,
                        modifier = Modifier.weight(1f)
                    )
                }

                is MarkdownBlock.Numbered -> Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(20.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = block.number,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = inlineMarkdown(block.text, codeStyle),
                        style = baseStyle,
                        color = color,
                        lineHeight = lineHeight,
                        letterSpacing = 0.2.sp,
                        modifier = Modifier.weight(1f)
                    )
                }

                is MarkdownBlock.Quote -> Row(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .padding(top = 2.dp)
                            .background(
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f),
                                RoundedCornerShape(1.dp)
                            )
                            .size(width = 2.dp, height = 20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = inlineMarkdown(block.text, codeStyle),
                        style = baseStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontStyle = FontStyle.Italic,
                        lineHeight = lineHeight,
                        modifier = Modifier.weight(1f)
                    )
                }

                MarkdownBlock.Divider -> HairlineDivider(modifier = Modifier.padding(vertical = 2.dp))
            }
        }
    }
}
