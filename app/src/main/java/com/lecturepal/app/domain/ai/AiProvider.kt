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

/** 厂商归属：国产排前面（国内用户申请 Key、网络与支付都更顺），海外放后面。 */
enum class AiProviderRegion(val label: String) {
    DOMESTIC("国内厂商"),
    OVERSEAS("海外厂商")
}

/**
 * AI 提供商类型枚举。
 *
 * **枚举顺序就是 UI 顺序与「多 Key 同时配置时的优先级」**（2026-12-22 调整）：
 * 国产在前、海外在后。想调顺序就调枚举，不要在 UI 或 UseCase 里另写排序表。
 *
 * 除 Claude / Gemini 外全部走 OpenAI 兼容协议，所以接一家的代码可复用到全部
 * （见 `OpenAiCompatibleProvider`）；新增一家仍要接上 Hilt 绑定，见 CLAUDE.md。
 */
enum class AiProviderType(
    val displayName: String,
    val apiKeyUrl: String,
    val region: AiProviderRegion,
    val description: String = "",
    val defaultModel: String = "",
    val defaultBaseUrl: String = "",
    /** 是否真正实现了 AiProvider；未实现的只保留枚举值，不在 UI 中提供选择（此前会在配置时被误映射到 OpenAI） */
    val isImplemented: Boolean = true,
    /** 是否 OpenAI 兼容协议：决定「问这节课」的 Agent 工具调用能否直接用，否则退回单轮问答 */
    val isOpenAiCompatible: Boolean = true
) {
    // ---- 国内厂商 ----

    SENSENOVA(
        displayName = "商汤日日新",
        apiKeyUrl = "https://platform.sensenova.cn",
        region = AiProviderRegion.DOMESTIC,
        description = "SenseNova 6.8 Flash-Lite · 国产 · OpenAI 兼容",
        defaultModel = "sensenova-6.8-flash-lite",
        defaultBaseUrl = "https://token.sensenova.cn/v1"
    ),
    DEEPSEEK(
        displayName = "DeepSeek",
        apiKeyUrl = "https://platform.deepseek.com/api_keys",
        region = AiProviderRegion.DOMESTIC,
        description = "DeepSeek-V3.2 · 国产 · OpenAI 兼容",
        defaultModel = "deepseek-chat",
        defaultBaseUrl = "https://api.deepseek.com/v1"
    ),
    QWEN(
        displayName = "通义千问",
        apiKeyUrl = "https://bailian.console.aliyun.com/",
        region = AiProviderRegion.DOMESTIC,
        description = "阿里云百炼 Qwen · 国产 · OpenAI 兼容",
        defaultModel = "qwen-plus",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    ),
    ZHIPU(
        displayName = "智谱GLM",
        apiKeyUrl = "https://open.bigmodel.cn/usercenter/apikeys",
        region = AiProviderRegion.DOMESTIC,
        description = "GLM-4.6 · 国产 · OpenAI 兼容",
        defaultModel = "glm-4.6",
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4"
    ),
    MOONSHOT(
        displayName = "Kimi",
        apiKeyUrl = "https://platform.moonshot.cn/console/api-keys",
        region = AiProviderRegion.DOMESTIC,
        description = "月之暗面 Kimi K3 · 国产 · OpenAI 兼容",
        defaultModel = "kimi-k3",
        defaultBaseUrl = "https://api.moonshot.cn/v1"
    ),
    DOUBAO(
        displayName = "豆包",
        apiKeyUrl = "https://console.volcengine.com/ark",
        region = AiProviderRegion.DOMESTIC,
        description = "火山方舟 · 国产 · OpenAI 兼容（模型名也可填接入点 ep-…）",
        defaultModel = "doubao-seed-2.1-pro",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3"
    ),
    ERNIE(
        displayName = "文心一言",
        apiKeyUrl = "https://console.bce.baidu.com/iam/#/iam/apikey/list",
        region = AiProviderRegion.DOMESTIC,
        description = "百度千帆 · 国产 · OpenAI 兼容",
        defaultModel = "ernie-4.5-turbo-128k",
        defaultBaseUrl = "https://qianfan.baidubce.com/v2"
    ),
    HUNYUAN(
        displayName = "腾讯混元",
        apiKeyUrl = "https://console.cloud.tencent.com/hunyuan/api-key",
        region = AiProviderRegion.DOMESTIC,
        description = "混元 TurboS · 国产 · OpenAI 兼容",
        defaultModel = "hunyuan-turbos-latest",
        defaultBaseUrl = "https://api.hunyuan.cloud.tencent.com/v1"
    ),
    SPARK(
        displayName = "讯飞星火",
        apiKeyUrl = "https://console.xfyun.cn/services/bm35",
        region = AiProviderRegion.DOMESTIC,
        description = "星火 4.0 Ultra · 国产 · OpenAI 兼容（Key 填 APIPassword）",
        defaultModel = "4.0Ultra",
        defaultBaseUrl = "https://spark-api-open.xf-yun.com/v1"
    ),
    MINIMAX(
        displayName = "MiniMax",
        apiKeyUrl = "https://platform.minimaxi.com/user-center/basic-information/interface-key",
        region = AiProviderRegion.DOMESTIC,
        description = "MiniMax M2.7 · 国产 · OpenAI 兼容",
        defaultModel = "MiniMax-M2.7",
        defaultBaseUrl = "https://api.minimaxi.com/v1"
    ),
    SILICONFLOW(
        displayName = "硅基流动",
        apiKeyUrl = "https://cloud.siliconflow.cn/account/ak",
        region = AiProviderRegion.DOMESTIC,
        description = "开源模型聚合（Qwen / DeepSeek / GLM）· 国产 · OpenAI 兼容",
        defaultModel = "Qwen/Qwen3-8B",
        defaultBaseUrl = "https://api.siliconflow.cn/v1"
    ),
    BAICHUAN(
        displayName = "百川",
        apiKeyUrl = "https://platform.baichuan-ai.com/console/apikey",
        region = AiProviderRegion.DOMESTIC,
        description = "Baichuan4 · 暂未接入",
        defaultModel = "Baichuan4",
        defaultBaseUrl = "https://api.baichuan-ai.com/v1",
        isImplemented = false
    ),

    // ---- 海外厂商 ----

    OPEN_AI(
        displayName = "OpenAI",
        apiKeyUrl = "https://platform.openai.com/api-keys",
        region = AiProviderRegion.OVERSEAS,
        description = "GPT-4o / GPT-4o-mini · 海外 · OpenAI 兼容",
        defaultModel = "gpt-4o-mini",
        defaultBaseUrl = "https://api.openai.com/v1"
    ),
    CLAUDE(
        displayName = "Claude",
        apiKeyUrl = "https://console.anthropic.com/settings/keys",
        region = AiProviderRegion.OVERSEAS,
        description = "Anthropic Claude · 海外 · 原生协议（问答无工具轨迹）",
        // claude-3-haiku-20240307 已过时，新 Key 调用会 404；换当前 Haiku 主力
        defaultModel = "claude-haiku-5-5",
        defaultBaseUrl = "https://api.anthropic.com/v1",
        isOpenAiCompatible = false
    ),
    GEMINI(
        displayName = "Gemini",
        apiKeyUrl = "https://aistudio.google.com/apikey",
        region = AiProviderRegion.OVERSEAS,
        description = "Google Gemini · 海外 · 原生协议（问答无工具轨迹）",
        defaultModel = "gemini-2.0-flash",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        isOpenAiCompatible = false
    );

    companion object {
        /** 真正实现了 AiProvider、可在 UI 中选用的提供商（顺序＝枚举顺序） */
        val implemented: List<AiProviderType> get() = entries.filter { it.isImplemented }

        /** 按归属分组，UI 用：国产组在前，空组自动省略 */
        fun implementedByRegion(): Map<AiProviderRegion, List<AiProviderType>> =
            AiProviderRegion.entries.associateWith { region ->
                implemented.filter { it.region == region }
            }.filterValues { it.isNotEmpty() }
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