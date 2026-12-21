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
    val sources: List<String> = emptyList(),
    /** Agent 模式下执行过的工具步骤（单轮问答为空）。 */
    val steps: List<com.lecturepal.app.domain.agent.AgentStep> = emptyList(),
    /** 回答里引用的时间锚点，UI 可点击跳到视频那一刻。 */
    val citations: List<com.lecturepal.app.domain.agent.AgentCitation> = emptyList(),
    /**
     * 失败气泡（"问答失败: …"）：只给用户看，**不参与多轮追问的上下文**。
     * 原先靠答案文本前缀判断，一句「问答失败」进了模型上下文就是纯噪音。
     */
    val isError: Boolean = false
)

/**
 * AI 提供商类型枚举
 */
enum class AiProviderType(
    val displayName: String,
    val apiKeyUrl: String,
    val description: String = "",
    val defaultModel: String = "",
    val defaultBaseUrl: String = "",
    /** 是否真正实现了 AiProvider；未实现的只保留枚举值，不在 UI 中提供选择（此前会在配置时被误映射到 OpenAI） */
    val isImplemented: Boolean = true
) {
    OPEN_AI(
        displayName = "OpenAI",
        apiKeyUrl = "https://platform.openai.com/api-keys",
        description = "GPT-4o / GPT-4o-mini",
        defaultModel = "gpt-4o-mini",
        defaultBaseUrl = "https://api.openai.com/v1"
    ),
    CLAUDE(
        displayName = "Claude",
        apiKeyUrl = "https://console.anthropic.com/settings/keys",
        description = "Anthropic Claude 3.5 Sonnet",
        defaultModel = "claude-3-haiku-20240307",
        defaultBaseUrl = "https://api.anthropic.com/v1"
    ),
    GEMINI(
        displayName = "Gemini",
        apiKeyUrl = "https://aistudio.google.com/apikey",
        description = "Google Gemini 2.0 Flash",
        defaultModel = "gemini-2.0-flash",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta"
    ),
    SENSENOVA(
        displayName = "商汤日日新",
        apiKeyUrl = "https://platform.sensenova.cn",
        description = "SenseNova 6.8 Flash-Lite · 国产 · OpenAI 兼容",
        defaultModel = "sensenova-6.8-flash-lite",
        defaultBaseUrl = "https://token.sensenova.cn/v1"
    ),
    DEEPSEEK(
        displayName = "DeepSeek",
        apiKeyUrl = "https://platform.deepseek.com/api_keys",
        description = "DeepSeek-V3 / DeepSeek-R1",
        defaultModel = "deepseek-chat",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        isImplemented = false
    ),
    QWEN(
        displayName = "通义千问",
        apiKeyUrl = "https://dashscope.console.aliyun.com/apiKey",
        description = "阿里云 Qwen-Max / Qwen-Plus",
        defaultModel = "qwen-max",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        isImplemented = false
    ),
    ZHIPU(
        displayName = "智谱GLM",
        apiKeyUrl = "https://open.bigmodel.cn/usercenter/apikeys",
        description = "GLM-4 / GLM-4-Flash",
        defaultModel = "glm-4",
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
        isImplemented = false
    ),
    MOONSHOT(
        displayName = "Moonshot",
        apiKeyUrl = "https://platform.moonshot.cn/console/api-keys",
        description = "Kimi / Moonshot-v1",
        defaultModel = "moonshot-v1-8k",
        defaultBaseUrl = "https://api.moonshot.cn/v1",
        isImplemented = false
    ),
    BAICHUAN(
        displayName = "百川",
        apiKeyUrl = "https://platform.baichuan-ai.com/console/apikey",
        description = "Baichuan4 / Baichuan3-Turbo",
        defaultModel = "Baichuan4",
        defaultBaseUrl = "https://api.baichuan-ai.com/v1",
        isImplemented = false
    );

    companion object {
        /** 真正实现了 AiProvider、可在 UI 中选用的提供商 */
        val implemented: List<AiProviderType> get() = entries.filter { it.isImplemented }
    }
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

    /** 当前生效的模型名（设置页覆盖值，未覆盖时用 AiProviderType.defaultModel） */
    val model: String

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