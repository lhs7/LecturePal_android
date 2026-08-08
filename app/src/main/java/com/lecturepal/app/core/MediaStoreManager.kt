package com.lecturepal.app.core

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream

@RequiresApi(Build.VERSION_CODES.Q)
@Singleton
class MediaStoreManager @Inject constructor(
    private val context: Context
) {

    private val TAG = "MediaStoreManager"

    private val APP_SUB_DIR = ""

    private val MIME_TYPE_AUDIO = "audio/aac"
    private val MIME_TYPE_IMAGE = "image/jpeg"
    private val MIME_TYPE_VIDEO = "video/mp4"

    enum class MediaType {
        AUDIO,
        IMAGE,
        VIDEO
    }

    data class SaveResult(
        val success: Boolean,
        val publicUri: Uri?,
        val message: String,
        val fileName: String,
        val savedToPrivate: Boolean = false
    )

    data class ValidationResult(
        val success: Boolean,
        val message: String,
        val fileExists: Boolean = true,
        val fileIsReadable: Boolean = true,
        val fileSizeValid: Boolean = true,
        val hasEnoughSpace: Boolean = true
    )

    fun getPrivateFilesDir(): File {
        return context.filesDir
    }

    fun getPrivateAudioDir(): File {
        return File(context.filesDir, "audio").apply { mkdirs() }
    }

    fun getPrivateImagesDir(): File {
        return File(context.filesDir, "images").apply { mkdirs() }
    }

    fun getPrivateVideosDir(): File {
        return File(context.filesDir, "videos").apply { mkdirs() }
    }

    fun getPrivateAnchorsDir(lectureId: String): File {
        return File(File(context.filesDir, "anchors"), lectureId).apply { mkdirs() }
    }

    fun validateFile(file: File, requiredMinBytes: Long = 0): ValidationResult {
        if (!file.exists()) {
            return ValidationResult(false, "文件不存在", fileExists = false)
        }

        if (!file.canRead()) {
            return ValidationResult(false, "文件不可读取", fileIsReadable = false)
        }

        val fileSize = file.length()
        if (fileSize == 0L) {
            return ValidationResult(false, "文件为空", fileSizeValid = false)
        }

        if (requiredMinBytes > 0 && fileSize < requiredMinBytes) {
            return ValidationResult(false, "文件大小不足", fileSizeValid = false)
        }

        return ValidationResult(true, "验证通过")
    }

    fun validateDiskSpace(requiredBytes: Long): ValidationResult {
        val availableSpace = getAvailableSpace()
        val requiredWithMargin = (requiredBytes * 1.5).toLong()

        if (availableSpace < requiredWithMargin) {
            return ValidationResult(
                false,
                "存储空间不足，需要 ${formatSize(requiredWithMargin)}，可用 ${formatSize(availableSpace)}",
                hasEnoughSpace = false
            )
        }

        return ValidationResult(true, "磁盘空间充足")
    }

    private fun getAvailableSpace(): Long {
        return try {
            context.filesDir.freeSpace
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to get available space: ${e.message}")
            Long.MAX_VALUE
        }
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes >= 1024 * 1024 * 1024 -> "${String.format("%.1f", bytes / (1024.0 * 1024.0 * 1024.0))} GB"
            bytes >= 1024 * 1024 -> "${String.format("%.1f", bytes / (1024.0 * 1024.0))} MB"
            bytes >= 1024 -> "${String.format("%.1f", bytes / 1024.0)} KB"
            else -> "$bytes B"
        }
    }

    fun saveToPublicAlbum(
        sourceFile: File,
        title: String,
        mediaType: MediaType
    ): SaveResult {
        val validation = validateFile(sourceFile)
        if (!validation.success) {
            android.util.Log.e(TAG, "saveToPublicAlbum: file validation failed - ${validation.message}")
            return SaveResult(false, null, validation.message, "")
        }

        val availableSpace = getAvailableSpace()
        if (availableSpace < sourceFile.length() * 2) {
            android.util.Log.w(TAG, "Insufficient storage space: available=$availableSpace, required=${sourceFile.length() * 2}")
            return SaveResult(false, null, "存储空间不足", "")
        }

        val timestamp = System.currentTimeMillis()
        val randomSuffix = java.util.Random().nextInt(10000)
        val fileName = when (mediaType) {
            MediaType.AUDIO -> "${title}_${timestamp}_${randomSuffix}.m4a"
            MediaType.IMAGE -> "${title}_${timestamp}_${randomSuffix}.jpg"
            MediaType.VIDEO -> "${title}_${timestamp}_${randomSuffix}.mp4"
        }

        val mimeType = when (mediaType) {
            MediaType.AUDIO -> MIME_TYPE_AUDIO
            MediaType.IMAGE -> MIME_TYPE_IMAGE
            MediaType.VIDEO -> MIME_TYPE_VIDEO
        }

        return try {
            saveToPublicAlbumApi29(sourceFile, fileName, mimeType, mediaType)
        } catch (e: IOException) {
            android.util.Log.e(TAG, "saveToPublicAlbum IO error: ${e.message}", e)
            SaveResult(
                success = false,
                publicUri = null,
                message = "文件写入失败: ${e.message}",
                fileName = fileName,
                savedToPrivate = true
            )
        } catch (e: SecurityException) {
            android.util.Log.e(TAG, "saveToPublicAlbum security error: ${e.message}", e)
            SaveResult(
                success = false,
                publicUri = null,
                message = "无写入权限",
                fileName = fileName,
                savedToPrivate = true
            )
        } catch (e: Exception) {
            android.util.Log.e(TAG, "saveToPublicAlbum failed: ${e.message}", e)
            SaveResult(
                success = false,
                publicUri = null,
                message = "保存到系统相册失败: ${e.message}",
                fileName = fileName,
                savedToPrivate = true
            )
        }
    }

    @Throws(IOException::class)
    private fun saveToPublicAlbumApi29(
        sourceFile: File,
        fileName: String,
        mimeType: String,
        mediaType: MediaType
    ): SaveResult {
        val contentResolver: ContentResolver = context.contentResolver

        val relativePath = when (mediaType) {
            MediaType.AUDIO -> Environment.DIRECTORY_MUSIC
            MediaType.IMAGE -> Environment.DIRECTORY_PICTURES
            MediaType.VIDEO -> Environment.DIRECTORY_MOVIES
        }

        val contentValues = ContentValues().apply {
            when (mediaType) {
                MediaType.AUDIO -> {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                    put(MediaStore.Audio.Media.SIZE, sourceFile.length())
                }
                MediaType.IMAGE -> {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                    put(MediaStore.Images.Media.SIZE, sourceFile.length())
                }
                MediaType.VIDEO -> {
                    put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Video.Media.MIME_TYPE, mimeType)
                    put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                    put(MediaStore.Video.Media.SIZE, sourceFile.length())
                }
            }
        }

        val collection = when (mediaType) {
            MediaType.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            MediaType.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            MediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val uri = contentResolver.insert(collection, contentValues)
            ?: throw IOException("无法创建媒体记录")

        var outputStream: OutputStream? = null
        var inputStream: FileInputStream? = null

        try {
            outputStream = contentResolver.openOutputStream(uri)
                ?: throw IOException("无法打开输出流")

            inputStream = FileInputStream(sourceFile)
            val bytesCopied = inputStream.copyTo(outputStream, 8192)

            if (bytesCopied != sourceFile.length()) {
                android.util.Log.e(TAG, "File write incomplete: $bytesCopied/${sourceFile.length()}")
                throw IOException("文件写入不完整: $bytesCopied/${sourceFile.length()}")
            }

            outputStream.flush()

            contentValues.clear()
            when (mediaType) {
                MediaType.AUDIO -> contentValues.put(MediaStore.Audio.Media.IS_PENDING, 0)
                MediaType.IMAGE -> contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
                MediaType.VIDEO -> contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            contentResolver.update(uri, contentValues, null, null)

            android.util.Log.d(TAG, "Successfully saved to public album: $uri")
            return SaveResult(true, uri, "已保存到系统相册", fileName)

        } catch (e: IOException) {
            android.util.Log.e(TAG, "saveToPublicAlbumApi29 failed: ${e.message}")
            try {
                contentResolver.delete(uri, null, null)
                android.util.Log.d(TAG, "Cleaned up failed media record: $uri")
            } catch (delEx: Exception) {
                android.util.Log.w(TAG, "Failed to cleanup failed media record: ${delEx.message}")
            }
            throw e
        } finally {
            try { inputStream?.close() } catch (_: Exception) {}
            try { outputStream?.close() } catch (_: Exception) {}
        }
    }

    fun deleteFromPublicAlbum(fileName: String, mediaType: MediaType): Boolean {
        return try {
            val contentResolver = context.contentResolver
            val collection = when (mediaType) {
                MediaType.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                MediaType.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                MediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
            val selectionArgs = arrayOf(fileName)

            val deleted = contentResolver.delete(collection, selection, selectionArgs)
            android.util.Log.d(TAG, "Deleted $deleted records for file: $fileName")
            deleted > 0
        } catch (e: Exception) {
            android.util.Log.e(TAG, "deleteFromPublicAlbum failed: ${e.message}", e)
            false
        }
    }

    fun existsInPublicAlbum(fileName: String, mediaType: MediaType): Boolean {
        return try {
            val contentResolver = context.contentResolver
            val collection = when (mediaType) {
                MediaType.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                MediaType.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                MediaType.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ?"
            val selectionArgs = arrayOf(fileName)

            contentResolver.query(collection, null, selection, selectionArgs, null)?.use { cursor ->
                return cursor.moveToFirst()
            }
            false
        } catch (e: Exception) {
            android.util.Log.e(TAG, "existsInPublicAlbum failed: ${e.message}", e)
            false
        }
    }

    fun deletePrivateFile(file: File): Boolean {
        return try {
            if (file.exists()) {
                val deleted = file.delete()
                android.util.Log.d(TAG, "Deleted private file: ${file.path}, result: $deleted")
                deleted
            } else {
                true
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "deletePrivateFile failed: ${e.message}", e)
            false
        }
    }

    fun deletePrivateDir(dir: File): Boolean {
        return try {
            if (dir.exists()) {
                dir.listFiles()?.forEach { deletePrivateFile(it) }
                val deleted = dir.delete()
                android.util.Log.d(TAG, "Deleted private dir: ${dir.path}, result: $deleted")
                deleted
            } else {
                true
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "deletePrivateDir failed: ${e.message}", e)
            false
        }
    }
}
