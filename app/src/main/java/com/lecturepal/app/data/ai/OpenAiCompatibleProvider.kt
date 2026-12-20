package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.ai.KnowledgeEdge
import com.lecturepal.app.domain.ai.KnowledgeGraph
import com.lecturepal.app.domain.ai.KnowledgeNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * OpenAI 兼容协议的公共实现。
 *
 * 2026-12-19 抽出：商汤日日新（SenseNova）与 OpenAI 的协议完全一致
 * （`POST {base}/chat/completions` + `Authorization: Bearer`），差别只在
 * endpoint 与模型名。国内还有一批厂商（DeepSeek / 通义千问 / 智谱 / Moonshot /
 * 百川）走同一套协议，接一家就等于能接全部。
 *
 * 新增一家只需三步（缺一不可，见 CLAUDE.md「AI providers」）：
 * 1) [AiProviderType] 加枚举并把 `isImplemented` 设为 true；
 * 2) 继承本类，给出 [type] 与 [defaultEndpoint]；
 * 3) `AiAnalysisUseCase.providerFor()` 加分支。
 *
 * 设置页保存的 Base URL 会在这里生效（`getBaseUrl` 覆盖 [defaultEndpoint]）——
 * 商汤同一个 Key 可能对应 `token.sensenova.cn`（Token Plan）或
 * `api.sensenova.cn`（老开放平台）两套地址，用户能自己切。
 */
abstract class OpenAiCompatibleProvider(
    private val encryptedPrefs: EncryptedPrefsManager
) : AiProvider {

    /** 默认的完整 endpoint，例如 `https://api.openai.com/v1/chat/completions` */
    protected abstract val defaultEndpoint: String

    override val isConfigured: Boolean get() = apiKey.isNotBlank()

    // 🔴 apiKey/model 必须是实时从 EncryptedPrefsManager 读的 getter，
    // 不能退回「configure() 写内存变量」的老写法：
    //   - 冷启动后从未恢复 → 重启即「未配置」
    //   - 设置页保存的 model 从不被读取 → 用户改模型根本不生效
    protected val apiKey: String
        get() = encryptedPrefs.getApiKey(type.name) ?: ""

    override val model: String
        get() = encryptedPrefs.getModel(type.name) ?: type.defaultModel

    /** 设置页覆盖值优先；允许用户填 `https://xxx/v1` 或完整 endpoint 两种写法。 */
    private val endpoint: String
        get() {
            val override = encryptedPrefs.getBaseUrl(type.name)?.trim()?.trimEnd('/')
            if (override.isNullOrEmpty()) return defaultEndpoint
            return if (override.endsWith("/chat/completions")) override
            else "$override/chat/completions"
        }

    private val TAG = "LecturePal_AI"

    override suspend fun generateSummary(content: String, maxLength: Int): String = withContext(Dispatchers.IO) {
        val prompt = "请对以下讲座内容进行摘要总结，不超过${maxLength}字：\n\n$content"
        callApi(prompt)
    }

    override suspend fun extractKeyPoints(content: String, maxCount: Int): List<String> = withContext(Dispatchers.IO) {
        val prompt = "请从以下讲座内容中提取${maxCount}个重点，用列表形式返回：\n\n$content"
        val result = callApi(prompt)
        result.lines().filter { it.trim().startsWith("-") || it.trim().startsWith("*") || it.trim().firstOrNull()?.isDigit() == true }
            .map { it.trim().dropWhile { c -> c == '-' || c == '*' || c == ' ' || c.isDigit() || c == '.' }.trim() }
            .filter { it.isNotBlank() }
            .take(maxCount)
            .ifEmpty {
                result.lines().filter { it.isNotBlank() }.take(maxCount)
            }
    }

    override suspend fun generateKnowledgeGraph(content: String): KnowledgeGraph = withContext(Dispatchers.IO) {
        val prompt = "请分析以下讲座内容，提取关键概念及其关系，返回JSON格式：\n\n$content\n\n格式：{\"nodes\":[{\"id\":\"1\",\"label\":\"概念名\",\"category\":\"分类\",\"weight\":1.0}],\"edges\":[{\"sourceId\":\"1\",\"targetId\":\"2\",\"label\":\"关系\",\"weight\":1.0}]}"
        try {
            val result = callApi(prompt)
            val json = JSONObject(extractJson(result))
            val nodes = json.getJSONArray("nodes").let { array ->
                (0 until array.length()).map { i ->
                    val obj = array.getJSONObject(i)
                    KnowledgeNode(
                        id = obj.getString("id"),
                        label = obj.getString("label"),
                        category = obj.optString("category", ""),
                        weight = obj.optDouble("weight", 1.0).toFloat()
                    )
                }
            }
            val edges = json.getJSONArray("edges").let { array ->
                (0 until array.length()).map { i ->
                    val obj = array.getJSONObject(i)
                    KnowledgeEdge(
                        sourceId = obj.getString("sourceId"),
                        targetId = obj.getString("targetId"),
                        label = obj.optString("label", ""),
                        weight = obj.optDouble("weight", 1.0).toFloat()
                    )
                }
            }
            KnowledgeGraph(nodes, edges)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Knowledge graph parse failed: ${e.message}")
            KnowledgeGraph()
        }
    }

    override suspend fun extractKeywords(content: String, maxCount: Int): List<String> = withContext(Dispatchers.IO) {
        val prompt = "请从以下讲座内容中提取${maxCount}个关键词，用逗号分隔返回：\n\n$content"
        val result = callApi(prompt)
        result.split(",").map { it.trim().replace("-", "").replace("*", "") }.filter { it.isNotBlank() }.take(maxCount)
    }

    override suspend fun askQuestion(context: String, question: String): AiQA = withContext(Dispatchers.IO) {
        val prompt = "以下是一段讲座内容，请回答用户的问题。\n\n讲座内容：$context\n\n用户问题：$question"
        val answer = callApi(prompt)
        AiQA(question = question, answer = answer, confidence = 0.8f)
    }

    override suspend fun analyze(content: String): AiAnalysisResult = withContext(Dispatchers.IO) {
        // 四个分析项的 Prompt 相互独立（都只依赖 content），并发发出，
        // 总延迟从 4 RTT 降为约 1 RTT。任一失败即整体失败，与串行语义一致。
        val summaryDeferred = async { generateSummary(content) }
        val keyPointsDeferred = async { extractKeyPoints(content) }
        val knowledgeGraphDeferred = async { generateKnowledgeGraph(content) }
        val keywordsDeferred = async { extractKeywords(content) }
        android.util.Log.d(TAG, "AI_SUMMARY_COMPLETED")
        AiAnalysisResult(
            summaryDeferred.await(), keyPointsDeferred.await(),
            knowledgeGraphDeferred.await(), keywordsDeferred.await(), content
        )
    }

    protected suspend fun callApi(prompt: String): String = withContext(Dispatchers.IO) {
        if (!isConfigured) throw IllegalStateException("未配置 ${type.displayName} 的 API Key，请到「设置 → AI 服务」填写")

        val requestBody = JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
            put("temperature", 0.7)
            put("max_tokens", 2048)
        }

        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $apiKey")
            connection.doOutput = true
            connection.connectTimeout = 30000
            connection.readTimeout = 60000

            OutputStreamWriter(connection.outputStream).use { writer ->
                writer.write(requestBody.toString())
                writer.flush()
            }

            val responseCode = connection.responseCode
            if (responseCode != 200) {
                val error = connection.errorStream?.bufferedReader()?.readText() ?: "Unknown error"
                android.util.Log.e(TAG, "API error $responseCode: $error")
                throw IllegalStateException(apiErrorMessage(type.displayName, responseCode, error))
            }

            val response = connection.inputStream.bufferedReader().readText()
            val json = JSONObject(response)
            json.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        } finally {
            connection.disconnect()
        }
    }

    private fun extractJson(text: String): String {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else "{}"
    }
}
