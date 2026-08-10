package com.lecturepal.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "ai_results")
data class AiResultEntity(
    @PrimaryKey val resultId: String,
    val lectureId: String,
    /** 摘要文本 */
    val summaryText: String = "",
    /** 重点内容（JSON 数组） */
    val keyPointsJson: String = "[]",
    /** 知识图谱（JSON 字符串） */
    val knowledgeGraphJson: String = "{}",
    /** 关键词（JSON 数组） */
    val keywordsJson: String = "[]",
    /** AI 提供商类型 */
    val providerType: String = "openai",
    /** 分析状态 */
    val status: String = "PENDING",
    val errorMessage: String = "",
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
)