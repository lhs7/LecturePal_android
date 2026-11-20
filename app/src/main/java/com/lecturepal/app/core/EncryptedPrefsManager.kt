package com.lecturepal.app.core

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 加密 API Key 存储
 *
 * 使用 Android Keystore + EncryptedSharedPreferences：
 *   - API Key 不以明文存储
 *   - UI 只显示掩码：••••••••abcd
 */
@Singleton
class EncryptedPrefsManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "lecturepal_secure_prefs",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    companion object {
        private const val KEY_API_KEY_PREFIX = "api_key_"
        private const val KEY_MODEL_PREFIX = "model_"
        private const val KEY_BASE_URL_PREFIX = "base_url_"
        private const val KEY_CURRENT_PROVIDER = "current_provider"
    }

    fun saveApiKey(providerId: String, apiKey: String) {
        prefs.edit().putString(KEY_API_KEY_PREFIX + providerId, apiKey).apply()
    }

    fun getApiKey(providerId: String): String? {
        return prefs.getString(KEY_API_KEY_PREFIX + providerId, null)
    }

    fun hasApiKey(providerId: String): Boolean {
        return !getApiKey(providerId).isNullOrEmpty()
    }

    fun saveModel(providerId: String, model: String) {
        prefs.edit().putString(KEY_MODEL_PREFIX + providerId, model).apply()
    }

    fun getModel(providerId: String): String? {
        return prefs.getString(KEY_MODEL_PREFIX + providerId, null)
    }

    fun saveBaseUrl(providerId: String, baseUrl: String) {
        prefs.edit().putString(KEY_BASE_URL_PREFIX + providerId, baseUrl).apply()
    }

    fun getBaseUrl(providerId: String): String? {
        return prefs.getString(KEY_BASE_URL_PREFIX + providerId, null)
    }

    fun setCurrentProvider(providerId: String) {
        prefs.edit().putString(KEY_CURRENT_PROVIDER, providerId).apply()
    }

    fun getCurrentProvider(): String? {
        return prefs.getString(KEY_CURRENT_PROVIDER, null)
    }

    /**
     * 获取 API Key 掩码显示
     * 例如：sk-abc123def → ••••••••def
     */
    fun getMaskedApiKey(providerId: String): String? {
        val key = getApiKey(providerId) ?: return null
        if (key.length <= 4) return "••••"
        return "••••••••${key.takeLast(4)}"
    }
}