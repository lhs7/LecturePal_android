package com.lecturepal.app.data.local

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class ScopedStorageDataSource @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "LecturePal_DEBUG"
        private const val APP_DIR = "lecture"
    }

    private fun getLectureDir(lectureId: String): File {
        val dir = File(context.filesDir, "$APP_DIR/$lectureId")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun createAudioFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "audio_${timestamp}.aac")
        return file.absolutePath
    }

    fun createImageFile(lectureId: String): File {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        return File(dir, "image_${timestamp}.jpg")
    }

    fun createCorrectedImageFile(originalPath: String): String {
        val file = File(originalPath)
        val parentDir = file.parentFile ?: return originalPath
        val capturesDir = parentDir
        // 使用独立的 corrected/ 子目录，避免与原始图片混淆
        val correctedDir = File(capturesDir.parentFile, "corrected")
        if (!correctedDir.exists()) {
            correctedDir.mkdirs()
        }
        val name = file.nameWithoutExtension
        val correctedFile = File(correctedDir, "${name}_corrected.jpg")
        return correctedFile.absolutePath
    }

    /**
     * 获取 corrected 目录路径
     * 结构：files/lecture/{lectureId}/corrected/
     */
    fun getCorrectedDir(lectureId: String): File {
        val dir = File(getLectureDir(lectureId), "corrected")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun createVideoFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "video_${timestamp}.mp4")
        return file.absolutePath
    }

    /**
     * 找这次讲座的**原始摄像头录像**（`video_<ts>.mp4`）。
     *
     * 🔴 合成成功后 `lecture_sessions.videoPath` 会被改写成 `final_*.mp4`，
     * 原始录像的路径就不在库里了。用户明确要求「原视频也保留」，所以这里
     * 按文件名前缀从会话目录反查——比再加一个 DB 列（要配一次 Room 迁移
     * + schema JSON + 迁移测试）成本低得多。
     */
    fun findRawVideoPath(lectureId: String): String? {
        val dir = File(context.filesDir, "$APP_DIR/$lectureId")
        if (!dir.isDirectory) return null
        return dir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("video_") && it.name.endsWith(".mp4") }
            ?.maxByOrNull { it.length() }
            ?.absolutePath
    }

    fun createAudioSliceFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "slice_${timestamp}.m4a")
        return file.absolutePath
    }

    suspend fun copyVideoToPublicAlbum(videoPath: String, title: String): Boolean {
        return withContext(Dispatchers.IO) {
            val sourceFile = File(videoPath)
            if (!sourceFile.exists()) {
                return@withContext false
            }

            val displayName = "${title}_${System.currentTimeMillis()}.mp4"

            try {

                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES)
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                    put(MediaStore.Video.Media.SIZE, sourceFile.length())
                }

                val uri = context.contentResolver.insert(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    values
                )

                uri?.let {
                    var outputStream: OutputStream? = null
                    var inputStream: InputStream? = null

                    try {
                        outputStream = context.contentResolver.openOutputStream(it)
                        inputStream = FileInputStream(sourceFile)

                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                            outputStream?.write(buffer, 0, bytesRead)
                        }

                        outputStream?.flush()

                        values.clear()
                        values.put(MediaStore.Video.Media.IS_PENDING, 0)
                        context.contentResolver.update(it, values, null, null)

                        Log.d(TAG, "Video saved to MediaStore: $it")
                        return@withContext true
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to write video to MediaStore: ${e.message}", e)
                        try {
                            context.contentResolver.delete(it, null, null)
                        } catch (delEx: Exception) {
                            Log.w(TAG, "Failed to cleanup failed media record: ${delEx.message}")
                        }
                        return@withContext false
                    } finally {
                        try { inputStream?.close() } catch (_: Exception) {}
                        try { outputStream?.close() } catch (_: Exception) {}
                    }
                }

                false
            } catch (e: IllegalArgumentException) {
                Log.e(TAG, "MediaStore path error (API29 compatibility): ${e.message}", e)
                saveToDownloadsFolder(sourceFile, displayName)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to copy video to public album: ${e.message}", e)
                false
            }
        }
    }

    private fun saveToDownloadsFolder(sourceFile: File, displayName: String): Boolean {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
                put(MediaStore.Downloads.SIZE, sourceFile.length())
            }

            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            )

            uri?.let {
                var outputStream: OutputStream? = null
                var inputStream: InputStream? = null

                try {
                    outputStream = context.contentResolver.openOutputStream(it)
                    inputStream = FileInputStream(sourceFile)

                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                        outputStream?.write(buffer, 0, bytesRead)
                    }

                    outputStream?.flush()

                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    context.contentResolver.update(it, values, null, null)

                    return true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to save to Downloads: ${e.message}", e)
                    try {
                        context.contentResolver.delete(it, null, null)
                    } catch (_: Exception) {}
                    return false
                } finally {
                    try { inputStream?.close() } catch (_: Exception) {}
                    try { outputStream?.close() } catch (_: Exception) {}
                }
            }

            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save video to downloads: ${e.message}", e)
            false
        }
    }

    fun getLectureDirPath(lectureId: String): String {
        return getLectureDir(lectureId).absolutePath
    }

    fun deleteLectureDir(lectureId: String) {
        val dir = getLectureDir(lectureId)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    suspend fun getAvailableSpace(): Long {
        return withContext(Dispatchers.IO) {
            val file = context.filesDir
            file.freeSpace
        }
    }

    suspend fun estimateVideoSize(durationMs: Long, bitRate: Int): Long {
        return withContext(Dispatchers.Default) {
            val durationSeconds = durationMs / 1000L
            (durationSeconds * bitRate / 8) + (durationSeconds * 128000 / 8)
        }
    }
}