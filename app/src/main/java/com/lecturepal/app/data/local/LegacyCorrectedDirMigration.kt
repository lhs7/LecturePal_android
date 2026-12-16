package com.lecturepal.app.data.local

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把旧版本落在**共享目录**里的矫正图搬回各自会话的目录。
 *
 * 背景（bug 成因见 [ScopedStorageDataSource.createCorrectedImageFile] 的注释）：
 * 旧实现的落盘路径算错了一层，所有会话的 `*_corrected.jpg` 全挤在
 * `files/lecture/corrected/`。`deleteSessionWithFiles()` 只删
 * `files/lecture/{lectureId}/`，于是这些文件既不会被清理、也不会跟着会话一起删，
 * 只会越堆越多。
 *
 * 这个类只做一次性的数据搬迁：
 *  1. 逐行查 `correctedImagePath` 仍指向旧目录的 `capture_images`；
 *  2. 把文件移到 `files/lecture/{lectureId}/corrected/`，并更新 DB 里的绝对路径
 *     （`correctedImagePath` 存的是绝对路径，不更新 DB 就等于制造死链）；
 *  3. 清掉旧目录里没有任何 DB 行引用的残留文件（已被删除的会话留下的）；
 *  4. 旧目录空了就把它删掉 —— 之后再进来第一行就提前返回，等于天然幂等。
 *
 * ⚠️ 只搬「源文件确实存在」的行；源已丢失的行保持原样（本来就是死链，
 * 改成空串反而会让 `isNullOrEmpty()` 判断之外的地方更难看）。搬不动的文件
 * 也保留在旧目录里，宁可留垃圾也不制造死链。
 *
 * ⚠️ 调用方必须在读取 `correctedImagePath` 的流程（合成、播放页缩略图）**之前**
 * 跑完，否则可能出现「DB 已指向新路径、文件还没搬过去」的瞬间。目前只在
 * [com.lecturepal.LectureApplication.onCreate] 里、且早于 Worker 恢复调用。
 */
@Singleton
class LegacyCorrectedDirMigration @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: LectureDatabase
) {

    suspend fun migrateIfNeeded() = withContext(Dispatchers.IO) {
        // 旧目录是 files/lecture/corrected/（与任何会话 id 同级）
        val legacyDir = File(context.filesDir, "lecture/${ScopedStorageDataSource.CORRECTED_DIR_NAME}")
        if (!legacyDir.isDirectory) return@withContext

        try {
            val dao = database.captureImageDao()
            val rows = dao.getImagesInLegacyCorrectedDir()
            var moved = 0
            var failed = 0
            val failedNames = mutableSetOf<String>()

            rows.forEach { row ->
                val oldPath = row.correctedImagePath ?: return@forEach
                val src = File(oldPath)
                if (!src.exists()) return@forEach
                val dest = File(
                    context.filesDir,
                    "lecture/${row.lectureId}/${ScopedStorageDataSource.CORRECTED_DIR_NAME}/${src.name}"
                )
                try {
                    dest.parentFile?.mkdirs()
                    // 目标已存在说明这条记录之前已经搬过（或重矫正过），以新文件为准
                    if (dest.exists()) dest.delete()
                    val ok = src.renameTo(dest) || runCatching {
                        src.copyTo(dest, overwrite = true)
                        src.delete()
                    }.getOrDefault(false)
                    if (!ok) {
                        failed++
                        failedNames += src.name
                        return@forEach
                    }
                    dao.updateCorrectedPathWithMode(row.captureId, dest.absolutePath, row.correctionMode)
                    moved++
                } catch (e: Exception) {
                    failed++
                    failedNames += src.name
                    Log.w(TAG, "MOVE_FAILED captureId=${row.captureId}: ${e.message}")
                }
            }

            // 旧目录里剩下的：没有被任何行引用（会话已删）的残留 + 搬不动的文件。
            // 前者直接删，后者保留（failedNames 里）。
            var deleted = 0
            legacyDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name !in failedNames && f.delete()) deleted++
            }
            if ((legacyDir.listFiles()?.size ?: 0) == 0) legacyDir.delete()

            Log.d(TAG, "MIGRATE rows=${rows.size} moved=$moved failed=$failed deleted=$deleted")
        } catch (e: Exception) {
            // 迁移失败绝不能影响启动：留着旧目录，下次冷启动再试
            Log.w(TAG, "migrateIfNeeded failed: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "LecturePal_MigrateCorrected"
    }
}
