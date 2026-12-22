package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.agent.AgentLlmClient
import com.lecturepal.app.domain.agent.AgentMessage
import com.lecturepal.app.domain.agent.AgentToolCall
import com.lecturepal.app.domain.agent.AgentToolSpec
import com.lecturepal.app.domain.agent.AgentTurn
import com.lecturepal.app.domain.ai.AiProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent 的 LLM 客户端：OpenAI 兼容的 function calling。
 *
 * 不复用 [OpenAiCompatibleProvider]：该类实现的是 `AiProvider`
 * 的六个「一次性分析」方法，协议是无工具的 chat/completions。Agent 需要
 * 的是 `tools` + `tool_calls` 的多轮协议，消息结构也不一样（assistant.tool_calls
 * 与 role=tool 的配对）。两者共用的只有 endpoint 解析与鉴权头，抽出来反而更绕。
 *
 * 覆盖范围：所有 OpenAI 兼容厂商（OpenAI、商汤日日新、DeepSeek、通义、智谱、Kimi、
 * 豆包、文心、混元、星火、MiniMax、硅基流动）。Claude 与 Gemini 的协议不同，
 * [AgentQaUseCase] 对它们退化成原来的单轮问答——能用，只是没有工具。
 */
@Singleton
class OpenAiAgentLlmClient @Inject constructor(
    private val encryptedPrefs: EncryptedPrefsManager,
    /** 厂商优先级与「当前厂商」口径统一走注册表，客户端不得另写顺序表。 */
    private val providers: AiProviderRegistry
) : AgentLlmClient {

    private val TAG = "LecturePal_AI"

    override suspend fun nextTurn(
        messages: List<AgentMessage>,
        tools: List<AgentToolSpec>,
        toolChoice: String
    ): AgentTurn = nextTurn(activeProviderType(), messages, tools, toolChoice)

    /**
     * 指定厂商的一次往返。
     *
     * 默认实现走 [activeProviderType]（OpenAI → Claude → Gemini → 商汤 的既有
     * 优先级），与 [AiAnalysisUseCase.getActiveProviderType] 保持一致的口径。
     */
    suspend fun nextTurn(
        type: AiProviderType,
        messages: List<AgentMessage>,
        tools: List<AgentToolSpec>,
        toolChoice: String = "auto"
    ): AgentTurn = withContext(Dispatchers.IO) {
        val apiKey = encryptedPrefs.getApiKey(type.name)?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("${type.displayName} API Key 未配置")
        val model = encryptedPrefs.getModel(type.name)?.takeIf { it.isNotBlank() } ?: type.defaultModel

        val body = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().also { array -> messages.forEach { array.put(it.toJson()) } })
            if (tools.isNotEmpty()) {
                put("tools", JSONArray().also { array ->
                    tools.forEach { spec ->
                        array.put(JSONObject().apply {
                            put("type", "function")
                            put("function", JSONObject().apply {
                                put("name", spec.name)
                                put("description", spec.description)
                                // parameters 本身就是 JSON 文本，直接塞进对象；
                                // 解析失败说明工具声明写错了，宁可抛也不发一个坏 schema。
                                put("parameters", JSONObject(spec.parametersJson))
                            })
                        })
                    }
                })
                put("tool_choice", toolChoice)
                // 关掉并行工具调用：商汤实机实测一轮返回 3 个 tool_calls，
                // 两轮就把 8 次预算吃光。串行执行还有个附带好处——UI 的轨迹行
                // 是逐条配对 ToolStarted/ToolFinished 的，并行会打乱顺序。
                put("parallel_tool_calls", false)
            }
            put("temperature", 0.3)
            put("max_tokens", 2048)
            // 商汤 6.8 默认开启思考模式（reasoning_effort=high），会先花几千 token
            // 想一遍再答；讲座问答是简单检索型任务，关掉能显著降延迟，也避免
            // 思考内容把 max_tokens 吃光导致 content 为空。
            if (type == AiProviderType.SENSENOVA) {
                put("reasoning_effort", "none")
            }
        }

        val connection = URL(endpointFor(type)).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.doOutput = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000

            OutputStreamWriter(connection.outputStream).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }

            val code = connection.responseCode
            if (code != 200) {
                val error = connection.errorStream?.bufferedReader()?.readText().orEmpty()
                android.util.Log.e(TAG, "AGENT_API_ERROR code=$code body=${error.take(300)}")
                throw IllegalStateException(apiErrorMessage(type.displayName, code, error))
            }

            val response = connection.inputStream.bufferedReader().readText()
            parseTurn(JSONObject(response))
        } catch (e: java.io.IOException) {
            // 网络层错误翻成中文：否则问答页会原样显示 `Unable to resolve host ...`
            throw IllegalStateException(networkErrorMessage(e) ?: (e.message ?: "网络请求失败"), e)
        } finally {
            connection.disconnect()
        }
    }

    private fun parseTurn(json: JSONObject): AgentTurn {
        val message = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        // 商汤等厂商会额外返回 `reasoning` 字段（思维链），这里刻意忽略：
        // 它不是给用户看的内容，也不能当作最终回答。
        val content = if (message.has("content") && !message.isNull("content")) {
            message.optString("content", "").takeIf { it.isNotBlank() }
        } else null

        val calls = message.optJSONArray("tool_calls")?.let { array ->
            (0 until array.length()).mapNotNull { index ->
                val call = array.optJSONObject(index) ?: return@mapNotNull null
                val function = call.optJSONObject("function") ?: return@mapNotNull null
                AgentToolCall(
                    id = call.optString("id", "call_$index"),
                    name = function.optString("name"),
                    arguments = parseArguments(function.optString("arguments"))
                )
            }
        }.orEmpty()

        return AgentTurn(content = content, toolCalls = calls)
    }

    /** `arguments` 是 JSON 字符串（OpenAI 规范），偶有厂商直接给对象。 */
    private fun parseArguments(raw: String): Map<String, Any?> {
        if (raw.isBlank()) return emptyMap()
        return try {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { key -> obj.opt(key) }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AGENT_ARGS_PARSE_FAILED raw=${raw.take(120)}")
            emptyMap()
        }
    }

    private fun endpointFor(type: AiProviderType): String {
        val override = encryptedPrefs.getBaseUrl(type.name)?.trim()?.trimEnd('/')
        if (override.isNullOrEmpty()) {
            return "${type.defaultBaseUrl.trimEnd('/')}/chat/completions"
        }
        return if (override.endsWith("/chat/completions")) override else "$override/chat/completions"
    }

    /**
     * 与 `AiAnalysisUseCase.getActiveProviderType()` 同一个口径（都来自 [AiProviderRegistry]）。
     * 旧实现这里自己排了 OPEN_AI → CLAUDE → GEMINI → SENSENOVA，接入国产厂商后
     * 两处顺序必然漂移，出现「分析用 DeepSeek、问答用 OpenAI」。
     */
    private fun activeProviderType(): AiProviderType = providers.activeType()
}

private fun AgentMessage.toJson(): JSONObject = when (this) {
    is AgentMessage.System -> JSONObject().put("role", "system").put("content", content)
    is AgentMessage.User -> JSONObject().put("role", "user").put("content", content)
    is AgentMessage.Assistant -> JSONObject().apply {
        put("role", "assistant")
        put("content", content)
        if (toolCalls.isNotEmpty()) {
            put("tool_calls", JSONArray().also { array ->
                toolCalls.forEach { call ->
                    array.put(JSONObject().apply {
                        put("id", call.id)
                        put("type", "function")
                        put("function", JSONObject().apply {
                            put("name", call.name)
                            put("arguments", JSONObject(call.arguments).toString())
                        })
                    })
                }
            })
        }
    }
    is AgentMessage.Tool -> JSONObject().apply {
        put("role", "tool")
        put("tool_call_id", callId)
        put("content", content)
    }
}
