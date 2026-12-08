package com.lecturepal.app.core

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 加密 API Key 存储
 *
 * 使用 Android Keystore + EncryptedSharedPreferences：
 *   - API Key 不以明文存储
 *   - UI 只显示掩码：••••••••abcd
 *
 * 🔴 容错处理（勿回退）：
 * `androidx.security:security-crypto:1.1.0-alpha06` 有记录在案的 Keystore 崩溃
 * （`AEADBadTagException` / `KeyStoreException: Signature/MAC verification failed`，
 * 见 tink#535 / #39，多见于 Pixel 系列与系统升级后 Keystore 校验失败）。
 * 此前 `EncryptedSharedPreferences.create()` 直接在构造里抛异常会导致：
 *   - 注入失败 → 整个 app 启动即崩；或
 *   - 三个 AI Provider 的 key/model 全部读不到 → 设置页显示"已配置"却提示"请先配置"。
 * 现在初始化失败时清空加密文件重建（代价仅是让用户重填 key），getter 全部防御性返回 null。
 * 中期方向：迁到 DataStore + 直接用 Android Keystore（Google 已在稳定版 1.1.0 deprecated 本库全部 API）。
 */
@Singleton
class EncryptedPrefsManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences? = createPrefs()

    private fun createPrefs(): SharedPreferences? {
        return try {
            buildPrefs()
        } catch (e: Exception) {
            // 🔴 Keystore 损坏 / key 校验失败：清空加密文件后重建。
            // 这会丢掉已存的 key，但比整 app 崩溃或静默失效好——用户重填一次即可恢复。
            Log.e(TAG, "EncryptedSharedPreferences 初始化失败，尝试清空重建", e)
            try {
                context.deleteSharedPreferences(PREFS_NAME)
                // 部分机型 deleteSharedPreferences 对加密文件不彻底，再显式删文件兜底
                File(context.filesDir, "../../shared_prefs/$PREFS_NAME.xml").delete()
                buildPrefs()
            } catch (e2: Exception) {
                Log.e(TAG, "EncryptedSharedPreferences 重建失败，加密存储将不可用", e2)
                null
            }
        }
    }

    private fun buildPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    companion object {
        private const val TAG = "EncryptedPrefsManager"
        private const val PREFS_NAME = "lecturepal_secure_prefs"
        private const val KEY_API_KEY_PREFIX = "api_key_"
        private const val KEY_MODEL_PREFIX = "model_"
        private const val KEY_BASE_URL_PREFIX = "base_url_"
        private const val KEY_CURRENT_PROVIDER = "current_provider"
    }

    fun saveApiKey(providerId: String, apiKey: String) {
        prefs?.edit()?.putString(KEY_API_KEY_PREFIX + providerId, apiKey)?.apply()
            ?: Log.e(TAG, "加密存储不可用，saveApiKey($providerId) 已丢弃")
    }

    fun getApiKey(providerId: String): String? {
        return prefs?.getString(KEY_API_KEY_PREFIX + providerId, null)
    }

    fun hasApiKey(providerId: String): Boolean {
        return !getApiKey(providerId).isNullOrEmpty()
    }

    fun saveModel(providerId: String, model: String) {
        prefs?.edit()?.putString(KEY_MODEL_PREFIX + providerId, model)?.apply()
            ?: Log.e(TAG, "加密存储不可用，saveModel($providerId) 已丢弃")
    }

    fun getModel(providerId: String): String? {
        return prefs?.getString(KEY_MODEL_PREFIX + providerId, null)
    }

    fun saveBaseUrl(providerId: String, baseUrl: String) {
        prefs?.edit()?.putString(KEY_BASE_URL_PREFIX + providerId, baseUrl)?.apply()
            ?: Log.e(TAG, "加密存储不可用，saveBaseUrl($providerId) 已丢弃")
    }

    fun getBaseUrl(providerId: String): String? {
        return prefs?.getString(KEY_BASE_URL_PREFIX + providerId, null)
    }

    fun setCurrentProvider(providerId: String) {
        prefs?.edit()?.putString(KEY_CURRENT_PROVIDER, providerId)?.apply()
            ?: Log.e(TAG, "加密存储不可用，setCurrentProvider($providerId) 已丢弃")
    }

    fun getCurrentProvider(): String? {
        return prefs?.getString(KEY_CURRENT_PROVIDER, null)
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