package com.lecturepal.app.data.local

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 「问这节课」的问答历史落盘（2026-12-21）。
 *
 * 多轮追问上线后，历史原本只活在 `AiAnalysisViewModel` 的内存里——退出详情页就没了，
 * 回来重新问等于从头开始。这里把**成功**的问答写进会话目录：
 * `files/lecture/{lectureId}/qa_history.json`，跟着 `deleteLectureDir` 一起删。
 *
 * 几条刻意的取舍：
 * - **只存成功的问答**：失败气泡（"问答失败: …"）对下一次提问是噪音，不落盘；
 * - **文件坏了当没有**：历史是缓存，不是事实来源，解析失败直接返回空，
 *   绝不能让它挡住详情页打开；
 * - **原子写**：先写 `.tmp` 再 rename，避免杀进程时留下半截 JSON；
 * - **上限 [MAX_ENTRIES] 条**：超出后丢最旧的。真正送进模型的是
 *   `AgentHistory.trim` 的最近 6 轮，这里多留一些只是为了 UI 能翻到更早的问答。
 */
@Singleton
class QaHistoryStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: ScopedStorageDataSource
) {

    data class Entry(val question: String, val answer: String, val createdAt: Long)

    /** 读侧不建目录：打开问答页不该在磁盘上留一个空的会话目录（见 `getLectureDirPath`）。 */
    private fun file(lectureId: String, createIfMissing: Boolean = false): File =
        File(storage.getLectureDirPath(lectureId, createIfMissing), FILE_NAME)

    suspend fun load(lectureId: String): List<Entry> = withContext(Dispatchers.IO) {
        val f = file(lectureId)
        if (!f.exists() || f.length() == 0L) return@withContext emptyList()
        try {
            val arr = JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val question = o.optString("q")
                val answer = o.optString("a")
                if (question.isBlank() || answer.isBlank()) null
                else Entry(question, answer, o.optLong("t"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "load qa history failed: ${e.message}", e)
            emptyList()
        }
    }

    /** 追加一轮成功问答；写失败只记日志，不影响这一次回答的展示。 */
    suspend fun append(lectureId: String, question: String, answer: String) =
        withContext(Dispatchers.IO) {
            try {
                val entries = load(lectureId) +
                    Entry(question, answer, System.currentTimeMillis())
                write(lectureId, entries.takeLast(MAX_ENTRIES))
            } catch (e: Exception) {
                Log.e(TAG, "append qa history failed: ${e.message}", e)
            }
        }

    suspend fun clear(lectureId: String) = withContext(Dispatchers.IO) {
        file(lectureId).delete()
        Unit
    }

    private fun write(lectureId: String, entries: List<Entry>) {
        val arr = JSONArray()
        entries.forEach {
            arr.put(
                JSONObject()
                    .put("q", it.question)
                    .put("a", it.answer)
                    .put("t", it.createdAt)
            )
        }
        val target = file(lectureId, createIfMissing = true)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(arr.toString())
        // rename 在 Windows / Android 上都会覆盖目标（Java 的 File.renameTo 在 POSIX 下覆盖）。
        if (!tmp.renameTo(target)) {
            target.writeText(arr.toString())
            tmp.delete()
        }
    }

    companion object {
        private const val TAG = "LecturePal_DEBUG"
        private const val FILE_NAME = "qa_history.json"
        private const val MAX_ENTRIES = 50
    }
}
