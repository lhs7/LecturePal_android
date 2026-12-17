package com.lecturepal.app.domain.model

/**
 * 跨讲座搜索命中一条 AI 笔记（摘要 / 重点 / 关键词）。
 *
 * 与 [LectureSearchHit] 分开：字幕命中能定位到具体一秒，AI 笔记只能定位到讲座，
 * 所以不带 subtitleId，点击直接进详情页。
 */
data class AiSearchHit(
    val lectureId: String,
    val lectureTitle: String,
    val lectureStartTime: Long,
    val summary: String,
    val keyPoints: List<String> = emptyList(),
    val keywords: List<String> = emptyList()
) {

    /**
     * 结果卡片上显示的一段命中文本：优先截取摘要里关键词附近的一段，
     * 摘要没命中就取命中的那条重点，再退到命中的关键词。
     *
     * 摘要可能很长（几百字），整段塞进卡片会把列表撑爆，所以按关键词
     * 前后各 40 字裁剪，并在两端补省略号。
     */
    fun snippet(query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return summary
        val summaryIndex = summary.indexOf(q, ignoreCase = true)
        if (summaryIndex >= 0) return summary.windowAround(summaryIndex, q.length)
        keyPoints.firstOrNull { it.contains(q, ignoreCase = true) }?.let { return it }
        keywords.firstOrNull { it.contains(q, ignoreCase = true) }?.let { return "关键词：$it" }
        return summary
    }

    private fun String.windowAround(index: Int, length: Int): String {
        val start = (index - 40).coerceAtLeast(0)
        val end = (index + length + 40).coerceAtMost(this.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < this.length) "…" else ""
        return prefix + substring(start, end).replace('\n', ' ') + suffix
    }
}
