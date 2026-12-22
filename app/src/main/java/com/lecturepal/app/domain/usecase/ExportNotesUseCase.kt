package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.domain.ai.AiAnalysisResult
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.IAiResultRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import com.lecturepal.app.domain.text.MathText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把一场讲座导出成 Markdown 笔记，落到 `Download/讲忆/讲忆_<标题>_<时间戳>.md`。
 *
 * 竞品（Otter / 通义听悟 / 飞书妙记 / Notta）都能把一场课的摘要、重点和逐字稿
 * 一键导出——录完的东西只留在 App 里，期末复习还是得回到手机上一场一场点。
 * 导出后可以直接丢进 Obsidian / Typora / 微信文件，标题层级和时间戳都按
 * 通用 Markdown 写，不依赖任何私有格式。
 *
 * 内容取舍：
 * - 有 AI 分析就带上「摘要 / 重点 / 关键词」，没配 Key 就只导字幕，不编造摘要。
 * - 逐字稿按 startTimeMs 排序，每行带可读时间戳，方便对照视频跳转。
 * - 字幕为空且没有 AI 结果时直接失败，避免导出一个只有标题的空文件。
 */
class ExportNotesUseCase @Inject constructor(
    private val lectureRepo: ILectureRepo,
    private val subtitleRepo: ISubtitleRepo,
    private val aiResultRepo: IAiResultRepo,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    /** 成功时 data 是给用户看的保存路径（`Download/讲忆/...md`）。 */
    suspend fun export(lectureId: String): Result<String> = withContext(Dispatchers.IO) {
        val session = lectureRepo.getSessionById(lectureId).data
            ?: return@withContext Result.failure(404, "讲座不存在，无法导出")

        val subtitles = runCatching { subtitleRepo.getSubtitlesByLectureId(lectureId) }
            .getOrDefault(emptyList())
        // AI 结果读取失败不应挡住字幕导出——它只是可选的一段
        val analysis = runCatching { aiResultRepo.getLatestAnalysis(lectureId) }.getOrNull()

        if (subtitles.isEmpty() && analysis == null) {
            return@withContext Result.failure(400, "这场讲座还没有字幕或 AI 笔记，暂无可导出的内容")
        }

        val markdown = LectureNotesFormatter.build(session, subtitles, analysis)
        val savedPath = scopedStorageDataSource.saveTextToDownloads(
            displayName = scopedStorageDataSource.buildNotesDisplayName(session.title),
            content = markdown
        )

        if (savedPath != null) {
            Result.success(savedPath, "已导出到 $savedPath")
        } else {
            Result.failure(500, "导出失败：无法写入下载目录")
        }
    }
}

/**
 * Markdown 笔记的纯拼装逻辑，不碰 IO、不碰 Android API，方便单测。
 */
object LectureNotesFormatter {

    fun build(
        session: LectureSession,
        subtitles: List<Subtitle>,
        analysis: AiAnalysisResult?
    ): String = buildString {
        appendLine("# ${session.title.ifBlank { "未命名讲座" }}")
        appendLine()

        val meta = buildList {
            add(formatDate(session.startTime))
            if (session.durationMs > 0) add("时长 ${formatDuration(session.durationMs)}")
            if (subtitles.isNotEmpty()) add("字幕 ${subtitles.size} 条")
        }
        if (meta.isNotEmpty()) {
            appendLine("> ${meta.joinToString(" · ")}")
            appendLine()
        }

        if (analysis != null) {
            if (analysis.summary.isNotBlank()) {
                appendLine("## 摘要")
                appendLine()
                // 公式转 Unicode：导出的 .md 会进 Typora / 微信，
                // 那边不认 LaTeX，`\(x\)` 就是一串反斜杠。
                appendLine(MathText.normalizeDocument(analysis.summary.trim()))
                appendLine()
            }
            if (analysis.keyPoints.isNotEmpty()) {
                appendLine("## 重点")
                appendLine()
                analysis.keyPoints.filter { it.isNotBlank() }.forEachIndexed { index, point ->
                    appendLine("${index + 1}. ${MathText.normalizeInline(point.trim())}")
                }
                appendLine()
            }
            if (analysis.keywords.isNotEmpty()) {
                appendLine("## 关键词")
                appendLine()
                appendLine(analysis.keywords.filter { it.isNotBlank() }.joinToString(" · ") { "`${it.trim()}`" })
                appendLine()
            }
        }

        appendLine("## 逐字稿")
        appendLine()
        if (subtitles.isEmpty()) {
            appendLine("_（这场讲座还没有生成字幕）_")
        } else {
            subtitles.sortedBy { it.startTimeMs }.forEach { subtitle ->
                val text = subtitle.text.trim().replace('\n', ' ')
                if (text.isEmpty()) return@forEach
                val speaker = subtitle.speakerLabel
                    .takeIf { it.isNotBlank() }
                    ?.let { "**【$it】** " }
                    ?: ""
                appendLine("- **${formatClock(subtitle.startTimeMs)}** $speaker$text")
            }
        }
    }

    /** 逐字稿时间戳：不足一小时 `MM:SS`，超过一小时 `H:MM:SS`。 */
    internal fun formatClock(milliseconds: Long): String {
        val totalSeconds = (milliseconds.coerceAtLeast(0L)) / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    internal fun formatDuration(milliseconds: Long): String {
        val totalMinutes = (milliseconds.coerceAtLeast(0L)) / 60000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return when {
            hours > 0 && minutes > 0 -> "$hours 小时 $minutes 分"
            hours > 0 -> "$hours 小时"
            else -> "$minutes 分钟"
        }
    }

    private fun formatDate(timestamp: Long): String {
        if (timestamp <= 0L) return "未知日期"
        return SimpleDateFormat("yyyy年M月d日 HH:mm", Locale.CHINA).format(Date(timestamp))
    }
}
