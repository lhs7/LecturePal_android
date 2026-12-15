package com.lecturepal.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "lecture_sessions")
data class LectureSessionEntity(
    @PrimaryKey val lectureId: String,
    val title: String,
    val durationMs: Long,
    val startTime: Long,
    val endTime: Long,
    val audioPath: String,
    val videoPath: String?,
    val imageCount: Int,
    val summaryText: String?,
    val isCompleted: Boolean,
    val isVideoGenerated: Boolean,
    val processingStatus: String = "PROCESSING_NONE",
    val processingProgress: Int = 0,
    val processingStage: String = "",
    val processingStageDetail: String = "",
    val lastError: String = "",
    val errorCode: Int = 0,
    val createTime: Long = System.currentTimeMillis(),
    // 🔴 以下 5 列由 MIGRATION_6_7 以 NOT NULL DEFAULT 加入；@ColumnInfo(defaultValue)
    // 必须与迁移 SQL 一致，否则 MigrationTestHelper 的 defaultValue 严格比对失败
    @ColumnInfo(defaultValue = "'RECORDING_IDLE'") val recordingState: String = "RECORDING_IDLE",
    @ColumnInfo(defaultValue = "'IDLE'") val pptState: String = "IDLE",
    @ColumnInfo(defaultValue = "'IDLE'") val transcriptionState: String = "IDLE",
    @ColumnInfo(defaultValue = "'IDLE'") val aiState: String = "IDLE",
    val subtitleSrtPath: String? = null,
    val subtitleVttPath: String? = null,
    @ColumnInfo(defaultValue = "0") val subtitleCueCount: Int = 0
)