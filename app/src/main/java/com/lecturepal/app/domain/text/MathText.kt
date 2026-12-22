package com.lecturepal.app.domain.text

/**
 * LaTeX 公式到 Unicode 数学文本的转换。
 *
 * 用途：把模型输出中的 LaTeX 公式转成 Unicode 纯文本，供「总结」「重点」「问答」
 * 等界面与导出的 Markdown 直接显示，例如 `\(A-B)\cup(B-A)\)` 转为 `(A−B)∪(B−A)`。
 *
 * 不引入数学渲染库：KaTeX 依赖 WebView，JLaTeXMath 需要 3~5 MB 的 jar 且只能绘制到
 * Android Canvas。本项目 APK 已达 363 MB，而讲座中的公式集中于集合、概率、上下标、
 * 分式、根号几类，逐字符映射到 Unicode 即可阅读；转换结果是纯文本，可参与搜索、
 * Markdown 导出与剪贴板复制。
 *
 * 转换属于兜底手段：Prompt 已要求模型直接输出 Unicode（见 `OpenAiCompatibleProvider`
 * 与 `AgentRuntime` 的格式规则），此处只处理模型仍输出 LaTeX 的情况。
 *
 * 所有解析函数均为纯函数，不依赖 Android API；用例见 `MathTextTest`。
 */
object MathText {

    // ---- 行内 / 行间公式的识别 ----

    private val DISPLAY_DOLLAR = Regex("""^\s*\$\$(.*)\$\$\s*$""")
    private val DISPLAY_BRACKET = Regex("""^\s*\\\[(.*)\\\]\s*$""")

    /** 单独成行的 `$$…$$` / `\[…\]` 公式 → 返回去掉定界符的 LaTeX，否则 null。 */
    fun displayFormulaOrNull(line: String): String? {
        DISPLAY_DOLLAR.matchEntire(line)?.let { return it.groupValues[1] }
        DISPLAY_BRACKET.matchEntire(line)?.let { return it.groupValues[1] }
        return null
    }

    /**
     * 把正文里的行内公式换成 Unicode：`\(…\)`、`$…$`、`\[…\]`。
     *
     * `$` 的配对用「开引号后不接空格、闭引号前不接空格」的通行启发式，
     * 这样「价格 $5」这类正文不会被误当成公式吞掉；找不到闭引号就原样保留。
     */
    fun normalizeInline(text: String): String {
        if (!text.contains('$') && !text.contains("\\(") && !text.contains("\\[")) return text

        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    '(' -> {
                        val end = text.indexOf("\\)", startIndex = i + 2)
                        if (end > 0) {
                            out.append(convert(text.substring(i + 2, end)))
                            i = end + 2
                            continue
                        }
                    }
                    '[' -> {
                        val end = text.indexOf("\\]", startIndex = i + 2)
                        if (end > 0) {
                            out.append(convert(text.substring(i + 2, end)))
                            i = end + 2
                            continue
                        }
                    }
                }
            }
            if (c == '$' && i + 1 < text.length && text[i + 1] != '$' && !text[i + 1].isWhitespace()) {
                val end = findClosingDollar(text, i + 1)
                if (end > 0) {
                    out.append(convert(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** 从 [from] 起找闭引号 `$`：前面不是空白、不是转义的 `\$`，且不跨行。 */
    private fun findClosingDollar(text: String, from: Int): Int {
        var j = from
        while (j < text.length) {
            when {
                text[j] == '\n' -> return -1
                text[j] == '$' && j > from && !text[j - 1].isWhitespace() && text[j - 1] != '\\' -> return j
            }
            j++
        }
        return -1
    }

    /**
     * 整段文本（可能含多行 `$$…$$` / `\[…\]`）的转换。
     *
     * 给导出用：导出的 Markdown 会进 Typora / 微信 / 各种不看公式的阅读器，
     * 在那里 `\(x\)` 就是一串反斜杠。统一转成 Unicode，任何地方都读得懂。
     */
    fun normalizeDocument(text: String): String {
        if (!text.contains('$') && !text.contains("\\(") && !text.contains("\\[")) return text
        val out = StringBuilder()
        var closer: String? = null
        val body = StringBuilder()
        for (rawLine in text.lines()) {
            val line = rawLine.trim()
            val open = closer
            if (open != null) {
                if (line == open || line.endsWith(open)) {
                    body.append(' ').append(line.removeSuffix(open))
                    out.append(convert(body.toString())).append('\n')
                    body.clear()
                    closer = null
                } else {
                    body.append(' ').append(line)
                }
                continue
            }
            if (line == "$$" || line == "\\[") {
                closer = if (line == "$$") "$$" else "\\]"
                continue
            }
            val display = displayFormulaOrNull(line)
            if (display != null) {
                out.append(convert(display)).append('\n')
            } else {
                out.append(normalizeInline(line)).append('\n')
            }
        }
        if (closer != null) out.append(convert(body.toString())).append('\n')
        return out.toString().trimEnd('\n')
    }

    // ---- LaTeX → Unicode ----

    /**
     * 转换一段 LaTeX。规则是「能一一映射就映射，映射不了就退化成人也看得懂的形式」，
     * 任何情况下都不抛异常——渲染层宁可显示 `√(x)`，也不能因为公式崩掉整张卡片。
     */
    fun convert(latex: String): String {
        var s = latex.trim()
        if (s.isEmpty()) return latex

        // 反复展开两参数 / 带括号的命令，从最内层往外一层层剥
        var guard = 0
        while (guard++ < 8) {
            val next = s
                .replace(FRAC) { m -> fraction(m.groupValues[1], m.groupValues[2]) }
                .replace(SQRT) { m -> root(m.groupValues[1], m.groupValues[2]) }
                .replace(ACCENT) { m -> accent(m.groupValues[1], m.groupValues[2]) }
                .replace(TEXT_CMD) { m -> m.groupValues[1] }
                .replace(SUP_BRACED) { m -> script(m.groupValues[1], superScript = true) }
                .replace(SUB_BRACED) { m -> script(m.groupValues[1], superScript = false) }
                .replace(SUP_BARE) { m -> script(m.groupValues[1], superScript = true) }
                .replace(SUB_BARE) { m -> script(m.groupValues[1], superScript = false) }
            if (next == s) break
            s = next
        }

        // \begin{cases} / \end{array}：去掉环境名，保留内容
        s = s.replace(BEGIN_END, "")
        s = s.replace(LINE_BREAK, " ; ")
        s = s.replace("&", " ")

        // 转义字符（\% \_ \# …）要在命令表之前处理，否则 `_` 会被当上下标
        s = s.replace(ESCAPED_CHAR) { m -> m.groupValues[1] }

        // 空白类命令：\, \; \: \quad \qquad → 一个空格；\! → 不占位
        s = s.replace(NO_SPACE_CMD, "")
        s = s.replace(SPACE_CMD, " ")

        // 命令表；表里没有的命令只去掉反斜杠（\bmod → bmod，读得懂就行）。
        //
        // 空格处理（实机出现过 `P(A| B)` 的多余空格）：LaTeX 里命令后面的空格只是分隔符，
        // 不能原样带出来。但一律删掉又会让 `x \le 1` 变成 `x≤1`。
        // 折中：集合/关系类命令（[TIGHT]）两边都不留空格——中文教材就写 `A∪B`、
        // `P(A|B)`；其余命令按原来的空格保留。
        s = s.replace(COMMAND) { m ->
            val name = m.groupValues[2]
            val symbol = SYMBOLS[name] ?: name
            val lead = m.groupValues[1]
            val tail = m.groupValues[3]
            when {
                symbol.isEmpty() -> ""
                name in TIGHT -> symbol
                else -> "$lead$symbol$tail"
            }
        }

        // 剩下的花括号只是分组，去掉；但 \{ \} 是字面花括号（集合列举常用），要保留
        s = s.replace(UNESCAPED_BRACE, "")
        s = s.replace("\\{", "{").replace("\\}", "}")

        // 数学里的减号用真减号，乘号用中点；长破折号 `---` 不在公式里出现，安全
        s = s.replace("-", "−").replace("*", "·")

        return s.replace(MULTI_SPACE, " ").trim()
    }

    private val FRAC = Regex("""\\[dt]?frac\s*\{([^{}]*)\}\s*\{([^{}]*)\}""")
    private val SQRT = Regex("""\\sqrt\s*(?:\[([^{}]*)\])?\s*\{([^{}]*)\}""")
    private val ACCENT = Regex("""\\(overline|bar|hat|widehat|vec|overrightarrow|tilde|dot)\s*\{([^{}]*)\}""")
    private val TEXT_CMD = Regex("""\\(?:text|textrm|mathrm|mathbf|mathit|operatorname|textbf|textit)\s*\{([^{}]*)\}""")
    private val SUP_BRACED = Regex("""\^\s*\{([^{}]*)\}""")
    private val SUB_BRACED = Regex("""_\s*\{([^{}]*)\}""")
    private val SUP_BARE = Regex("""(?<!\\)\^([0-9A-Za-z+\-])""")
    private val SUB_BARE = Regex("""(?<!\\)_([0-9A-Za-z+\-])""")
    private val BEGIN_END = Regex("""\\(?:begin|end)\s*\{[^{}]*\}""")
    private val LINE_BREAK = Regex("""\\\\""")
    private val ESCAPED_CHAR = Regex("""\\([%&#_$])""")
    private val UNESCAPED_BRACE = Regex("""(?<!\\)[{}]""")
    private val NO_SPACE_CMD = Regex("""\\!""")
    private val SPACE_CMD = Regex("""\\(?:[,;:]|quad|qquad| )""")
    private val COMMAND = Regex("""( ?)\\([a-zA-Z]+)( ?)""")

    /** 两侧不留空格的命令：集合运算、成员关系、竖线这类「紧贴写」的符号。 */
    private val TIGHT = setOf(
        "cup", "cap", "setminus", "backslash", "subset", "subseteq", "subsetneq",
        "supset", "supseteq", "in", "notin", "ni", "mid", "vert", "lvert", "rvert", "Vert"
    )
    private val MULTI_SPACE = Regex("""[ \t]{2,}""")

    /** `\frac`：两边都"简单"就写成 `a/b`，否则加括号，避免 `a+b/c` 这种歧义。 */
    private fun fraction(numerator: String, denominator: String): String {
        val n = numerator.trim()
        val d = denominator.trim()
        return if (isSimple(n) && isSimple(d)) "$n/$d" else "($n)/($d)"
    }

    /** 不含空格、比较短、没有低优先级运算符（否则括号不能省）。 */
    private fun isSimple(expr: String): Boolean =
        expr.length <= 8 &&
            expr.none { it.isWhitespace() || it in "+−-=<>" } &&
            expr.count { it in "∪∩" } == 0

    /** `\sqrt{x}` → `√x`；`\sqrt[n]{x}` → `ⁿ√x`。 */
    private fun root(index: String, radicand: String): String {
        val r = radicand.trim()
        val body = if (isSimple(r) && r.length <= 6) r else "($r)"
        return when (index.trim()) {
            "" -> "√$body"
            "3" -> "∛$body"
            "4" -> "∜$body"
            else -> "${script(index.trim(), superScript = true)}√$body"
        }
    }

    /**
     * 重音：`\overline{AB}` → `A̅B̅`。用组合字符叠加，
     * 每个字都要叠一次（只叠最后一个字符的写法在 Android 上看起来像没加）。
     */
    private fun accent(command: String, content: String): String {
        val mark = when (command) {
            "overline", "bar" -> "\u0305"
            "hat", "widehat" -> "\u0302"
            "vec", "overrightarrow" -> "\u20D7"
            "tilde" -> "\u0303"
            "dot" -> "\u0307"
            else -> return content
        }
        return content.map { "$it$mark" }.joinToString("")
    }

    /**
     * 上下标：整串都能映射就转 Unicode，有一个映射不了就退回 `^(…)` / `_(…)`，
     * 保证信息不丢（例如 `x^{q+1}` 没有 q 的上标字形）。
     *
     * 退回时用圆括号而不是花括号：后面还有一步「去掉分组花括号」，
     * 用 `^{…}` 会被削成 `x^q+1`——上下标信息直接丢了（回归用例覆盖此行为）。
     */
    private fun script(content: String, superScript: Boolean): String {
        val source = if (superScript) SUPERSCRIPTS else SUBSCRIPTS
        val mapped = StringBuilder()
        for (ch in content.trim()) {
            val to = source[ch] ?: return if (superScript) "^(${content.trim()})" else "_(${content.trim()})"
            mapped.append(to)
        }
        return if (mapped.isEmpty()) content.trim() else mapped.toString()
    }

    // 字面量必须写在 SUPERSCRIPTS 之前：顶层属性按声明顺序初始化，
    // 反过来写会让 SUPERSCRIPTS 在构造时读到 null 的字母表（Kotlin 不会报编译错）。
    private val SUPERSCRIPT_LETTERS = mapOf(
        'a' to 'ᵃ', 'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'f' to 'ᶠ', 'g' to 'ᵍ',
        'h' to 'ʰ', 'j' to 'ʲ', 'k' to 'ᵏ', 'l' to 'ˡ', 'm' to 'ᵐ', 'o' to 'ᵒ', 'p' to 'ᵖ',
        'r' to 'ʳ', 's' to 'ˢ', 't' to 'ᵗ', 'u' to 'ᵘ', 'v' to 'ᵛ', 'w' to 'ʷ',
        'x' to 'ˣ', 'y' to 'ʸ', 'z' to 'ᶻ'
    )

    private val SUPERSCRIPTS: Map<Char, Char> = buildMap {
        "0123456789".forEachIndexed { i, c -> put(c, "⁰¹²³⁴⁵⁶⁷⁸⁹"[i]) }
        put('+', '⁺'); put('−', '⁻'); put('-', '⁻'); put('=', '⁼'); put('(', '⁽'); put(')', '⁾')
        put('n', 'ⁿ'); put('i', 'ⁱ'); put('T', 'ᵀ')
        SUPERSCRIPT_LETTERS.forEach { (from, to) -> put(from, to) }
    }

    private val SUBSCRIPTS: Map<Char, Char> = buildMap {
        "0123456789".forEachIndexed { i, c -> put(c, "₀₁₂₃₄₅₆₇₈₉"[i]) }
        put('+', '₊'); put('−', '₋'); put('-', '₋'); put('=', '₌'); put('(', '₍'); put(')', '₎')
        put('a', 'ₐ'); put('e', 'ₑ'); put('h', 'ₕ'); put('i', 'ᵢ'); put('j', 'ⱼ'); put('k', 'ₖ')
        put('l', 'ₗ'); put('m', 'ₘ'); put('n', 'ₙ'); put('o', 'ₒ'); put('p', 'ₚ'); put('r', 'ᵣ')
        put('s', 'ₛ'); put('t', 'ₜ'); put('u', 'ᵤ'); put('v', 'ᵥ'); put('x', 'ₓ')
    }

    /**
     * LaTeX 命令表。只收讲座里真会出现的：集合、逻辑、概率、线性代数、微积分。
     * 多字母命令必须整词匹配（`COMMAND` 是 `\\[a-zA-Z]+`），所以 `\in` 不会吃掉 `\infty`。
     */
    private val SYMBOLS: Map<String, String> = mapOf(
        // 希腊字母
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
        "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
        "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ",
        "phi" to "φ", "varphi" to "ϕ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ",
        "Pi" to "Π", "Sigma" to "Σ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
        // 集合与逻辑
        "cup" to "∪", "cap" to "∩", "setminus" to "∖", "backslash" to "∖",
        "subset" to "⊂", "subseteq" to "⊆", "subsetneq" to "⊊", "supset" to "⊃",
        "supseteq" to "⊇", "in" to "∈", "notin" to "∉", "ni" to "∋",
        "emptyset" to "∅", "varnothing" to "∅", "complement" to "∁",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "neg" to "¬", "lnot" to "¬",
        "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
        "Rightarrow" to "⇒", "implies" to "⇒", "Leftarrow" to "⇐", "impliedby" to "⇐",
        "Leftrightarrow" to "⇔", "iff" to "⇔", "to" to "→", "rightarrow" to "→",
        "leftarrow" to "←", "gets" to "←", "mapsto" to "↦",
        "therefore" to "∴", "because" to "∵",
        // 关系与运算
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥", "ne" to "≠", "neq" to "≠",
        "approx" to "≈", "equiv" to "≡", "sim" to "∼", "simeq" to "≃", "cong" to "≅",
        "propto" to "∝", "perp" to "⊥", "parallel" to "∥", "mid" to "|", "vert" to "|",
        "lvert" to "|", "rvert" to "|", "Vert" to "‖",
        "times" to "×", "cdot" to "·", "div" to "÷", "pm" to "±", "mp" to "∓",
        "oplus" to "⊕", "otimes" to "⊗", "circ" to "∘", "bullet" to "•",
        // 大运算符
        "sum" to "∑", "prod" to "∏", "coprod" to "∐", "int" to "∫", "iint" to "∬",
        "iiint" to "∭", "oint" to "∮", "infty" to "∞", "partial" to "∂", "nabla" to "∇",
        "lim" to "lim", "log" to "log", "ln" to "ln", "exp" to "exp", "sin" to "sin",
        "cos" to "cos", "tan" to "tan", "max" to "max", "min" to "min", "sup" to "sup",
        "inf" to "inf", "arg" to "arg", "det" to "det", "dim" to "dim", "gcd" to "gcd",
        "bmod" to "mod", "mod" to "mod", "pmod" to "mod",
        // 杂项
        "ldots" to "…", "cdots" to "⋯", "dots" to "…", "vdots" to "⋮", "ddots" to "⋱",
        "prime" to "′", "degree" to "°", "angle" to "∠", "triangle" to "△",
        "square" to "□", "checkmark" to "✓", "star" to "⋆", "ast" to "∗",
        "left" to "", "right" to "", "big" to "", "Big" to "", "bigg" to "", "Bigg" to "",
        "displaystyle" to "", "limits" to "", "nolimits" to ""
    )
}
