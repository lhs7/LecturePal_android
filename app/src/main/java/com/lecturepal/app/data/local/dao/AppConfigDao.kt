package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.AppConfigEntity

@Dao
interface AppConfigDao {

    @Query("SELECT * FROM app_config WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun getGlobalConfig(): AppConfigEntity?

    @Upsert
    suspend fun upsertConfig(config: AppConfigEntity)

    @Query("UPDATE app_config SET defaultVideoQuality = :quality, updateTime = :updateTime WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun updateVideoQuality(quality: String, updateTime: Long = System.currentTimeMillis())

    @Query("UPDATE app_config SET autoSaveAlbum = :autoSave, updateTime = :updateTime WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun updateAutoSaveAlbum(autoSave: Boolean, updateTime: Long = System.currentTimeMillis())

    @Query("UPDATE app_config SET enableSubtitle = :enable, updateTime = :updateTime WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun updateEnableSubtitle(enable: Boolean, updateTime: Long = System.currentTimeMillis())

    @Query("UPDATE app_config SET lastSessionId = :sessionId, updateTime = :updateTime WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun updateLastSessionId(sessionId: String, updateTime: Long = System.currentTimeMillis())

    @Query("UPDATE app_config SET versionCode = :version, updateTime = :updateTime WHERE configKey = 'GLOBAL_CONFIG'")
    suspend fun updateVersionCode(version: Int, updateTime: Long = System.currentTimeMillis())

    @Query("DELETE FROM app_config")
    suspend fun deleteAllConfig()
}