package com.lecturepal.app.core

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 加密 API Key 存储（#10：已从 security-crypto 迁出）
 *
 * 存储方案：**Android Keystore AES/GCM（值加密）+ 普通 SharedPreferences（持久化）**
 *   - key 本体是 AndroidKeyStore 里的不可导出 256 位 AES key，不落盘
 *   - 每个值 = Base64(12 字节 IV ‖ GCM 密文)，key 名（api_key_xxx 等）不敏感保持明文
 *   - UI 只显示掩码：••••••••abcd
 *
 * 为什么持久化层不用 DataStore（TODO #10 原文建议 DataStore，此处有意偏离）：
 * 本类的调用契约是**同步 getter 实时读盘**（三个 AI Provider 的 apiKey/model 都是
 * 非 suspend 属性 getter，见 CLAUDE.md「Provider 装配方式」——勿回退）。DataStore
 * 的读取是 Flow/suspend，要兼容同步 getter 只能 runBlocking 或加内存缓存，
 * 两者都会破坏现有契约或重新引入"杀进程后状态不一致"的旧 bug。SharedPreferences
 * 做持久化 + Keystore 做加密，安全性等价且保持同步 API 不变。
 *
 * 🔴 容错处理（沿用 #1 的哲学，勿回退）：
 * Keystore key 可能因系统升级 / 锁屏凭据变更而永久失效（KeyPermanentlyInvalidatedException），
 * 或密文校验失败（AEADBadTagException）。策略：初始化失败 → 删 keystore alias +
 * 清存储文件重建（代价仅是用户重填 key）；单值解密失败 → 该值按"未配置"返回 null。
 * 宁可丢 key，不让 app 崩或静默失效。
 *
 * 旧数据迁移：security-crypto 已 EOL（1.1.0 稳定版即宣布终止支持），但其 AAR 暂时
 * 保留在依赖里，**仅供** 首次启动时把旧 `lecturepal_secure_prefs` 里的 key 迁移到新
 * 存储，迁移完成后旧文件删除。确认线上无旧版残留后可移除该依赖（见 OPTIMIZATION_TODO #10）。
 */
@Singleton
class EncryptedPrefsManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences? = createStore()

    private fun createStore(): SharedPreferences? {
        return try {
            openAndMigrate()
        } catch (e: Exception) {
            // 🔴 Keystore 损坏 / key 永久失效：删 alias + 清文件后重建一次。
            // 丢掉已存的 key，但比整 app 崩溃或静默失效好——用户重填一次即可恢复。
            Log.e(TAG, "加密存储初始化失败，尝试清空重建", e)
            try {
                resetKeyAndFiles()
                openAndMigrate()
            } catch (e2: Exception) {
                Log.e(TAG, "加密存储重建失败，加密存储将不可用", e2)
                null
            }
        }
    }

    private fun openAndMigrate(): SharedPreferences {
        getOrCreateSecretKey() // 确保 key 存在且可用（KeyGenerator 失败会在这里抛出）
        val store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        migrateFromLegacyIfNeeded(store)
        return store
    }

    /**
     * 首启动时把旧 EncryptedSharedPreferences（security-crypto）的数据迁入新存储。
     * 旧 key 名经 AES256_SIV 加密，但通过 `legacy.all` 读出的已是解密后的明文 key 名。
     * 旧文件读不出（正是 #1 的 Keystore 崩溃场景）→ 放弃迁移，用户重填 key。
     */
    private fun migrateFromLegacyIfNeeded(store: SharedPreferences) {
        if (store.getBoolean(KEY_MIGRATED, false)) return
        val legacyFile = File(context.applicationInfo.dataDir, "shared_prefs/$LEGACY_PREFS_NAME.xml")
        if (legacyFile.exists()) {
            try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                @Suppress("DEPRECATION")
                val legacy = EncryptedSharedPreferences.create(
                    context,
                    LEGACY_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
                var migrated = 0
                legacy.all.forEach { (key, value) ->
                    // 🔴 必须用参数传入的 store：此时还在 `prefs` 属性初始化器里，
                    // this.prefs 尚未赋值（为 null），走 encrypt(key, value) 会被静默丢弃。
                    if (value is String && encrypt(store, key, value)) migrated++
                }
                context.deleteSharedPreferences(LEGACY_PREFS_NAME)
                legacyFile.delete() // 部分机型 deleteSharedPreferences 不彻底，显式删文件兜底
                Log.d(TAG, "LEGACY_MIGRATION_DONE count=$migrated")
            } catch (e: Exception) {
                Log.e(TAG, "LEGACY_MIGRATION_SKIPPED 旧加密文件不可读，用户需重填 API key", e)
            }
        }
        store.edit { putBoolean(KEY_MIGRATED, true) }
    }

    // ================================================================
    // Android Keystore AES/GCM
    // ================================================================

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        try {
            (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
                return it.secretKey
            }
        } catch (e: Exception) {
            // UnrecoverableKeyException 等：条目还在但已经取不出来 → 删掉重建
            Log.e(TAG, "Keystore 条目不可用，删除重建", e)
            deleteKeyAlias()
        }
        return try {
            generateSecretKey()
        } catch (e: KeyPermanentlyInvalidatedException) {
            // 锁屏凭据变更等导致旧 key 永久失效：删掉重建（旧密文随之作废）
            Log.e(TAG, "Keystore key 永久失效，删除重建", e)
            deleteKeyAlias()
            generateSecretKey()
        }
    }

    private fun deleteKeyAlias() {
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            Log.e(TAG, "删除 Keystore alias 失败", e)
        }
    }

    /**
     * 判断是否为「key 已不可用」类异常。
     *
     * 🔴 `KeyPermanentlyInvalidatedException` 实际由 `Cipher.init` 抛出，**不是**
     * `KeyGenerator.generateKey` —— 此前把它 catch 在 generateSecretKey 外层，
     * 基本是条死路径：进程启动后 Keystore 条目失效时，每次 encrypt 都直接返回
     * false 被丢弃，而设置页仍显示「已保存」，Provider 的 getApiKey 恒为 null。
     */
    private fun isKeyInvalidated(e: Throwable): Boolean =
        e is KeyPermanentlyInvalidatedException ||
            e is java.security.UnrecoverableKeyException

    private fun generateSecretKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(store: SharedPreferences, key: String, plain: String): Boolean {
        return try {
            store.edit { putString(key, encryptRaw(plain, getOrCreateSecretKey())) }
            true
        } catch (e: Exception) {
            if (isKeyInvalidated(e)) {
                // 运行期失效：删 alias 重建 key，重试一次（旧密文已不可解，重写即可）
                try {
                    deleteKeyAlias()
                    store.edit { putString(key, encryptRaw(plain, generateSecretKey())) }
                    Log.w(TAG, "Keystore key 运行期失效，已重建并重写 $key")
                    return true
                } catch (e2: Exception) {
                    Log.e(TAG, "Keystore key 重建后仍加密失败，写入 $key 已丢弃", e2)
                    return false
                }
            }
            Log.e(TAG, "加密失败，写入 $key 已丢弃", e)
            false
        }
    }

    private fun encryptRaw(plain: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        // GCM 每次加密生成随机 12 字节 IV，必须与密文一起存
        val combined = cipher.iv + ciphertext
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    private fun encrypt(key: String, plain: String): Boolean {
        val store = prefs ?: run {
            Log.e(TAG, "加密存储不可用，写入 $key 已丢弃")
            return false
        }
        return encrypt(store, key, plain)
    }

    private fun decrypt(key: String): String? {
        val encoded = prefs?.getString(key, null) ?: return null
        return try {
            decryptRaw(encoded, getOrCreateSecretKey())
        } catch (e: Exception) {
            if (isKeyInvalidated(e)) {
                // 旧密文随旧 key 一起作废，重建 key 后该值只能按"未配置"处理
                deleteKeyAlias()
                try { generateSecretKey() } catch (_: Exception) { }
                Log.e(TAG, "Keystore key 运行期失效，$key 按未配置处理")
                return null
            }
            // 单值解密失败（AEADBadTag 等）→ 按"未配置"处理，与 #1 防御语义一致
            Log.e(TAG, "解密失败，$key 按未配置处理", e)
            null
        }
    }

    private fun decryptRaw(encoded: String, key: SecretKey): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, GCM_IV_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_BYTES, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(GCM_TAG_BITS, iv)
        )
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun resetKeyAndFiles() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            keyStore.deleteEntry(KEY_ALIAS)
        } catch (e: Exception) {
            Log.e(TAG, "删除 Keystore alias 失败", e)
        }
        context.deleteSharedPreferences(PREFS_NAME)
        File(context.applicationInfo.dataDir, "shared_prefs/$PREFS_NAME.xml").delete()
    }

    companion object {
        private const val TAG = "EncryptedPrefsManager"
        private const val PREFS_NAME = "lecturepal_secure_v2"
        private const val LEGACY_PREFS_NAME = "lecturepal_secure_prefs"
        private const val KEY_MIGRATED = "migrated_from_security_crypto"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "lecturepal_prefs_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128

        private const val KEY_API_KEY_PREFIX = "api_key_"
        private const val KEY_MODEL_PREFIX = "model_"
        private const val KEY_BASE_URL_PREFIX = "base_url_"
        private const val KEY_CURRENT_PROVIDER = "current_provider"
    }

    // ================================================================
    // 公开 API（与迁移前完全一致，调用方零改动）
    // ================================================================

    /** @return false 表示加密/写入失败（调用方必须提示用户，不能假装已保存） */
    fun saveApiKey(providerId: String, apiKey: String): Boolean {
        return encrypt(KEY_API_KEY_PREFIX + providerId, apiKey)
    }

    fun getApiKey(providerId: String): String? {
        return decrypt(KEY_API_KEY_PREFIX + providerId)
    }

    fun hasApiKey(providerId: String): Boolean {
        return !getApiKey(providerId).isNullOrEmpty()
    }

    fun saveModel(providerId: String, model: String): Boolean {
        return encrypt(KEY_MODEL_PREFIX + providerId, model)
    }

    fun getModel(providerId: String): String? {
        return decrypt(KEY_MODEL_PREFIX + providerId)
    }

    fun saveBaseUrl(providerId: String, baseUrl: String): Boolean {
        return encrypt(KEY_BASE_URL_PREFIX + providerId, baseUrl)
    }

    fun getBaseUrl(providerId: String): String? {
        return decrypt(KEY_BASE_URL_PREFIX + providerId)
    }

    fun setCurrentProvider(providerId: String) {
        encrypt(KEY_CURRENT_PROVIDER, providerId)
    }

    fun getCurrentProvider(): String? {
        return decrypt(KEY_CURRENT_PROVIDER)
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
