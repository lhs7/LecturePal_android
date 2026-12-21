package com.lecturepal.app.data.local

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.RequiresApi
import com.lecturepal.app.domain.model.LectureSession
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

        /** 会话目录下存放矫正图的子目录名。 */
        const val CORRECTED_DIR_NAME = "corrected"

        /** 导出的成片统一进相册的「讲忆」子目录（与矫正图的 `Pictures/讲忆` 对齐）。 */
        const val VIDEO_ALBUM_RELATIVE_PATH = "Movies/讲忆"

        /** 兜底下载目录同样归到「讲忆」，别散落在 Downloads 根。 */
        const val DOWNLOADS_ALBUM_RELATIVE_PATH = "Download/讲忆"

        /** 文件名前缀用中文名（CLAUDE.md「命名」段的约定）。 */
        private const val ALBUM_FILE_PREFIX = "讲忆_"

        /**
         * 会话目录里「上一轮合成留下的产物」的判据。
         *
         * - `final_<ts>.mp4`：有字幕时 Pass 2 的成品
         * - `slideshow_<ts>.mp4`：Pass 1 中间产物；**没有字幕时它本身就是成品**
         *   （`finalPath = slideshowPath`），所以也必须参与清理
         *
         * 绝不匹配 `video_`（原始录像）与 `audio_` / `image_` 等原始素材。
         * 判据本身收在 [LectureSession.isCompositionOutputName] 一处 —— 详情页的
         * `isComposedVideo`（决定显示「已合成」还是「待合成」）用的是同一个函数，
         * 否则清理认得 `slideshow_`、状态卡却认不得，就成了「文件留着没人删、
         * 界面又说没合成」。
         */
        internal fun isStaleCompositionOutput(name: String): Boolean =
            LectureSession.isCompositionOutputName(name)
    }

    /**
     * 相册文件名：`讲忆_<标题>_<时间戳>.mp4`。
     *
     * 标题来自用户输入，可能含 `/ : * ? " < > |` 等文件名非法字符 —— 直接拼进去
     * 会让 MediaStore 插入失败或产生怪名，这里统一替换成下划线。
     */
    private fun buildVideoDisplayName(title: String): String {
        return "$ALBUM_FILE_PREFIX${sanitizeTitle(title)}_${System.currentTimeMillis()}.mp4"
    }

    /**
     * 导出笔记的文件名：`讲忆_<标题>_<时间戳>.md`。
     * 与视频一样走「讲忆」前缀，用户在下载目录里一眼能认出是哪门课。
     */
    fun buildNotesDisplayName(title: String): String {
        return "$ALBUM_FILE_PREFIX${sanitizeTitle(title)}_${System.currentTimeMillis()}.md"
    }

    private fun sanitizeTitle(title: String): String {
        return title.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .ifBlank { "讲座" }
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

    /**
     * 矫正图的落盘路径：`files/lecture/{lectureId}/corrected/{原名}_corrected.jpg`
     *
     * 🔴 原实现是 `File(capturesDir.parentFile, "corrected")`。抓拍图直接放在
     * `files/lecture/{lectureId}/` 下，所以 `parentFile` 是 **`files/lecture/`**，
     * 结果是所有会话的矫正图全挤进同一个共享目录 `files/lecture/corrected/`。
     * 后果：`deleteSessionWithFiles()` 只删 `files/lecture/{lectureId}/`，这些文件
     * 永远不会被清理（真机实测已堆 29 个 / 29MB 孤儿），而且和本类另一处注释
     * 「结构：files/lecture/{lectureId}/corrected/」自相矛盾。
     *
     * 旧数据由 [LegacyCorrectedDirMigration] 在启动时搬到新位置。
     */
    fun createCorrectedImageFile(originalPath: String): String {
        val file = File(originalPath)
        val parentDir = file.parentFile ?: return originalPath
        // 传入的若已经是 corrected/ 里的文件，再往上取一层，避免出现 corrected/corrected
        val sessionDir = if (parentDir.name == CORRECTED_DIR_NAME) {
            parentDir.parentFile ?: parentDir
        } else {
            parentDir
        }
        // 使用独立的 corrected/ 子目录，避免与原始图片混淆
        val correctedDir = File(sessionDir, CORRECTED_DIR_NAME)
        if (!correctedDir.exists()) {
            correctedDir.mkdirs()
        }
        val name = file.nameWithoutExtension
        val correctedFile = File(correctedDir, "${name}_corrected.jpg")
        return correctedFile.absolutePath
    }

    /** 原始摄像头录像：`video_<ts>.mp4`（[findRawVideoPath] 按此前缀反查）。 */
    fun createVideoFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "video_${timestamp}.mp4")
        return file.absolutePath
    }

    /**
     * 合成的幻灯片中间产物：`slideshow_<ts>.mp4`。
     *
     * 🔴 必须用独立前缀。此前 Pass 1 也调 [createVideoFile]，产物和原始录像同为
     * `video_*.mp4` 躺在同一目录：字幕为空（ASR 不可用等可预期降级）时 Pass 1
     * 产物不会被删，而 [findRawVideoPath] 取「最大的 video_*」→ 播放页的「原片」
     * 入口可能打开的是幻灯片，真正的摄像头录像在 UI 上不可达却占着空间。
     */
    fun createSlideshowFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "slideshow_${timestamp}.mp4")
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

    /**
     * 内部文件丢了以后，从公共相册反查这场讲座的成片（#52，2026-12-19）。
     *
     * 背景：`connectedAndroidTest` 收尾会卸载 app，`files/lecture/{id}/` 整个被清空，
     * 但相册里那份（`Movies/讲忆/讲忆_lecture_<id8>_<ts>.mp4`）还在。此时 DB 的
     * `videoPath` 指向一个不存在的文件，播放页只能报「视频文件无效 size=0」——
     * 用户明明在系统相册里能看到这条视频（2026-12-18 真机事故）。
     *
     * 为什么按 `lecture_<id8>` 匹配、不按标题：相册文件名里的标题部分来自
     * `ComposeForegroundService` 传的 `"lecture_${lectureId.take(8)}"`，与会话标题
     * 无关；前 8 位 id 是唯一能跨重装稳定对上的东西。
     *
     * 同一场讲座可能有多份（每次重合都往相册追加一份），按 `DATE_MODIFIED` 取最新：
     * 时间戳大的那份是最后一次合成的产物，比旧版更完整。
     */
    suspend fun findAlbumVideoUri(lectureId: String): Uri? = withContext(Dispatchers.IO) {
        if (lectureId.length < 8) return@withContext null
        val token = "lecture_${lectureId.take(8)}_"
        val projection = arrayOf(MediaStore.Video.Media._ID)
        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ? AND " +
                    "${MediaStore.Video.Media.DISPLAY_NAME} LIKE ?",
                arrayOf("${VIDEO_ALBUM_RELATIVE_PATH}%", "%$token%"),
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID))
                    return@withContext ContentUris.withAppendedId(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                }
            }
        } catch (e: Exception) {
            // 查询失败不能让整页加载失败：这只是兜底，主路径（会话目录）仍可用
            Log.e(TAG, "findAlbumVideoUri failed lectureId=$lectureId: ${e.message}", e)
        }
        null
    }

    fun createAudioSliceFile(lectureId: String): String {
        val dir = getLectureDir(lectureId)
        val timestamp = System.currentTimeMillis()
        val file = File(dir, "slice_${timestamp}.m4a")
        return file.absolutePath
    }

    /**
     * 字幕文件：`files/lecture/{lectureId}/subtitles.{srt,vtt}`。
     *
     * 🔴 此前 Worker 把 SRT/VTT 写进共享的 `files/subtitles/`（文件名只带 lectureId
     * 前 8 位），既不符合「所有媒体都归会话目录」的存储约定，`deleteSessionWithFiles()`
     * 也永远清不掉它们。现在固定落会话目录，删课即删字幕，编辑字幕时原地覆盖，
     * DB 里记录的绝对路径也就不需要搬家。
     */
    fun createSubtitleFile(lectureId: String, extension: String): File {
        val dir = getLectureDir(lectureId)
        return File(dir, "subtitles.$extension")
    }

    suspend fun copyVideoToPublicAlbum(videoPath: String, title: String): Boolean {
        return withContext(Dispatchers.IO) {
            val sourceFile = File(videoPath)
            if (!sourceFile.exists()) {
                return@withContext false
            }

            val displayName = buildVideoDisplayName(title)

            try {

                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    // 🔴 必须落到 Movies/讲忆。此前写的是 Environment.DIRECTORY_MOVIES
                    // （根目录），所有课程的视频全混在系统相册根下、没有按 App 归类，
                    // 而文档约定的是「讲忆」子目录（图片走 Pictures/讲忆）。
                    put(MediaStore.Video.Media.RELATIVE_PATH, VIDEO_ALBUM_RELATIVE_PATH)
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
                put(MediaStore.Downloads.RELATIVE_PATH, DOWNLOADS_ALBUM_RELATIVE_PATH)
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

    /**
     * @param createIfMissing 读取侧（例如问答历史）传 false：**读一个还不存在的会话目录
     *   不该在磁盘上留下一个空目录**——`OrphanSessionDirCleanup` 只回收「没有 DB 行」的目录，
     *   这种「有 DB 行但空目录」会一直留着。
     */
    fun getLectureDirPath(lectureId: String, createIfMissing: Boolean = true): String {
        val dir = File(context.filesDir, "$APP_DIR/$lectureId")
        if (createIfMissing && !dir.exists()) {
            dir.mkdirs()
        }
        return dir.absolutePath
    }

    /**
     * 把文本（Markdown 笔记等）写进 `Download/讲忆/`。
     *
     * 返回给用户看的相对路径（如 `Download/讲忆/讲忆_线性代数_173....md`），
     * 失败返回 null。API 29+ 向 MediaStore 插入自己 App 的文件无需存储权限；
     * 先写会话目录再复制是视频的老路，文本直接在内存里写 ContentResolver 即可，
     * 不必落临时文件。
     */
    suspend fun saveTextToDownloads(
        displayName: String,
        content: String,
        mimeType: String = "text/markdown"
    ): String? = withContext(Dispatchers.IO) {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, DOWNLOADS_ALBUM_RELATIVE_PATH)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                values
            ) ?: return@withContext null

            try {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
                "$DOWNLOADS_ALBUM_RELATIVE_PATH/$displayName"
            } catch (e: Exception) {
                Log.e(TAG, "Failed to write notes to Downloads: ${e.message}", e)
                try { context.contentResolver.delete(uri, null, null) } catch (_: Exception) {}
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to insert notes into Downloads: ${e.message}", e)
            null
        }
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