package com.lecturepal.service

import android.content.Context
import org.vosk.Model
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Vosk 语音模型管理器
 *
 * 管理 Vosk 离线语音模型的加载、复制和生命周期。
 * 模型复制和校验逻辑统一由 VoskModelAssets 处理。
 */
@Singleton
class VoskModelManager @Inject constructor(
    private val context: Context
) {
    companion object {
        private const val TAG = "LecturePal_VoskModel"
        private const val SAMPLE_RATE = 16000f
    }

    private var model: Model? = null

    /**
     * 获取 Vosk 模型，按需加载
     *
     * @return 加载好的 Model 实例
     * @throws IllegalStateException 如果模型加载失败
     */
    @Synchronized
    fun getModel(): Model {
        model?.let { return it }

        val modelDir = VoskModelAssets.ensureModelReady(context)

        // Model() 创建前最终验证
        val validation = VoskModelAssets.validateModelDir(modelDir)
        if (!validation.ready) {
            android.util.Log.e(TAG, "VOSK_MODEL_INVALID reason=${validation.errorReason}")
            throw IllegalStateException("Vosk model invalid: ${validation.errorReason}")
        }

        val loadedModel = try {
            Model(modelDir.absolutePath)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to load Vosk model: ${e.message}", e)
            throw IllegalStateException("Vosk model load failed: ${e.message}", e)
        }

        model = loadedModel
        android.util.Log.d(TAG, "VOSK_MODEL_LOADED path=${modelDir.absolutePath}")
        return loadedModel
    }

    /**
     * 获取采样率（Vosk 模型固定 16kHz）
     */
    fun getSampleRate(): Float = SAMPLE_RATE

    /**
     * 检查模型是否可用
     */
    fun isModelAvailable(): Boolean {
        return try {
            val modelDir = File(context.filesDir, VoskModelAssets.MODEL_ASSET_PATH)
            VoskModelAssets.validateModelDir(modelDir).ready
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 释放模型资源
     */
    @Synchronized
    fun release() {
        try {
            model?.close()
        } catch (_: Exception) {}
        model = null
    }
}