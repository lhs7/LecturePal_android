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
 * 清掉「没有主人的会话目录」：`files/lecture/{id}/` 存在，但 `lecture_sessions`
 * 里已经没有这一行。
 *
 * 为什么会有这种目录：
 *  - #28 之前 `deleteSession()` 只删 DB 行、不删目录，用户每删一场课就在磁盘上
 *    留下几百 MB（原片 + 成片 + 矫正图）。修复只保证**今后**删除会连文件一起删，
 *    历史遗留的孤儿目录没人回收，而用户唯一的手段还是「清除 App 数据」。
 *  - 录制开始即建目录（`createAudioFile`），若进程在建行之前被杀，也会留下空壳。
 *
 * 安全约束：
 *  1. **先查 DB 再动手**。DB 查询失败直接放弃，宁可留垃圾也不误删活会话。
 *  2. 跳过 `corrected/`（旧共享矫正图目录，属于 [LegacyCorrectedDirMigration]
 *     的地盘，它搬完会自己删）。
 *  3. 只删「最近 1 小时内没有改动」的目录。录制中目录会持续写文件，
 *     `lastModified` 一直在变；1 小时的静默期足够覆盖正常录制节奏。
 *  4. 每次冷启动都跑，天然幂等（删过就不再出现）。
 */
@Singleton
class OrphanSessionDirCleanup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: LectureDatabase
) {

    suspend fun cleanUpIfNeeded() = withContext(Dispatchers.IO) {
        val baseDir = File(context.filesDir, BASE_DIR_NAME)
        if (!baseDir.isDirectory) return@withContext

        val knownIds = try {
            database.lectureSessionDao().getAllSessionIds().toSet()
        } catch (e: Exception) {
            // 查不到 DB 就不敢删任何东西
            Log.w(TAG, "skip: query session ids failed: ${e.message}")
            return@withContext
        }

        try {
            val cutoff = System.currentTimeMillis() - MIN_IDLE_MS
            var deletedDirs = 0
            var freedBytes = 0L

            baseDir.listFiles()?.forEach { dir ->
                if (!dir.isDirectory) return@forEach
                if (!isOrphanCandidate(dir.name, dir.lastModified(), knownIds, cutoff)) return@forEach

                val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                if (dir.deleteRecursively()) {
                    deletedDirs++
                    freedBytes += size
                } else {
                    Log.w(TAG, "delete orphan dir failed: ${dir.absolutePath}")
                }
            }

            if (deletedDirs > 0) {
                Log.d(TAG, "CLEANUP orphanDirs=$deletedDirs freed=${freedBytes / 1024 / 1024}MB")
            }
        } catch (e: Exception) {
            Log.w(TAG, "cleanUpIfNeeded failed: ${e.message}", e)
        }
    }

    companion object {
        private const val BASE_DIR_NAME = "lecture"
        private const val MIN_IDLE_MS = 60 * 60 * 1000L
        private const val TAG = "LecturePal_OrphanCleanup"

        /**
         * 一条目录该不该当孤儿删掉。抽成纯函数是为了能单测这几条安全约束
         * （误删活会话的代价远高于少回收几 MB 垃圾）。
         */
        internal fun isOrphanCandidate(
            dirName: String,
            lastModified: Long,
            knownIds: Set<String>,
            cutoff: Long
        ): Boolean {
            // 旧共享矫正图目录归 LegacyCorrectedDirMigration 管，别抢
            if (dirName == ScopedStorageDataSource.CORRECTED_DIR_NAME) return false
            if (dirName in knownIds) return false
            return lastModified <= cutoff
        }
    }
}
