package com.lecturepal.app.domain.repository

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiQA
import com.lecturepal.app.domain.model.AiSearchHit
import kotlinx.coroutines.flow.Flow

interface IAiResultRepo {

    fun getAnalysisResults(lectureId: String): Flow<List<AiAnalysisResult>>

    suspend fun getLatestAnalysis(lectureId: String): AiAnalysisResult?

    suspend fun saveAnalysis(lectureId: String, providerType: String, result: AiAnalysisResult): Result<Unit>

    /**
     * 跨讲座搜索摘要 / 重点 / 关键词；每场讲座只返回最新一条分析。
     * 入参是用户原始输入，LIKE 转义由实现层负责（与字幕搜索同一约定）。
     */
    suspend fun searchAnalyses(query: String, limit: Int = 50): List<AiSearchHit>
}