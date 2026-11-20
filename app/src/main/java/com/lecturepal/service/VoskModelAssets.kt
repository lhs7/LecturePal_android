package com.lecturepal.service

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Vosk 模型 Assets 复制与校验工具
 *
 * 统一管理 Vosk 模型的复制、验证、自愈逻辑。
 * 供 VoskModelManager 和 VoskSubtitleDataSource 共用，避免重复实现。
 *
 * 校验链：
 *   1. 目录存在
 *   2. 递归文件数量 > 0
 *   3. 递归总字节数 > 0
 *   4. 关键子目录存在（am / conf / graph）
 *   5. model.conf 文件存在
 *
 * 自愈：如果目录存在但 fileCount==0 或 totalBytes==0，删除损坏目录后重新复制。
 */
object VoskModelAssets {

    private const val TAG = "LecturePal_VoskModel"
    const val MODEL_ASSET_PATH = "vosk-model-small-cn-0.22"

    /** 关键子目录列表（至少一个存在即认为模型有效） */
    private val REQUIRED_SUBDIRS = listOf("am", "conf", "graph")

    /** 模型校验结果 */
    data class ModelValidation(
        val ready: Boolean,
        val dirPath: String,
        val fileCount: Int,
        val totalBytes: Long,
        val hasAm: Boolean,
        val hasConf: Boolean,
        val hasGraph: Boolean,
        val hasModelConf: Boolean,
        val errorReason: String = ""
    )

    /**
     * 确保模型已复制到内部存储并验证通过
     *
     * @return 验证通过的模型目录，失败时抛出 IllegalStateException
     */
    fun ensureModelReady(context: Context): File {
        val modelDir = File(context.filesDir, MODEL_ASSET_PATH)
        val modelPath = modelDir.absolutePath

        android.util.Log.d(TAG, "VOSK_MODEL_SOURCE assets/$MODEL_ASSET_PATH")
        android.util.Log.d(TAG, "VOSK_MODEL_TARGET $modelPath")

        // 检查现有目录
        val existingValidation = validateModelDir(modelDir)
        if (existingValidation.ready) {
            android.util.Log.d(TAG, "VOSK_MODEL_READY true (cached)")
            return modelDir
        }

        // 自愈：如果目录存在但损坏（fileCount==0 或 totalBytes==0），删除后重新复制
        if (modelDir.exists()) {
            val fileCount = countFilesRecursive(modelDir)
            val totalBytes = calculateTotalBytes(modelDir)
            if (fileCount == 0 || totalBytes == 0L) {
                android.util.Log.w(TAG, "VOSK_MODEL_CORRUPTED fileCount=$fileCount totalBytes=$totalBytes — deleting and re-copying")
                modelDir.deleteRecursively()
            }
        }

        // 先检查 assets 中是否存在模型
        val assetsExist = checkAssetsExist(context)
        if (!assetsExist) {
            android.util.Log.e(TAG, "VOSK_MODEL_INVALID reason=assets_model_not_found — run scripts/download_vosk_model.bat")
            throw IllegalStateException(
                "VOSK_MODEL_NOT_IN_ASSETS: $MODEL_ASSET_PATH not found in APK assets. " +
                "Run scripts/download_vosk_model.bat to download the model."
            )
        }

        // 完整复制
        android.util.Log.d(TAG, "VOSK_COPY_START source=assets/$MODEL_ASSET_PATH target=$modelPath")
        modelDir.mkdirs()

        val copyResult = copyAssetTree(context, MODEL_ASSET_PATH, modelDir)
        if (!copyResult.success) {
            // 清理残留半成品目录
            modelDir.deleteRecursively()
            throw IllegalStateException("VOSK_MODEL_COPY_FAILED: ${copyResult.error}")
        }
        android.util.Log.d(TAG, "VOSK_COPY_COMPLETE filesCopied=${copyResult.filesCopied} totalBytes=${copyResult.totalBytes}")

        // 复制后验证
        android.util.Log.d(TAG, "VOSK_VERIFY_START path=$modelPath")
        val validation = validateModelDir(modelDir)
        android.util.Log.d(TAG, "VOSK_MODEL_FILE_COUNT count=${validation.fileCount}")
        android.util.Log.d(TAG, "VOSK_MODEL_TOTAL_BYTES bytes=${validation.totalBytes}")
        android.util.Log.d(TAG, "VOSK_VERIFY_COMPLETE ready=${validation.ready}")

        if (!validation.ready) {
            android.util.Log.e(TAG, "VOSK_MODEL_INVALID reason=${validation.errorReason}")
            // 清理残留
            modelDir.deleteRecursively()
            throw IllegalStateException("VOSK_MODEL_INVALID: ${validation.errorReason}")
        }

        android.util.Log.d(TAG, "VOSK_MODEL_READY true fileCount=${validation.fileCount} totalBytes=${validation.totalBytes}")
        listModelContents(modelDir)
        return modelDir
    }

    /**
     * 验证模型目录是否完整有效
     */
    fun validateModelDir(dir: File): ModelValidation {
        if (!dir.exists()) {
            return ModelValidation(false, dir.absolutePath, 0, 0, false, false, false, false, "directory not found")
        }
        if (!dir.isDirectory) {
            return ModelValidation(false, dir.absolutePath, 0, 0, false, false, false, false, "not a directory")
        }

        val fileCount = countFilesRecursive(dir)
        val totalBytes = calculateTotalBytes(dir)
        val hasAm = File(dir, "am").let { it.exists() && it.isDirectory }
        val hasConf = File(dir, "conf").let { it.exists() && it.isDirectory }
        val hasGraph = File(dir, "graph").let { it.exists() && it.isDirectory }
        val hasModelConf = File(dir, "conf/model.conf").let { it.exists() && it.isFile }

        if (fileCount == 0) {
            return ModelValidation(false, dir.absolutePath, 0, 0, hasAm, hasConf, hasGraph, hasModelConf, "fileCount=0")
        }
        if (totalBytes == 0L) {
            return ModelValidation(false, dir.absolutePath, fileCount, 0, hasAm, hasConf, hasGraph, hasModelConf, "totalBytes=0")
        }
        if (!hasAm && !hasConf && !hasGraph) {
            return ModelValidation(false, dir.absolutePath, fileCount, totalBytes, false, false, false, hasModelConf, "no required subdirectories (am/conf/graph)")
        }

        return ModelValidation(true, dir.absolutePath, fileCount, totalBytes, hasAm, hasConf, hasGraph, hasModelConf)
    }

    /**
     * 递归计算目录中所有文件的总字节数
     */
    private fun calculateTotalBytes(dir: File): Long {
        var total = 0L
        dir.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                total += calculateTotalBytes(file)
            } else {
                total += file.length()
            }
        }
        return total
    }

    /**
     * 递归计算目录中的文件数量
     */
    private fun countFilesRecursive(dir: File): Int {
        var count = 0
        dir.listFiles()?.forEach { file ->
            if (file.isDirectory) {
                count += countFilesRecursive(file)
            } else {
                count++
            }
        }
        return count
    }

    /**
     * 列出模型目录内容（调试日志）
     */
    private fun listModelContents(dir: File) {
        try {
            dir.listFiles()?.forEach { file ->
                if (file.isDirectory) {
                    android.util.Log.d(TAG, "VOSK_MODEL_CONTENT dir=${file.name} subCount=${file.listFiles()?.size ?: 0}")
                } else {
                    android.util.Log.d(TAG, "VOSK_MODEL_CONTENT file=${file.name} size=${file.length()}")
                }
            }
        } catch (_: Exception) {}
    }

    // ---- 可靠递归复制 ----

    data class CopyResult(
        val success: Boolean,
        val filesCopied: Int,
        val totalBytes: Long,
        val error: String = ""
    )

    /**
     * 可靠递归复制 assets 目录树到目标路径
     *
     * 规则：
     *   - AssetManager.open(assetPath) 能打开时，按文件复制
     *   - AssetManager.list(assetPath) 非空时，按目录递归
     *   - 对每个子目录继续递归
     *   - 目标目录必须提前 mkdirs
     *   - 每个文件必须真正写入
     *   - 使用 use {} 自动关闭 InputStream/OutputStream
     *   - 不允许静默吞掉 IOException
     */
    private fun copyAssetTree(context: Context, assetPath: String, destDir: File): CopyResult {
        val assetManager = context.assets

        // 先尝试作为文件复制
        if (tryCopyAsFile(assetManager, assetPath, destDir)) {
            val size = destDir.length()
            android.util.Log.d(TAG, "VOSK_COPY_FILE path=$assetPath size=$size")
            return CopyResult(true, 1, size)
        }

        // 作为目录处理：列出子条目
        val entries = assetManager.list(assetPath)
        android.util.Log.d(TAG, "VOSK_COPY_LIST path=$assetPath entries=${entries?.joinToString() ?: "null"}")

        if (entries == null || entries.isEmpty()) {
            // 既不是文件也不是有内容的目录 → 失败
            return CopyResult(false, 0, 0, "empty or inaccessible: $assetPath")
        }

        // 确保目标目录存在
        destDir.mkdirs()
        var totalFiles = 0
        var totalBytes = 0L

        for (entry in entries) {
            val subAssetPath = "$assetPath/$entry"
            val subDest = File(destDir, entry)

            val subResult = copyAssetTree(context, subAssetPath, subDest)
            if (!subResult.success) {
                return CopyResult(false, totalFiles, totalBytes, "failed at $subAssetPath: ${subResult.error}")
            }
            totalFiles += subResult.filesCopied
            totalBytes += subResult.totalBytes
        }

        return if (totalFiles > 0) {
            CopyResult(true, totalFiles, totalBytes)
        } else {
            CopyResult(false, 0, 0, "no files copied from $assetPath")
        }
    }

    /**
     * 尝试将 asset 路径作为文件复制到目标
     * @return true 如果成功复制
     */
    private fun tryCopyAsFile(
        assetManager: android.content.res.AssetManager,
        assetPath: String,
        destFile: File
    ): Boolean {
        return try {
            destFile.parentFile?.mkdirs()
            assetManager.open(assetPath).use { input: InputStream ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                    output.flush()
                }
            }
            android.util.Log.d(TAG, "VOSK_COPY_FILE_OK path=$assetPath size=${destFile.length()}")
            true
        } catch (e: java.io.FileNotFoundException) {
            false
        } catch (e: Exception) {
            android.util.Log.e(TAG, "VOSK_COPY_FILE_FAILED path=$assetPath: ${e.message}")
            false
        }
    }

    /**
     * 检查 assets 中是否存在模型（用于诊断）
     */
    fun checkAssetsExist(context: Context): Boolean {
        return try {
            val files = context.assets.list(MODEL_ASSET_PATH)
            val exists = files != null && files.isNotEmpty()
            android.util.Log.d(TAG, "VOSK_ASSETS_CHECK path=$MODEL_ASSET_PATH exists=$exists files=${files?.joinToString() ?: "null"}")
            exists
        } catch (e: Exception) {
            android.util.Log.e(TAG, "VOSK_ASSETS_CHECK_FAILED: ${e.message}")
            false
        }
    }
}