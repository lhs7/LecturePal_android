package com.lecturepal.app.domain.usecase

/**
 * 长字幕的分块与检索。
 *
 * 为什么需要：一场两小时的课，字幕拼起来动辄三四万字，直接塞给模型会
 * ①超出上下文窗口 ②费用和延迟都随长度线性涨 ③中间段被"稀释"，摘要只反映开头。
 * 这是把「一次大请求」拆成「规划 → 分块 → 汇总」的最小实现（map-reduce），
 * 也是 LecturePal 走向 agent 式处理的第一步：先决定"看哪几段"，再让模型回答。
 *
 * 纯函数，不碰 IO / 模型，方便单测锁行为。
 */
object TranscriptChunker {

    /** 单块的目标字数。中文 6000 字约 4k~6k token，主流模型都吃得下。 */
    const val DEFAULT_MAX_CHARS = 6000

    /**
     * 按句子边界把长文本切成不超过 [maxChars] 的块。
     *
     * 🔴 ASR 出来的文本**经常没有标点**（本项目实测整场没有句号），所以
     * 除了标点还要认换行；如果连标点都没有，就退化成按长度硬切——
     * 硬切只会切在词中间，比"切不动直接超长"好。
     */
    fun chunk(text: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        require(maxChars > 0) { "maxChars must be positive" }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.length <= maxChars) return listOf(trimmed)

        val out = mutableListOf<String>()
        val buffer = StringBuilder()
        for (sentence in splitSentences(trimmed)) {
            if (sentence.length > maxChars) {
                // 先把攒着的吐出去，保证顺序不乱
                if (buffer.isNotEmpty()) {
                    out += buffer.toString().trim()
                    buffer.setLength(0)
                }
                var start = 0
                while (start < sentence.length) {
                    val end = minOf(start + maxChars, sentence.length)
                    out += sentence.substring(start, end).trim()
                    start = end
                }
                continue
            }
            if (buffer.length + sentence.length > maxChars && buffer.isNotEmpty()) {
                out += buffer.toString().trim()
                buffer.setLength(0)
            }
            buffer.append(sentence)
        }
        if (buffer.isNotEmpty()) out += buffer.toString().trim()
        return out.filter { it.isNotBlank() }
    }

    /**
     * 问答场景：只挑与问题最相关的若干块，而不是把整场字幕发过去。
     *
     * 检索用二元组命中数（中文没有空格，按词切不可靠），命中相同则保留原文顺序。
     * 文本本身不长时原样返回，不引入任何改写。
     */
    fun selectRelevant(
        text: String,
        question: String,
        maxChars: Int = DEFAULT_MAX_CHARS,
        topK: Int = 2
    ): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed

        val chunks = chunk(trimmed, maxChars)
        val terms = bigrams(question)
        if (terms.isEmpty()) return chunks.take(topK).joinToString("\n\n")

        val scored = chunks.mapIndexed { index, c ->
            Triple(index, c, terms.count { c.contains(it, ignoreCase = true) })
        }
        val hits = scored.filter { it.third > 0 }
            .sortedWith(compareByDescending<Triple<Int, String, Int>> { it.third }.thenBy { it.first })
            .take(topK)
        // 一个都没命中时退回开头几段，至少别让模型拿到空上下文
        val picked = if (hits.isEmpty()) chunks.take(topK) else hits.map { it.second }
        return picked.joinToString("\n\n")
    }

    /** 按标点 / 换行切句，标点保留在句尾。 */
    private fun splitSentences(text: String): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            if (ch in SENTENCE_ENDINGS) {
                out += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    /** 中文按二元组、英文按词，做一份轻量检索词表。 */
    private fun bigrams(text: String): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        val result = mutableSetOf<String>()
        // 英文 / 数字单词
        Regex("[A-Za-z0-9]{2,}").findAll(cleaned).forEach { result += it.value.lowercase() }
        // 连续中文片段的二元组
        Regex("[一-龥]{2,}").findAll(cleaned).forEach { match ->
            val s = match.value
            for (i in 0 until s.length - 1) result += s.substring(i, i + 2)
        }
        return result.toList()
    }

    private val SENTENCE_ENDINGS = charArrayOf('。', '！', '？', '；', '.', '!', '?', ';', '\n')
}
