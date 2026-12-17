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
 * 把旧版本写在**共享目录** `files/subtitles/` 里的 SRT/VTT 搬回各自会话的目录。
 *
 * 背景（见 [ScopedStorageDataSource.createSubtitleFile] 的注释）：旧 Worker 把字幕
 * 写进共享的 `files/subtitles/lecture_<id 前 8 位>.{srt,vtt}`。新写入早已固定落
 * `files/lecture/{lectureId}/subtitles.{srt,vtt}`，但**历史文件没人搬**——
 * `deleteSessionWithFiles()` 只删会话目录，这些文件既清不掉也找不到主人，
 * 属于「删了课存储不降」的另一条尾巴。
 *
 * 搬迁规则与 [LegacyCorrectedDirMigration] 一致：
 *  1. 逐行查 `subtitleSrtPath` / `subtitleVttPath` 仍指向旧目录的 `lecture_sessions`；
 *  2. 文件搬到 `files/lecture/{lectureId}/subtitles.{srt,vtt}`（DB 存的是绝对路径，
 *     不更新 DB 就是死链），**只更新路径两列**，不动 subtitleCueCount；
 *  3. 旧目录里没被任何 DB 行引用的残留（会话已删）直接清掉；
 *  4. 旧目录空了就删，之后再进来第一行提前返回 —— 天然幂等。
 *
 * ⚠️ 顺序是「先复制 → 再写 DB → 最后删旧文件」，而不是直接 rename：
 * 万一 DB 写入失败，复制出来的新文件会被撤掉、旧文件原样留着，下次冷启动重试。
 * 反过来（先 rename 再写 DB）一旦写库失败就是永久死链，字幕再也播不出来。
 *
 * ⚠️ 必须在 Worker 恢复与播放之前跑完（当前在 [com.lecturepal.LectureApplication]
 * 里，与矫正图搬迁同批）。
 */
@Singleton
class LegacySubtitleDirMigration @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: LectureDatabase,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    suspend fun migrateIfNeeded() = withContext(Dispatchers.IO) {
        // 旧目录是 files/subtitles/（与会话 id 同级）
        val legacyDir = File(context.filesDir, LEGACY_DIR_NAME)
        if (!legacyDir.isDirectory) return@withContext

        try {
            val dao = database.lectureSessionDao()
            val rows = dao.getSessionsWithLegacySubtitlePaths()
            var moved = 0
            var failed = 0
            // 仍留在旧目录、且 DB 还引用着的文件名 —— 不能当残留删掉
            val stillReferenced = mutableSetOf<String>()

            rows.forEach { row ->
                val srtSrc = row.subtitleSrtPath.toLegacyFile()
                val vttSrc = row.subtitleVttPath.toLegacyFile()
                if (srtSrc == null && vttSrc == null) return@forEach

                // 已复制到会话目录的文件（旧文件 -> 新文件），失败时用来回滚
                val staged = mutableListOf<Pair<File, File>>()
                try {
                    val srtDest = srtSrc?.let { src -> stage(src, row.lectureId, "srt").also { staged += it } }
                    val vttDest = vttSrc?.let { src -> stage(src, row.lectureId, "vtt").also { staged += it } }

                    dao.updateSubtitlePaths(
                        row.lectureId,
                        srtDest?.second?.absolutePath ?: row.subtitleSrtPath,
                        vttDest?.second?.absolutePath ?: row.subtitleVttPath
                    )
                    staged.forEach { (src, _) -> src.delete() }
                    moved += staged.size
                } catch (e: Exception) {
                    // DB 没写成：撤掉复制出来的新文件，旧文件留在原位等下次重试
                    staged.forEach { (_, dest) -> dest.delete() }
                    staged.forEach { (src, _) -> stillReferenced += src.name }
                    failed++
                    Log.w(TAG, "MIGRATE_ROW_FAILED lectureId=${row.lectureId}: ${e.message}")
                }
            }

            var deleted = 0
            legacyDir.listFiles()?.forEach { f ->
                if (f.isFile && f.name !in stillReferenced && f.delete()) deleted++
            }
            if ((legacyDir.listFiles()?.size ?: 0) == 0) legacyDir.delete()

            Log.d(TAG, "MIGRATE rows=${rows.size} moved=$moved failed=$failed deleted=$deleted")
        } catch (e: Exception) {
            // 迁移失败绝不能影响启动：留着旧目录，下次冷启动再试
            Log.w(TAG, "migrateIfNeeded failed: ${e.message}", e)
        }
    }

    /** 只认「确实躺在旧共享目录里的文件」；路径为空、不在旧目录、文件已丢失都返回 null。 */
    private fun String?.toLegacyFile(): File? {
        if (this.isNullOrBlank()) return null
        val file = File(this)
        return file.takeIf { it.parentFile?.name == LEGACY_DIR_NAME && it.isFile }
    }

    /**
     * 复制进会话目录，返回 (旧文件, 新文件)。
     *
     * 复制失败时把可能写了半截的新文件删掉再抛，避免回滚逻辑漏掉它。
     */
    private fun stage(src: File, lectureId: String, extension: String): Pair<File, File> {
        val dest = scopedStorageDataSource.createSubtitleFile(lectureId, extension)
        try {
            if (dest.exists()) dest.delete()   // 目标已有说明之前搬过/重生成过，以本次为准
            src.copyTo(dest, overwrite = true)
            return src to dest
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    companion object {
        /** 旧版共享字幕目录（相对 `filesDir`）。 */
        private const val LEGACY_DIR_NAME = "subtitles"
        private const val TAG = "LecturePal_MigrateSubtitle"
    }
}
