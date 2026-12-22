package com.lecturepal.app.data.repository

import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.dao.AiResultDao
import com.lecturepal.app.data.local.entity.AiResultEntity
import com.lecturepal.app.data.local.escapeLike
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiOutputFormat
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.ai.KnowledgeEdge
import com.lecturepal.app.domain.ai.KnowledgeGraph
import com.lecturepal.app.domain.ai.KnowledgeNode
import com.lecturepal.app.domain.model.AiSearchHit
import com.lecturepal.app.domain.repository.IAiResultRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AiResultRepoImpl @Inject constructor(
    private val aiResultDao: AiResultDao
) : IAiResultRepo {

    private val TAG = "LecturePal_AI"

    override fun getAnalysisResults(lectureId: String): Flow<List<AiAnalysisResult>> {
        return aiResultDao.getResultsByLectureId(lectureId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override suspend fun getLatestAnalysis(lectureId: String): AiAnalysisResult? {
        return aiResultDao.getLatestResultByLectureId(lectureId)?.toDomain()
    }

    override suspend fun saveAnalysis(
        lectureId: String,
        providerType: String,
        result: AiAnalysisResult
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val entity = AiResultEntity(
                resultId = UUID.randomUUID().toString(),
                lectureId = lectureId,
                summaryText = result.summary,
                keyPointsJson = JSONArray(result.keyPoints).toString(),
                knowledgeGraphJson = result.knowledgeGraph.toJson(),
                keywordsJson = JSONArray(result.keywords).toString(),
                providerType = providerType,
                status = "COMPLETED",
                createTime = System.currentTimeMillis(),
                updateTime = System.currentTimeMillis()
            )
            aiResultDao.upsertResult(entity)
            android.util.Log.d(TAG, "AI_SUMMARY_COMPLETED lectureId=$lectureId")
            Result.success(Unit)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Save analysis failed: ${e.message}", e)
            Result.failure(500, e.message ?: "保存分析结果失败")
        }
    }

    /**
     * SQL 已按「讲座时间倒序 + 分析时间倒序」排好，`distinctBy` 取每场讲座最新一条。
     * JSON 解析失败时退化为空列表——搜索不该因为一条脏数据整场报错。
     */
    override suspend fun searchAnalyses(query: String, limit: Int): List<AiSearchHit> {
        return aiResultDao.searchAiResults(escapeLike(query), limit)
            .distinctBy { it.lectureId }
            .map { row ->
                AiSearchHit(
                    lectureId = row.lectureId,
                    lectureTitle = row.lectureTitle,
                    lectureStartTime = row.lectureStartTime,
                    summary = row.summaryText,
                    keyPoints = parseStringArray(row.keyPointsJson),
                    keywords = parseStringArray(row.keywordsJson)
                )
            }
    }

    private fun parseStringArray(json: String): List<String> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).map { arr.getString(it) }
    } catch (_: Exception) {
        emptyList()
    }

    private fun AiResultEntity.toDomain(): AiAnalysisResult {
        return AiAnalysisResult(
            summary = summaryText,
            // 读的时候也洗一遍：旧数据里已经存着
            // `事件AB恰好发生一个的表示方法**` 这种残尾星号，用户不会为了格式重新分析一次。
            // 清洗是纯函数、幂等，读侧兜一次比要求数据重跑便宜得多。
            keyPoints = try {
                val arr = JSONArray(keyPointsJson)
                (0 until arr.length()).map { AiOutputFormat.stripDecorations(arr.getString(it)) }
                    .filter { it.isNotBlank() }
            } catch (_: Exception) { emptyList() },
            knowledgeGraph = try {
                knowledgeGraphFromJson(knowledgeGraphJson)
            } catch (_: Exception) { KnowledgeGraph() },
            keywords = try {
                val arr = JSONArray(keywordsJson)
                (0 until arr.length()).map { AiOutputFormat.stripDecorations(arr.getString(it)) }
                    .filter { it.isNotBlank() }
            } catch (_: Exception) { emptyList() },
            rawContent = ""
        )
    }

    private fun KnowledgeGraph.toJson(): String {
        return JSONObject().apply {
            put("nodes", JSONArray(nodes.map { node ->
                JSONObject().apply {
                    put("id", node.id)
                    put("label", node.label)
                    put("category", node.category)
                    put("weight", node.weight)
                }
            }))
            put("edges", JSONArray(edges.map { edge ->
                JSONObject().apply {
                    put("sourceId", edge.sourceId)
                    put("targetId", edge.targetId)
                    put("label", edge.label)
                    put("weight", edge.weight)
                }
            }))
        }.toString()
    }

    private fun knowledgeGraphFromJson(json: String): KnowledgeGraph {
        val obj = JSONObject(json)
        val nodes = obj.getJSONArray("nodes").let { arr ->
            (0 until arr.length()).map { i ->
                val n = arr.getJSONObject(i)
                KnowledgeNode(n.getString("id"), n.getString("label"), n.optString("category"), n.optDouble("weight", 1.0).toFloat())
            }
        }
        val edges = obj.getJSONArray("edges").let { arr ->
            (0 until arr.length()).map { i ->
                val e = arr.getJSONObject(i)
                KnowledgeEdge(e.getString("sourceId"), e.getString("targetId"), e.optString("label"), e.optDouble("weight", 1.0).toFloat())
            }
        }
        return KnowledgeGraph(nodes, edges)
    }
}