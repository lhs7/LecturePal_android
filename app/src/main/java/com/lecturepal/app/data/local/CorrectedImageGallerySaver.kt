package com.lecturepal.app.data.local

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.lecturepal.app.core.LogTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 矫正图片相册保存器
 *
 * 职责单一：将已完成的 corrected.jpg 保存到系统相册 Pictures/LecturePal/
 *
 * 流程：
 *   1. 验证输入文件存在且大小 > 0
 *   2. MediaStore insert → IS_PENDING = 1
 *   3. openOutputStream → copyTo → flush → close
 *   4. 验证写入成功
 *   5. IS_PENDING 更新为 0
 *   6. 失败时清理 IS_PENDING 残留记录
 */
@Singleton
class CorrectedImageGallerySaver @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "LecturePal_GallerySaver"
        private const val RELATIVE_PATH = "Pictures/LecturePal"
    }

    enum class GallerySaveStatus {
        SUCCESS,
        FAILED_FILE_NOT_FOUND,
        FAILED_FILE_EMPTY,
        FAILED_INSERT_NULL,
        FAILED_OUTPUT_STREAM_NULL,
        FAILED_COPY_ERROR,
        FAILED_FILE_SIZE_MISMATCH,
        FAILED_IS_PENDING_UPDATE_FAILED
    }

    data class GallerySaveResult(
        val status: GallerySaveStatus,
        val galleryUri: Uri? = null,
        val errorReason: String = ""
    ) {
        val isSuccess: Boolean get() = status == GallerySaveStatus.SUCCESS
    }

    /**
     * 将 corrected.jpg 保存到系统相册
     *
     * @param correctedFile 已完成的矫正图片文件
     * @param displayName 显示名称（不含扩展名）
     * @param captureId 关联的 captureId（用于日志）
     * @return GallerySaveResult
     */
    fun saveToGallery(
        correctedFile: File,
        displayName: String,
        captureId: String
    ): GallerySaveResult {
        // GALLERY_SAVE_START 日志
        val fileSize = correctedFile.length()
        LogTrack.lectureCapture("", "GALLERY_SAVE_START", captureId,
            "file=${correctedFile.absolutePath} size=$fileSize displayName=$displayName")

        // 1. 输入验证
        if (!correctedFile.exists()) {
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=FILE_NOT_FOUND path=${correctedFile.absolutePath}")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_FILE_NOT_FOUND,
                errorReason = "文件不存在: ${correctedFile.absolutePath}"
            )
        }

        if (fileSize <= 0) {
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=FILE_EMPTY path=${correctedFile.absolutePath}")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_FILE_EMPTY,
                errorReason = "文件为空: ${correctedFile.absolutePath}"
            )
        }

        val fileName = "${displayName}.jpg"
        val contentResolver = context.contentResolver

        // 2. 创建 ContentValues
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Images.Media.IS_PENDING, 1)
            put(MediaStore.Images.Media.SIZE, fileSize)
        }

        // 3. insert MediaStore
        val uri = contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        )

        if (uri == null) {
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=INSERT_NULL fileName=$fileName")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_INSERT_NULL,
                errorReason = "MediaStore insert 返回 null"
            )
        }

        // 4. 写入文件
        var outputStream: java.io.OutputStream? = null
        var inputStream: FileInputStream? = null
        var writeSuccess = false
        var bytesWritten: Long = 0

        try {
            outputStream = contentResolver.openOutputStream(uri)
            if (outputStream == null) {
                val cleaned = cleanupFailedInsert(uri, captureId)
                LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                    "reason=OUTPUT_STREAM_NULL uri=$uri cleanup=${if (cleaned) "SUCCESS" else "FAILED"}")
                return GallerySaveResult(
                    GallerySaveStatus.FAILED_OUTPUT_STREAM_NULL,
                    galleryUri = uri,
                    errorReason = "openOutputStream 返回 null"
                )
            }

            inputStream = FileInputStream(correctedFile)
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                outputStream.write(buffer, 0, bytesRead)
                bytesWritten += bytesRead
            }

            outputStream.flush()
            writeSuccess = true

        } catch (e: Exception) {
            val cleaned = cleanupFailedInsert(uri, captureId)
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=COPY_ERROR uri=$uri error=${e.message} cleanup=${if (cleaned) "SUCCESS" else "FAILED"}")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_COPY_ERROR,
                galleryUri = uri,
                errorReason = "写入失败: ${e.message}"
            )
        } finally {
            try { inputStream?.close() } catch (_: Exception) {}
            try { outputStream?.close() } catch (_: Exception) {}
        }

        // 5. 验证写入大小
        if (bytesWritten != fileSize) {
            val cleaned = cleanupFailedInsert(uri, captureId)
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=SIZE_MISMATCH expected=$fileSize actual=$bytesWritten uri=$uri cleanup=${if (cleaned) "SUCCESS" else "FAILED"}")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_FILE_SIZE_MISMATCH,
                galleryUri = uri,
                errorReason = "文件大小不匹配: expected=$fileSize actual=$bytesWritten"
            )
        }

        // 6. 更新 IS_PENDING = 0
        try {
            val updateValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            val updated = contentResolver.update(uri, updateValues, null, null)
            if (updated <= 0) {
                val cleaned = cleanupFailedInsert(uri, captureId)
                LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                    "reason=IS_PENDING_UPDATE_FAILED uri=$uri cleanup=${if (cleaned) "SUCCESS" else "FAILED"}")
                return GallerySaveResult(
                    GallerySaveStatus.FAILED_IS_PENDING_UPDATE_FAILED,
                    galleryUri = uri,
                    errorReason = "IS_PENDING 更新失败"
                )
            }
        } catch (e: Exception) {
            val cleaned = cleanupFailedInsert(uri, captureId)
            LogTrack.lectureCapture("", "GALLERY_SAVE_FAILED", captureId,
                "reason=IS_PENDING_UPDATE_EXCEPTION uri=$uri error=${e.message} cleanup=${if (cleaned) "SUCCESS" else "FAILED"}")
            return GallerySaveResult(
                GallerySaveStatus.FAILED_IS_PENDING_UPDATE_FAILED,
                galleryUri = uri,
                errorReason = "IS_PENDING 更新异常: ${e.message}"
            )
        }

        LogTrack.lectureCapture("", "GALLERY_SAVE_SUCCESS", captureId,
            "uri=$uri displayName=$fileName size=$fileSize")
        return GallerySaveResult(
            GallerySaveStatus.SUCCESS,
            galleryUri = uri
        )
    }

    /**
     * 清理失败的 MediaStore 插入记录
     * @return true 表示清理成功
     */
    private fun cleanupFailedInsert(uri: Uri, captureId: String): Boolean {
        return try {
            val deleted = context.contentResolver.delete(uri, null, null)
            LogTrack.lectureCapture("", "GALLERY_SAVE_CLEANUP", captureId,
                "uri=$uri deleted=$deleted")
            deleted > 0
        } catch (e: Exception) {
            LogTrack.lectureCapture("", "GALLERY_SAVE_CLEANUP_FAILED", captureId,
                "uri=$uri error=${e.message}")
            false
        }
    }
}