package com.lecturepal.app.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "audio_slices",
    foreignKeys = [
        ForeignKey(
            entity = LectureSessionEntity::class,
            parentColumns = ["lectureId"],
            childColumns = ["lectureId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("lectureId"), Index("startTimeUs")]
)
data class AudioSliceEntity(
    @PrimaryKey val sliceId: String,
    val lectureId: String,
    val slicePath: String,
    val startTimeUs: Long,
    val endTimeUs: Long,
    val durationUs: Long,
    val isProcessed: Boolean = false,
    val createTime: Long = System.currentTimeMillis()
)