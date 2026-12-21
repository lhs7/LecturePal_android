package com.lecturepal.app.domain.agent

/**
 * 一轮已完成的问答（多轮追问用）。
 *
 * 只保留「问题 + 最终回答」两段文本：当时的工具轨迹、检索到的原文都留在那一轮里。
 * 回放进上下文既贵，又会让模型把**旧的**检索结果当成**新**证据——
 * 用户追问「第三点呢」时它可能直接引用上一次的查询结果，而不是重新查。
 */
data class AgentQaTurn(val question: String, val answer: String)

/**
 * 多轮追问的上下文裁剪（2026-12-21）。
 *
 * 此前「问这节课」每次提问都是独立的一轮（[AgentQaUseCase.ask] 没有历史参数），
 * 追问「那第三点呢」接不上，用户得把问题重打一遍。
 * 把历史塞进上下文很直接，但不能无限塞：一场课问上十轮，光历史就顶掉了
 * 工具结果的预算。这里只做两件事，且**只在运行时里做一次**，调用方不必各自防重：
 *
 * 1. **只留最近 [maxTurns] 轮** —— 越早的内容通常已经被总结进后续回答；
 * 2. **总字符数不超过 [maxChars]** —— 超了从最旧的整轮开始丢；
 *    单轮本身就超预算时截断该轮答案的尾部，但**问题总是保留**（丢了问题，
 *    模型会对着答案答非所问）。
 *
 * 字符数是 token 的廉价代理：本项目不做分词，按「中文 1 字 ≈ 1 token、
 * 英文 4 字符 ≈ 1 token」粗估，[maxChars] 取 4000 已经足够安全。
 */
object AgentHistory {

    const val MAX_TURNS = 6
    const val MAX_CHARS = 4000

    private const val ELLIPSIS = "…"

    /**
     * @return 按时间正序、可直接回放进消息列表的历史（最新一轮在最后）。
     */
    fun trim(
        history: List<AgentQaTurn>,
        maxTurns: Int = MAX_TURNS,
        maxChars: Int = MAX_CHARS
    ): List<AgentQaTurn> {
        if (history.isEmpty() || maxTurns <= 0 || maxChars <= 0) return emptyList()

        val kept = ArrayList<AgentQaTurn>()
        var budget = maxChars

        // 从最新往前取：预算永远留给最近几轮，那才是用户正在追问的内容。
        for (turn in history.takeLast(maxTurns).asReversed()) {
            if (turn.question.isBlank() || turn.answer.isBlank()) continue
            val cost = turn.question.length + turn.answer.length
            if (cost <= budget) {
                kept += turn
                budget -= cost
                continue
            }
            // 一轮就超预算：能放下问题就留答案的开头，连问题都放不下就整轮跳过。
            val room = budget - turn.question.length - ELLIPSIS.length
            if (room <= 0) continue
            kept += turn.copy(answer = turn.answer.take(room) + ELLIPSIS)
            budget = 0
        }
        return kept.asReversed()
    }
}
