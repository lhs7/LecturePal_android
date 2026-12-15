package com.lecturepal.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// 🔴 @ColumnInfo(defaultValue) 不是装饰：本表由 MIGRATION_5_6 以 CREATE TABLE ... DEFAULT ...
// 建成，MigrationTestHelper 校验对 defaultValue 逐项严格比对（schema JSON undefined ≠
// 数据库实际默认值即失败）。Kotlin 构造默认值不进 schema，必须用 @ColumnInfo 声明
// 与迁移 SQL 完全一致的默认值（2026-12-15 真机迁移测试揪出）。
//
// 🔴 indices = [Index("lectureId")] 同理：MIGRATION_5_6 建表后补了
// index_ai_results_lectureId，实体必须同步声明，否则新装库（Room 按实体建表）
// 会缺这个索引——此前新装与升级的库结构不一致，又是真机迁移测试揪出的。
@Entity(tableName = "ai_results", indices = [Index("lectureId")])
data class AiResultEntity(
    @PrimaryKey val resultId: String,
    val lectureId: String,
    /** 摘要文本 */
    @ColumnInfo(defaultValue = "''") val summaryText: String = "",
    /** 重点内容（JSON 数组） */
    @ColumnInfo(defaultValue = "'[]'") val keyPointsJson: String = "[]",
    /** 知识图谱（JSON 字符串） */
    @ColumnInfo(defaultValue = "'{}'") val knowledgeGraphJson: String = "{}",
    /** 关键词（JSON 数组） */
    @ColumnInfo(defaultValue = "'[]'") val keywordsJson: String = "[]",
    /** AI 提供商类型 */
    @ColumnInfo(defaultValue = "'openai'") val providerType: String = "openai",
    /** 分析状态 */
    @ColumnInfo(defaultValue = "'PENDING'") val status: String = "PENDING",
    @ColumnInfo(defaultValue = "''") val errorMessage: String = "",
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
)