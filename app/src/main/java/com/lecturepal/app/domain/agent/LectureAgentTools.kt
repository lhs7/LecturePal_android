package com.lecturepal.app.domain.agent

import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 中文二元组召回：给每行字幕打分，取命中最多的若干行。
 *
 * 为什么不上向量检索：讲座字幕的术语高度重复（"矩阵""秩""行列式"），
 * 二元组命中的召回在这个规模（几千行）上足够，而且**纯函数可单测**。
 * 见 docs/AGENT-ARCHITECTURE.md 3.2。
 *
 * 全部零分时返回前 [limit] 行而不是空——让模型至少能看到开场内容，
 * 也好于直接回「没找到」。
 */
fun rankSubtitles(subtitles: List<Subtitle>, query: String, limit: Int): List<Subtitle> {
    if (subtitles.isEmpty() || limit <= 0) return emptyList()
    val cleaned = query.filter { it.isLetterOrDigit() }
    if (cleaned.isEmpty()) return subtitles.take(limit)

    // 单个汉字（"秩""熵"）构不出二元组，退化为单字包含——这是最常见的查询形态，
    // 不能因为 bigram 需要两个字符就把它当「无查询」处理。
    val grams = bigrams(query)
    val scored = subtitles.mapIndexed { index, subtitle ->
        val text = subtitle.text
        val hits = if (grams.isNotEmpty()) grams.count { text.contains(it) }
        else if (text.contains(cleaned)) 1 else 0
        Triple(index, hits, subtitle)
    }
    val best = scored.filter { it.second > 0 }
        .sortedWith(compareByDescending<Triple<Int, Int, Subtitle>> { it.second }.thenBy { it.first })
        .take(limit)
    return (best.ifEmpty { scored.take(limit) }).map { it.third }
}

private fun bigrams(text: String): Set<String> {
    val cleaned = text.filter { it.isLetterOrDigit() }
    if (cleaned.length < 2) return emptySet()
    return (0 until cleaned.length - 1).map { cleaned.substring(it, it + 2) }.toSet()
}

/**
 * P0 的三个只读工具（docs/AGENT-ARCHITECTURE.md 2.2）。
 *
 * 都绑定在一场讲座上——P0 是「单讲座问答」，跨讲座检索留给 P1。
 * 字幕在第一次调用时懒加载并缓存：一轮问答里模型可能连续调两三次工具，
 * 每次都重查 Room 既慢又没必要。
 */
class LectureAgentTools(
    private val lectureId: String,
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo
) {

    private val cacheLock = Mutex()
    private var cachedSubtitles: List<Subtitle>? = null

    private suspend fun subtitles(): List<Subtitle> = cacheLock.withLock {
        cachedSubtitles ?: subtitleRepo.getSubtitlesByLectureId(lectureId).also { cachedSubtitles = it }
    }

    // 🔴 `all` 必须声明在三个工具属性**之后**：Kotlin 的属性按源码顺序初始化，
    // 提前引用会拿到尚未赋值的 null（类型非空，编译器不报错，运行时才炸）。
    val all: List<AgentTool> by lazy { listOf(searchSubtitles, getTranscript, getLectureMeta) }

    private val searchSubtitles = object : AgentTool {
        override val name = TOOL_SEARCH_SUBTITLES
        override val description =
            "在这节课的逐字稿里检索关键词，返回命中的字幕行与时间戳。问「老师怎么解释 X」这类问题时先用它。"
        override val parametersJson = """
            {"type":"object","properties":{
              "query":{"type":"string","description":"要检索的关键词或短语，中文"},
              "limit":{"type":"integer","description":"最多返回几行，默认 6，最大 20"}
            },"required":["query"]}
        """.trimIndent()

        override suspend fun execute(arguments: Map<String, Any?>): String {
            val query = arguments.stringArg("query") ?: throw IllegalArgumentException("缺少参数 query")
            val limit = (arguments.intArg("limit") ?: DEFAULT_SEARCH_LIMIT).coerceIn(1, MAX_SEARCH_LIMIT)
            val rows = rankSubtitles(subtitles(), query, limit)
            if (rows.isEmpty()) return "没有检索到与「$query」相关的字幕（这节课可能没有字幕）"
            return rows.joinToString("\n") {
                "[${AgentCitations.formatTime(it.startTimeMs)}] ${it.text}"
            }
        }
    }

    private val getTranscript = object : AgentTool {
        override val name = TOOL_GET_TRANSCRIPT
        override val description =
            "按时间区间读取逐字稿原文（带时间戳）。需要看某一段的完整上下文时用它，例如 12:00 到 14:30。"
        override val parametersJson = """
            {"type":"object","properties":{
              "start":{"type":"string","description":"开始时间，MM:SS 或 H:MM:SS，可省略表示从头"},
              "end":{"type":"string","description":"结束时间，MM:SS 或 H:MM:SS，可省略表示到结尾"},
              "maxChars":{"type":"integer","description":"最多返回多少字，默认 1800"}
            },"required":[]}
        """.trimIndent()

        override suspend fun execute(arguments: Map<String, Any?>): String {
            val all = subtitles()
            if (all.isEmpty()) return "这节课没有字幕数据"
            val startMs = arguments.stringArg("start")?.let { parseClock(it) }
            val endMs = arguments.stringArg("end")?.let { parseClock(it) }
            val maxChars = (arguments.intArg("maxChars") ?: DEFAULT_TRANSCRIPT_CHARS).coerceIn(200, MAX_TRANSCRIPT_CHARS)

            val builder = StringBuilder()
            for (row in all) {
                if (startMs != null && row.endTimeMs < startMs) continue
                if (endMs != null && row.startTimeMs > endMs) continue
                val line = "[${AgentCitations.formatTime(row.startTimeMs)}] ${row.text}"
                if (builder.length + line.length + 1 > maxChars) {
                    builder.append("\n…（已达长度上限，如需更多请缩小时间范围）")
                    break
                }
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(line)
            }
            return if (builder.isEmpty()) "该时间区间内没有字幕" else builder.toString()
        }
    }

    private val getLectureMeta = object : AgentTool {
        override val name = TOOL_GET_LECTURE_META
        override val description = "读取这节课的基本信息：标题、时长、字幕条数、已有的 AI 摘要。"
        override val parametersJson = """{"type":"object","properties":{},"required":[]}"""

        override suspend fun execute(arguments: Map<String, Any?>): String {
            val session = lectureRepo.getSessionById(lectureId).data
                ?: return "找不到这节课的记录"
            val subtitleCount = subtitles().size
            val minutes = session.durationMs / 60_000
            val summary = session.summaryText?.takeIf { it.isNotBlank() } ?: "（暂无 AI 摘要）"
            return buildString {
                appendLine("标题：${session.title}")
                appendLine("时长：${minutes} 分钟")
                appendLine("字幕条数：$subtitleCount")
                append("已有摘要：$summary")
            }
        }
    }

    companion object {
        const val TOOL_SEARCH_SUBTITLES = "search_subtitles"
        const val TOOL_GET_TRANSCRIPT = "get_transcript"
        const val TOOL_GET_LECTURE_META = "get_lecture_meta"

        const val DEFAULT_SEARCH_LIMIT = 6
        const val MAX_SEARCH_LIMIT = 20
        const val DEFAULT_TRANSCRIPT_CHARS = 1800
        const val MAX_TRANSCRIPT_CHARS = 6000
    }
}

// ---- 参数读取的小工具：模型给的参数类型并不可靠（"5" 而不是 5），一律宽松解析 ----

internal fun Map<String, Any?>.stringArg(key: String): String? {
    val value = this[key] ?: return null
    return value.toString().takeIf { it.isNotBlank() }
}

internal fun Map<String, Any?>.intArg(key: String): Int? {
    val value = this[key] ?: return null
    return when (value) {
        is Number -> value.toInt()
        else -> value.toString().trim().toIntOrNull()
    }
}

/** `12:34` / `1:02:03` / 纯秒数 → 毫秒。解析不出来按 null 处理（等于不限）。 */
internal fun parseClock(value: String): Long? {
    val parts = value.trim().split(':').mapNotNull { it.trim().toLongOrNull() }
    if (parts.isEmpty() || parts.size > 3) return null
    return when (parts.size) {
        1 -> parts[0] * 1000
        2 -> (parts[0] * 60 + parts[1]) * 1000
        else -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000
    }
}
