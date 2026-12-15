package com.lecturepal.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "capture_images",
    foreignKeys = [
        ForeignKey(
            entity = LectureSessionEntity::class,
            parentColumns = ["lectureId"],
            childColumns = ["lectureId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("lectureId"), Index("audioTimestampUs")]
)
data class CaptureImageEntity(
    @PrimaryKey val captureId: String,
    val lectureId: String,
    val imagePath: String,
    val audioTimestampUs: Long,
    val correctedImagePath: String? = null,
    val orderIndex: Int = 0,
    val createTime: Long = System.currentTimeMillis(),
    // 🔴 以下 3 列由 MIGRATION_5_6 / 6_7 以 NOT NULL DEFAULT 加入；@ColumnInfo(defaultValue)
    // 必须与迁移 SQL 一致（MigrationTestHelper 对 defaultValue 严格比对）
    @ColumnInfo(defaultValue = "'PENDING'") val correctionStatus: String = "PENDING",
    @ColumnInfo(defaultValue = "''") val correctionMode: String = "",
    @ColumnInfo(defaultValue = "0") val sessionRelativeMs: Long = 0L,
    val galleryUri: String? = null
)