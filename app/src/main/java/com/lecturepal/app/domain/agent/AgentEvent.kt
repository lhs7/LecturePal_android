package com.lecturepal.app.domain.agent

/** 回答里的一处时间锚点，UI 点一下就能跳到视频的那一秒。 */
data class AgentCitation(val label: String, val startMs: Long)

/** 执行过的一步工具调用（用于在气泡里展示「AI 做了什么」）。 */
data class AgentStep(val tool: String, val label: String, val ok: Boolean = true)

/**
 * 运行时对外的事件流。UI 直接 collect：工具开始 → 工具结束 → 完成 / 失败。
 *
 * 之所以是事件而不是「等一个最终结果」，是因为工具调用可能几十秒，
 * 用户需要看到「正在检索字幕」而不是一个转圈。
 */
sealed interface AgentEvent {
    /** 某个工具开始执行。[summary] 是给人看的一句话，例如「检索字幕：秩」。 */
    data class ToolStarted(val name: String, val summary: String) : AgentEvent

    /** 工具执行结束。[summary] 是结果摘要（截断），[ok] 为 false 表示工具报错。 */
    data class ToolFinished(val name: String, val ok: Boolean, val summary: String) : AgentEvent

    /** 得到最终回答。 */
    data class Completed(
        val answer: String,
        val citations: List<AgentCitation>,
        val steps: List<AgentStep> = emptyList()
    ) : AgentEvent

    /** 失败（未配置 Key / 超步数 / 模型空回答 / 网络错误）。 */
    data class Failed(val message: String) : AgentEvent
}

/**
 * 从回答文本里抽取 `[12:34]` / `[1:02:03]` 形式的时间锚点。
 *
 * 为什么要自己解析：引用是模型自由生成的文本，让模型直接吐 JSON 锚点会显著
 * 增加解析失败率；而「在方括号里写时间」是模型最自然、几乎不会错的行为。
 * 没有匹配就当没有引用，不影响回答本身。
 */
object AgentCitations {

    /**
     * 兼容两种写法：`[12:34]` 与区间 `[00:29-00:55]`（2026-12-19 真机发现）。
     * 模型讲「四个定理都在这段里」时会自然写成区间；只匹配单点的话，
     * 这种回答一条引用都抽不出来，用户点不动跳转。区间取起点。
     */
    private val TIMESTAMP = Regex(
        """\[(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\s*[-–—~至]\s*\d{1,2}:\d{2}(?::\d{2})?)?]"""
    )

    fun extract(answer: String): List<AgentCitation> {
        val seen = LinkedHashMap<Long, AgentCitation>()
        TIMESTAMP.findAll(answer).forEach { match ->
            val groups = match.groupValues
            val first = groups[1].toLongOrNull() ?: return@forEach
            val second = groups[2].toLongOrNull() ?: return@forEach
            val third = groups.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toLongOrNull()
            val (label, startMs) = if (third != null) {
                // H:MM:SS
                "$first:${groups[2]}:${groups[3]}" to
                    ((first * 3600) + (second * 60) + third) * 1000
            } else {
                // MM:SS
                "${groups[1]}:${groups[2]}" to (first * 60 + second) * 1000
            }
            seen.putIfAbsent(startMs, AgentCitation(label = label, startMs = startMs))
        }
        return seen.values.sortedBy { it.startMs }
    }

    /** 把毫秒格式化成 `MM:SS`（跨小时用 `H:MM:SS`），工具输出与提示词共用。 */
    fun formatTime(timeMs: Long): String {
        val totalSeconds = (timeMs / 1000).coerceAtLeast(0)
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }
}
