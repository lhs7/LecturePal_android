package com.lecturepal.app.domain.repository

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.ai.AiQA
import kotlinx.coroutines.flow.Flow

interface IAiResultRepo {

    fun getAnalysisResults(lectureId: String): Flow<List<AiAnalysisResult>>

    suspend fun getLatestAnalysis(lectureId: String): AiAnalysisResult?

    suspend fun saveAnalysis(lectureId: String, providerType: String, result: AiAnalysisResult): Result<Unit>

    suspend fun deleteAnalysis(lectureId: String): Result<Unit>
}