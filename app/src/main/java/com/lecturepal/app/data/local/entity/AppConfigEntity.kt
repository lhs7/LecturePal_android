package com.lecturepal.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "app_config")
data class AppConfigEntity(
    @PrimaryKey val configKey: String = "GLOBAL_CONFIG",
    val defaultVideoQuality: String = "1080P",
    val defaultAudioBitrate: Int = 128000,
    val autoSaveAlbum: Boolean = true,
    val enableSubtitle: Boolean = true,
    val lastSessionId: String = "",
    val versionCode: Int = 0,
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
)