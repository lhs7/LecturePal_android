package com.lecturepal.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "subtitles",
    foreignKeys = [
        ForeignKey(
            entity = LectureSessionEntity::class,
            parentColumns = ["lectureId"],
            childColumns = ["lectureId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("lectureId"), Index("startTimeMs")]
)
data class SubtitleEntity(
    @PrimaryKey val subtitleId: String,
    val lectureId: String,
    val text: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val confidence: Float = -1f,
    val orderIndex: Int = 0,
    val createTime: Long = System.currentTimeMillis(),
    /** 说话人标签（diarization 产出，未分析为空串）。v9 新增（MIGRATION_8_9 补列）。 */
    @ColumnInfo(defaultValue = "''") val speakerLabel: String = ""
)