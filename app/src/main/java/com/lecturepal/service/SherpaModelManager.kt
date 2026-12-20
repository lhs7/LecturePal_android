package com.lecturepal.service

import android.content.Context
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sherpa-ONNX 识别器管理器（由原 VoskModelManager 迁移而来）
 *
 * 管理 OnlineRecognizer 的按需创建与生命周期。Sherpa 的模型直接从
 * AssetManager 加载（newFromAsset），不需要复制到 filesDir，因此相比
 * 旧 Vosk 省去 ensureModelReady 的复制步骤，只保留校验 + 创建。
 *
 * OnlineRecognizer 的构造是重量级操作（加载 ~95MB 模型、构建解码图），
 * 由 @Singleton 常驻缓存，首次 ASR 用时加载，之后复用（与旧 Vosk 一致）。
 *
 * 2026-12-20：热词改成**随每条 stream 传入**（`createStream(hotwords)`），
 * 识别器本身不再携带热词，所以这里没有任何「热词变了要重建」的逻辑——
 * 用户改热词后下一场转写直接生效，也不需要 release 正在被别的转写使用的实例。
 * （旧实现传 `hotwordsFile`，但 AssetManager 加载路径下 sherpa 只认 APK 资产，
 * 见 [SherpaModelAssets.buildRecognizerConfig] 的注释。）
 */
@Singleton
class SherpaModelManager @Inject constructor(
    // 🔴 必须 @ApplicationContext：Hilt 对裸 Context 无绑定。原 VoskModelManager 因是
    // 死代码（从未被注入）没暴露此问题；现在真实被注入，裸 Context 会让 Hilt 编译失败。
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "LecturePal_SherpaModel"
    }

    private var recognizer: OnlineRecognizer? = null

    /**
     * 获取 Sherpa 识别器，按需加载（首次之后直接复用缓存实例）
     *
     * @return 加载好的 OnlineRecognizer 实例
     * @throws IllegalStateException 如果模型加载失败
     */
    @Synchronized
    fun getRecognizer(): OnlineRecognizer {
        recognizer?.let { return it }
        return createRecognizer().also { recognizer = it }
    }

    @Synchronized
    private fun createRecognizer(): OnlineRecognizer {
        val validation = SherpaModelAssets.validateModelDir(context)
        if (!validation.ready) {
            android.util.Log.e(TAG, "SHERPA_MODEL_INVALID reason=${validation.errorReason}")
            throw IllegalStateException("Sherpa model invalid: ${validation.errorReason}")
        }

        val created = try {
            OnlineRecognizer(
                context.assets,
                SherpaModelAssets.buildRecognizerConfig()
            )
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to load Sherpa model: ${e.message}", e)
            throw IllegalStateException("Sherpa model load failed: ${e.message}", e)
        }

        android.util.Log.d(TAG, "SHERPA_MODEL_LOADED dir=${SherpaModelAssets.MODEL_ASSET_DIR}")
        return created
    }

    /**
     * 检查模型是否可用（assets 校验，不触发加载）
     */
    fun isModelAvailable(): Boolean {
        return try {
            SherpaModelAssets.validateModelDir(context).ready
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 释放识别器资源（整个进程级别，只在确认没有转写进行时调用）
     */
    @Synchronized
    fun release() {
        try {
            recognizer?.release()
        } catch (_: Exception) {}
        recognizer = null
    }
}
