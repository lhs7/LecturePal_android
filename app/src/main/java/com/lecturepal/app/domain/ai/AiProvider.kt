package com.lecturepal.app.domain.ai

/**
 * AI 分析结果模型
 */
data class AiAnalysisResult(
    val summary: String = "",
    val keyPoints: List<String> = emptyList(),
    val knowledgeGraph: KnowledgeGraph = KnowledgeGraph(),
    val keywords: List<String> = emptyList(),
    val rawContent: String = ""
)

data class KnowledgeGraph(
    val nodes: List<KnowledgeNode> = emptyList(),
    val edges: List<KnowledgeEdge> = emptyList()
)

data class KnowledgeNode(
    val id: String,
    val label: String,
    val category: String = "",
    val weight: Float = 1.0f
)

data class KnowledgeEdge(
    val sourceId: String,
    val targetId: String,
    val label: String = "",
    val weight: Float = 1.0f
)

/**
 * AI 问答结果
 */
data class AiQA(
    val question: String,
    val answer: String,
    val confidence: Float = 0.0f,
    val sources: List<String> = emptyList()
)

/**
 * AI 提供商类型枚举
 */
enum class AiProviderType(val displayName: String) {
    OPEN_AI("OpenAI"),
    CLAUDE("Claude"),
    GEMINI("Gemini")
}

/**
 * AI 提供商接口
 *
 * 所有 AI 分析功能通过此接口抽象，不耦合具体模型。
 * 支持：OpenAI API、Claude API、Gemini API
 */
interface AiProvider {

    /** 提供商类型 */
    val type: AiProviderType

    /** 是否已配置 API Key */
    val isConfigured: Boolean

    /**
     * 生成文本摘要
     * @param content 原文内容（字幕文本、笔记等）
     * @param maxLength 最大摘要长度（字符数）
     * @return 摘要文本
     */
    suspend fun generateSummary(content: String, maxLength: Int = 500): String

    /**
     * 提取重点内容
     * @param content 原文内容
     * @param maxCount 重点条数
     * @return 重点列表
     */
    suspend fun extractKeyPoints(content: String, maxCount: Int = 5): List<String>

    /**
     * 生成知识图谱
     * @param content 原文内容
     * @return 知识图谱（节点 + 边）
     */
    suspend fun generateKnowledgeGraph(content: String): KnowledgeGraph

    /**
     * 提取关键词
     * @param content 原文内容
     * @param maxCount 关键词数量
     * @return 关键词列表
     */
    suspend fun extractKeywords(content: String, maxCount: Int = 10): List<String>

    /**
     * AI 问答
     * @param context 上下文（原文内容）
     * @param question 用户提问
     * @return AI 回答
     */
    suspend fun askQuestion(context: String, question: String): AiQA

    /**
     * 完整分析
     * @param content 原文内容
     * @return 完整分析结果
     */
    suspend fun analyze(content: String): AiAnalysisResult
}