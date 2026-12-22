package com.lecturepal.app.data.ai

import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiOutputFormat
import com.lecturepal.app.domain.ai.AiProvider
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.ai.KnowledgeGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeminiAiProvider @Inject constructor(
    private val encryptedPrefs: EncryptedPrefsManager
) : AiProvider {

    override val type: AiProviderType = AiProviderType.GEMINI
    override val isConfigured: Boolean get() = apiKey.isNotBlank()

    // 实时从加密存储读取，见 OpenAiProvider 注释
    private val apiKey: String
        get() = encryptedPrefs.getApiKey(type.name) ?: ""

    override val model: String
        get() = encryptedPrefs.getModel(type.name) ?: type.defaultModel

    private val TAG = "LecturePal_AI"

    private val baseUrl: String
        get() = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"

    override suspend fun generateSummary(content: String, maxLength: Int): String = withContext(Dispatchers.IO) {
        android.util.Log.d(TAG, "AI_SUMMARY_STARTED")
        val prompt = "请对以下讲座内容做一份复习用的摘要，不超过${maxLength}字，" +
            "按「这节课讲了什么 → 分几部分 → 每部分的核心结论」组织，可以分点。\n\n" +
            AiOutputFormat.AI_OUTPUT_FORMAT_RULE +
            "\n\n讲座内容：\n$content"
        callApi(prompt)
    }

    override suspend fun extractKeyPoints(content: String, maxCount: Int): List<String> = withContext(Dispatchers.IO) {
        val prompt = "请从以下讲座内容中提炼最多${maxCount}个复习重点，每个一行，以「- 」开头，" +
            "一行只讲一个结论，不加序号、不加粗、不写标题。\n\n" +
            AiOutputFormat.AI_OUTPUT_FORMAT_RULE +
            "\n\n讲座内容：\n$content"
        AiOutputFormat.cleanKeyPoints(callApi(prompt), maxCount)
    }

    override suspend fun generateKnowledgeGraph(content: String): KnowledgeGraph = withContext(Dispatchers.IO) {
        android.util.Log.d(TAG, "Knowledge graph generation not fully implemented for Gemini")
        KnowledgeGraph()
    }

    override suspend fun extractKeywords(content: String, maxCount: Int): List<String> = withContext(Dispatchers.IO) {
        val prompt = "请从以下讲座内容中提取${maxCount}个关键词（术语、概念、公式名），" +
            "用中文顿号「、」分隔，只输出关键词本身，不要编号、不要解释、不要加粗。\n\n" +
            "讲座内容：\n$content"
        AiOutputFormat.cleanKeywords(callApi(prompt), maxCount)
    }

    override suspend fun askQuestion(context: String, question: String): AiQA = withContext(Dispatchers.IO) {
        val prompt = "以下是一节课堂录像的转写内容，请回答用户的问题。\n\n" +
            AiOutputFormat.AI_OUTPUT_FORMAT_RULE +
            "\n\n讲座内容：$context\n\n用户问题：$question"
        val answer = callApi(prompt)
        AiQA(question = question, answer = answer, confidence = 0.8f)
    }

    override suspend fun analyze(content: String): AiAnalysisResult = withContext(Dispatchers.IO) {
        // 三个分析项相互独立，并发发出，总延迟从 3 RTT 降为约 1 RTT（见 OpenAiProvider）
        val summaryDeferred = async { generateSummary(content) }
        val keyPointsDeferred = async { extractKeyPoints(content, 5) }
        val keywordsDeferred = async { extractKeywords(content, 10) }
        android.util.Log.d(TAG, "AI_SUMMARY_COMPLETED")
        AiAnalysisResult(
            summary = summaryDeferred.await(),
            keyPoints = keyPointsDeferred.await(),
            keywords = keywordsDeferred.await(),
            rawContent = content
        )
    }

    private suspend fun callApi(prompt: String): String = withContext(Dispatchers.IO) {
        if (!isConfigured) throw IllegalStateException("未配置 Gemini 的 API Key，请到「设置 → AI 服务」填写")

        val requestBody = JSONObject().apply {
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put("text", prompt)
                        })
                    })
                })
            })
        }

        val connection = URL(baseUrl).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.setRequestProperty("Content-Type", "application/json")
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
                android.util.Log.e(TAG, "Gemini API error $responseCode: $error")
                throw IllegalStateException(apiErrorMessage("Gemini", responseCode, error))
            }

            val response = connection.inputStream.bufferedReader().readText()
            val json = JSONObject(response)
            json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        } catch (e: java.io.IOException) {
            // 网络层错误翻成中文：实机上原本显示 `Unable to resolve host ...`，
            // 用户会以为是 App 坏了。
            throw IllegalStateException(networkErrorMessage(e) ?: (e.message ?: "网络请求失败"), e)
        } finally {
            connection.disconnect()
        }
    }
}