package com.lecturepal.app.data.local.entity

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
    val correctionStatus: String = "PENDING",
    val correctionMode: String = "",
    val sessionRelativeMs: Long = 0L,
    val galleryUri: String? = null
)