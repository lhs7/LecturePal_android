package com.lecturepal.app.domain.text

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * LaTeX → Unicode 的转换测试（2026-12-22 加）。
 *
 * 用例全部来自真机数据：概率论课（40e1f5a6）的摘要与问答里，
 * 商汤模型写的是 `\(A-B)\cup(B-A)\)`、`\(P(A\mid B)=0\)` 这类 LaTeX。
 */
class MathTextTest {

    private val BS = "\\"

    @Test
    fun `行内 LaTeX 定界符被去掉且符号转成 Unicode`() {
        // 真机原文：`应为 \((A-B)\cup(B-A)\)，而不是 \(A\cup B\)`
        val input = "应为 ${BS}((A-B)${BS}cup(B-A)${BS})，而不是 ${BS}(A${BS}cup B${BS})。"
        assertEquals("应为 (A−B)∪(B−A)，而不是 A∪B。", MathText.normalizeInline(input))
    }

    @Test
    fun `概率与集合常用命令`() {
        assertEquals(
            "P(A|B)=0，所以 P(A∩B)=0",
            MathText.normalizeInline("${BS}(P(A${BS}mid B)=0${BS})，所以 ${BS}(P(A${BS}cap B)=0${BS})")
        )
        assertEquals("A⊆B，B⊃A，x∈S，S∖A，Sᶜ", MathText.normalizeInline(
            "${BS}(A${BS}subseteq B${BS})，${BS}(B${BS}supset A${BS})，${BS}(x${BS}in S${BS})，" +
                "${BS}(S${BS}setminus A${BS})，${BS}(S^c${BS})"
        ))
    }

    @Test
    fun `美元定界符同样转换`() {
        assertEquals("x² + 1 = 0", MathText.normalizeInline("\$x^{2} + 1 = 0\$"))
        assertEquals("P(B)>0", MathText.normalizeInline("${BS}(P(B)>0${BS})"))
    }

    @Test
    fun `分式与根号`() {
        assertEquals("a/b", MathText.convert("${BS}frac{a}{b}"))
        assertEquals("(a+b)/(c)", MathText.convert("${BS}frac{a+b}{c}"))
        assertEquals("√2", MathText.convert("${BS}sqrt{2}"))
        assertEquals("√(x+1)", MathText.convert("${BS}sqrt{x+1}"))
        assertEquals("∛8", MathText.convert("${BS}sqrt[3]{8}"))
    }

    @Test
    fun `上下标`() {
        assertEquals("x²", MathText.convert("x^{2}"))
        assertEquals("x⁻¹", MathText.convert("x^{-1}"))
        assertEquals("a₁", MathText.convert("a_{1}"))
        assertEquals("aₙ", MathText.convert("a_{n}"))
        // 没有字形的组合退回 ^(…) ，宁可显示括号也不能吞掉信息（q 没有上标字形）
        assertEquals("x^(q+1)", MathText.convert("x^{q+1}"))
    }

    @Test
    fun `重音与文字命令`() {
        assertEquals("A̅B̅", MathText.convert("${BS}overline{AB}"))
        assertEquals("甲∪乙", MathText.convert("${BS}text{甲}${BS}cup${BS}text{乙}"))
    }

    @Test
    fun `希腊字母与关系符`() {
        assertEquals("α+β ≤ γ", MathText.convert("${BS}alpha+${BS}beta ${BS}le ${BS}gamma"))
        assertEquals("∀ x ∃ y", MathText.convert("${BS}forall x ${BS}exists y"))
        assertEquals("∅", MathText.convert("${BS}emptyset"))
        assertEquals("∞", MathText.convert("${BS}infty"))
    }

    @Test
    fun `花括号转义与分组括号`() {
        assertEquals("{1,2,3}", MathText.convert("${BS}{1,2,3${BS}}"))
        assertEquals("5%", MathText.convert("5${BS}%"))
    }

    @Test
    fun `不含公式的正文原样返回`() {
        assertEquals("价格 5 元，没有公式。", MathText.normalizeInline("价格 5 元，没有公式。"))
        // 只有一个 $ 且后面接空格：不是公式，别把后面的内容吞掉
        assertEquals("价格 \$ 5 元", MathText.normalizeInline("价格 \$ 5 元"))
        // 开引号后接空格同样不认
        assertEquals("\$ x + 1 \$", MathText.normalizeInline("\$ x + 1 \$"))
    }

    @Test
    fun `未闭合的公式定界符不吞内容`() {
        assertEquals("前面 ${BS}(x+1", MathText.normalizeInline("前面 ${BS}(x+1"))
    }

    @Test
    fun `单独成行的公式被识别为公式块`() {
        assertEquals("x^{2}+1", MathText.displayFormulaOrNull("\$\$x^{2}+1\$\$"))
        assertEquals("x+1", MathText.displayFormulaOrNull("${BS}[x+1${BS}]"))
        assertEquals(null, MathText.displayFormulaOrNull("普通段落 \$\$x\$\$ 夹在中间"))
    }

    @Test
    fun `多行公式块合并成一行`() {
        val doc = "结论如下：\n$$\nP(A${BS}cup B)=P(A)+P(B)\n$$\n其中 A∩B=∅。"
        val out = MathText.normalizeDocument(doc)
        assertEquals("结论如下：\nP(A∪B)=P(A)+P(B)\n其中 A∩B=∅。", out)
    }

    @Test
    fun `Markdown 加粗不被公式转换影响`() {
        assertEquals("**重点**：A∪B", MathText.normalizeInline("**重点**：A∪B"))
    }
}
