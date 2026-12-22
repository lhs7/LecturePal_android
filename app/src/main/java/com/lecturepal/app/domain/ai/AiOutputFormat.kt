package com.lecturepal.app.domain.ai

/**
 * 模型输出格式的统一约定。
 *
 * 适用范围：「总结」「重点」「关键词」「问答」等分析类结果。模型常输出 LaTeX 公式
 * 与 Markdown 装饰（`\(A-B)\cup(B-A)\)`、`**重点**`、残尾星号），直接显示会破坏排版。
 *
 * 两层处理：
 * 1. Prompt 层（[AI_OUTPUT_FORMAT_RULE]）：要求模型直接使用 Unicode 符号；
 * 2. 解析层（[cleanKeyPoints] / [cleanKeywords]）：剥离项目符号、编号与 Markdown 装饰。
 *
 * 渲染层的公式兜底见 [com.lecturepal.app.domain.text.MathText]。
 * 本类为纯函数，不依赖 Android API；用例见 `AiOutputFormatTest`。
 */
object AiOutputFormat {

    /**
     * 附在分析类 Prompt 末尾的格式要求。
     *
     * 文本中不含美元符号：`$` 在 Kotlin 字符串里是模板起点，需要额外转义才能表达，
     * 因此「禁止 LaTeX」只举 `\frac`、`\(` 一类例子。
     */
    const val AI_OUTPUT_FORMAT_RULE: String =
        "格式要求：\n" +
            "1. 用中文，分点、简短，不要复述整段原文，不要输出「好的」「以下是」这类客套话。\n" +
            "2. 数学公式直接写 Unicode 符号，例如 A∪B、A∩B、A−B、P(A|B)、x²、√2、≤、≠、∅。\n" +
            "   不要使用 LaTeX 语法：不要写 \\frac、\\cup、\\cap、\\mid、\\left(、\\( \\) 这类命令。\n" +
            "3. 不要用 **加粗** 包裹整句或列表项；不要用 # 标题；需要强调的地方用中文顿号或冒号。"

    // `\*(?!\*)` 是必须的：写成 `[-*+•]` 时，`Chi-square` 的开头会被当成
    // 项目符号吃掉一个星号，剩下的 `*Chi-square**` 再去不掉成对加粗（回归用例覆盖此行为）。
    private val BULLET_PREFIX = Regex("""^\s*(?:[-+•]|\*(?!\*)|\d{1,2}[.)、])\s*""")
    private val SEPARATOR_LINE = Regex("""^[-—=*_·\s]{3,}$""")
    private val KEYWORD_SEPARATORS = Regex("""[,，、;；\n\r|]""")

    /**
     * 把模型返回的「重点」原文拆成干净的条目。
     *
     * 优先取带项目符号 / 编号的行（模型常先写一句「本节课有 5 个重点：」再列条目）；
     * 一行都没有项目符号时才把每行都当重点。
     */
    fun cleanKeyPoints(raw: String, maxCount: Int): List<String> {
        val lines = raw.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !SEPARATOR_LINE.matches(it) }
        val bulleted = lines.filter { BULLET_PREFIX.containsMatchIn(it) || it.startsWith("**") }
        val source = if (bulleted.isNotEmpty()) bulleted else lines
        return source
            .map { stripDecorations(it) }
            // 引导句（「本节课的 5 个重点：」）不是重点本身
            .filter { it.isNotBlank() && it.length <= 200 && !it.endsWith("：") && !it.endsWith(":") }
            .distinct()
            .take(maxCount)
    }

    /**
     * 把模型返回的「关键词」原文拆成标签。
     *
     * 旧实现是 `split(",").replace("-","").replace("*","")`：
     * 中文顿号分不开、`Chi-square` 这种词里的连字符被删掉、`A、B` 只去半边。
     */
    fun cleanKeywords(raw: String, maxCount: Int): List<String> =
        raw.split(KEYWORD_SEPARATORS)
            .map { stripDecorations(it) }
            .filter { it.isNotBlank() && it.length <= 24 && !it.endsWith("：") }
            .distinct()
            .take(maxCount)

    /**
     * 去掉一条文本两头的 Markdown 装饰：项目符号、编号、成对或单边的 `**`、反引号。
     *
     * 实机数据：`- 事件AB恰好发生一个的表示方法` 经过旧代码的
     * `dropWhile { it=='*' }` 后变成 `事件AB恰好发生一个的表示方法**`——开头剥干净、
     * 结尾留两个星号，显示在「重点」卡片里就是一条带星号的重点。
     */
    fun stripDecorations(line: String): String {
        var s = line.replace(BULLET_PREFIX, "").trim()
        if (s.length > 4 && s.startsWith("**") && s.endsWith("**")) {
            s = s.substring(2, s.length - 2).trim()
        }
        if (s.length > 2 && s.startsWith("`") && s.endsWith("`")) {
            s = s.substring(1, s.length - 1).trim()
        }
        // 只剩一边的星号（模型偶尔写到一半就换行）
        s = s.removePrefix("**").removeSuffix("**").trim()
        return s
    }
}
