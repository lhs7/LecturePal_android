package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.AiResultEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AiResultDao {

    @Query("SELECT * FROM ai_results WHERE lectureId = :lectureId ORDER BY createTime DESC")
    fun getResultsByLectureId(lectureId: String): Flow<List<AiResultEntity>>

    @Query("SELECT * FROM ai_results WHERE lectureId = :lectureId ORDER BY createTime DESC LIMIT 1")
    suspend fun getLatestResultByLectureId(lectureId: String): AiResultEntity?

    @Query("SELECT * FROM ai_results WHERE resultId = :id")
    suspend fun getResultById(id: String): AiResultEntity?

    @Upsert
    suspend fun upsertResult(result: AiResultEntity)

    @Query("DELETE FROM ai_results WHERE resultId = :id")
    suspend fun deleteResultById(id: String)

    @Query("DELETE FROM ai_results WHERE lectureId = :lectureId")
    suspend fun deleteResultsByLectureId(lectureId: String)

    @Query("SELECT COUNT(*) FROM ai_results WHERE lectureId = :lectureId")
    suspend fun countResultsByLectureId(lectureId: String): Int
}