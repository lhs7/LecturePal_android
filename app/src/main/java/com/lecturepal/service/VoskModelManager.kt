package com.lecturepal.service

import android.content.Context
import org.vosk.Model
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Vosk 语音模型管理器
 *
 * 管理 Vosk 离线语音模型的加载、复制和生命周期。
 * 模型从 assets 目录复制到内部存储，首次加载后缓存。
 */
@Singleton
class VoskModelManager @Inject constructor(
    private val context: Context
) {
    companion object {
        private const val TAG = "LecturePal_VoskModel"
        private const val MODEL_ASSET_PATH = "vosk-model-small-cn-0.22"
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

        val modelDir = ensureModelCopied()
        val loadedModel = try {
            Model(modelDir.absolutePath)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to load Vosk model: ${e.message}", e)
            throw IllegalStateException("Vosk model load failed: ${e.message}", e)
        }

        model = loadedModel
        android.util.Log.d(TAG, "Vosk model loaded: ${modelDir.absolutePath}")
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
            val modelDir = File(context.filesDir, MODEL_ASSET_PATH)
            modelDir.exists() && modelDir.listFiles()?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 确保模型已复制到内部存储
     */
    private fun ensureModelCopied(): File {
        val modelDir = File(context.filesDir, MODEL_ASSET_PATH)

        if (modelDir.exists() && modelDir.listFiles()?.isNotEmpty() == true) {
            return modelDir
        }

        android.util.Log.d(TAG, "Copying Vosk model from assets to $modelDir")
        modelDir.mkdirs()

        try {
            val assetManager = context.assets
            copyAssetDirectory(MODEL_ASSET_PATH, modelDir)
            android.util.Log.d(TAG, "Vosk model copied successfully")
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to copy Vosk model files: ${e.message}", e)
            throw IllegalStateException("Vosk model copy failed: ${e.message}", e)
        }

        return modelDir
    }

    /**
     * 递归复制 assets 目录到目标路径
     */
    private fun copyAssetDirectory(assetPath: String, destDir: File) {
        val assetManager = context.assets
        val files = assetManager.list(assetPath) ?: return

        for (fileName in files) {
            val subPath = "$assetPath/$fileName"
            val destFile = File(destDir, fileName)

            val subFiles = assetManager.list(subPath)
            if (subFiles != null && subFiles.isNotEmpty()) {
                // 子目录，递归复制
                destFile.mkdirs()
                copyAssetDirectory(subPath, destFile)
            } else {
                // 文件，直接复制
                destFile.createNewFile()
                assetManager.open(subPath).use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }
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