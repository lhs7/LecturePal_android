package com.lecturepal.app.core

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

object FileUtils {

    fun uriToFile(context: Context, uri: Uri): File? {
        return when (uri.scheme) {
            ContentResolver.SCHEME_FILE -> {
                File(uri.path ?: return null)
            }
            ContentResolver.SCHEME_CONTENT -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    getFileFromContentUriQ(context, uri)
                } else {
                    getFileFromContentUriLegacy(context, uri)
                }
            }
            else -> null
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun getFileFromContentUriQ(context: Context, uri: Uri): File? {
        return try {
            val fileName = getFileName(context, uri) ?: "temp_file"
            val tempDir = File(context.filesDir, "temp")
            tempDir.mkdirs()
            val tempFile = File(tempDir, fileName)

            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                FileOutputStream(tempFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            tempFile
        } catch (e: Exception) {
            android.util.Log.e("FileUtils", "Failed to convert content uri to file: ${e.message}", e)
            null
        }
    }

    private fun getFileFromContentUriLegacy(context: Context, uri: Uri): File? {
        return try {
            val projection = arrayOf(MediaStore.MediaColumns.DATA)
            val cursor: Cursor? = context.contentResolver.query(uri, projection, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val dataIndex = it.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (dataIndex != -1) {
                        val path = it.getString(dataIndex)
                        return File(path)
                    }
                }
            }
            null
        } catch (e: Exception) {
            android.util.Log.e("FileUtils", "Failed to convert content uri to file (legacy): ${e.message}", e)
            null
        }
    }

    fun getFileName(context: Context, uri: Uri): String? {
        return when (uri.scheme) {
            ContentResolver.SCHEME_FILE -> {
                File(uri.path ?: return null).name
            }
            ContentResolver.SCHEME_CONTENT -> {
                val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME)
                val cursor: Cursor? = context.contentResolver.query(uri, projection, null, null, null)
                cursor?.use {
                    if (it.moveToFirst()) {
                        val nameIndex = it.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            return it.getString(nameIndex)
                        }
                    }
                }
                null
            }
            else -> null
        }
    }
}