package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SherpaSubtitleDataSource
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * 本地字幕/摘要相关的用例。
 *
 * 🔴 原先这里有一个 `generateSummary(lectureId)`：它只是
 * `subtitles.joinToString(" ")` 把整段字幕拼成一行文本写进 summaryText，
 * **不读 API Key、不调任何 Provider**，但调用方（Worker / 播放页）随后都把它
 * 当成「AI 分析成功」。真正的摘要由 [AiAnalysisUseCase.analyzeLecture] 完成。
 * 该函数已删除——不要再以任何形式把「字幕拼接」冒充成 AI 摘要。
 */
class LocalAiSummaryUseCase @Inject constructor(
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo,
    private val sherpaSubtitleDataSource: SherpaSubtitleDataSource,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    suspend fun generateSubtitles(lectureId: String, audioPath: String): Result<Unit> {
        return withContext(Dispatchers.Default) {
            try {
                lectureRepo.updateProcessingProgress(lectureId, 20, "SUBTITLE", "字幕生成中")

                val sessionResult = lectureRepo.getSessionById(lectureId)
                val session = sessionResult.data
                val actualAudioPath = if (audioPath.isNotEmpty()) audioPath else session?.audioPath ?: ""

                if (actualAudioPath.isEmpty()) {
                    android.util.Log.w("LocalAiSummaryUseCase", "No audio path available, skipping subtitle generation")
                    lectureRepo.updateProcessingProgress(lectureId, 40, "SUBTITLE", "无音频源，跳过字幕生成")
                    return@withContext Result.failure(400, "无音频源可用")
                }

                val subtitleResults = sherpaSubtitleDataSource.recognizeAudio(actualAudioPath)

                if (subtitleResults.isEmpty()) {
                    android.util.Log.w("LocalAiSummaryUseCase", "Sherpa returned no results, model may not be loaded")
                    lectureRepo.updateProcessingProgress(lectureId, 40, "SUBTITLE", "未识别到语音内容")
                    return@withContext Result.failure(400, "未识别到语音内容")
                }

                val subtitles = subtitleResults.mapIndexed { index, result ->
                    Subtitle(
                        subtitleId = UUID.randomUUID().toString(),
                        lectureId = lectureId,
                        text = result.text,
                        startTimeMs = result.startTimeMs,
                        endTimeMs = result.endTimeMs,
                        confidence = result.confidence,
                        orderIndex = index,
                        createTime = System.currentTimeMillis()
                    )
                }

                // 🔴 必须原子替换而非逐条插入：UI 的「重新生成字幕」会再走这条路，
                // saveSubtitle 逐条 upsert 不删旧行，每点一次整套字幕重复入库。
                // （Worker 路径早已用 replaceSubtitles，此处曾是漏网之鱼。）
                subtitleRepo.replaceSubtitles(lectureId, subtitles)

                android.util.Log.d("LocalAiSummaryUseCase", "Generated ${subtitles.size} subtitles using Sherpa")

                lectureRepo.updateProcessingProgress(lectureId, 40, "SUBTITLE", "字幕生成完成")

                Result.success()
            } catch (e: Exception) {
                android.util.Log.e("LocalAiSummaryUseCase", "Generate subtitles failed: ${e.message}", e)
                lectureRepo.updateProcessingProgress(lectureId, 40, "SUBTITLE", "字幕生成失败")
                Result.failure(500, e.message ?: "字幕生成失败")
            }
        }
    }

    /**
     * 修正一条字幕的识别文本。
     *
     * ASR 对专业术语、人名几乎必错，不让人改就永远是一份读不顺的逐字稿。
     * 改完立刻重写会话目录里的 SRT/VTT —— 播放器读的是 VTT 文件而不是 DB，
     * 只改 DB 会出现「页面上是改过的、视频里还是错字」。
     */
    suspend fun updateSubtitleText(
        lectureId: String,
        subtitleId: String,
        newText: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            // UI 已经禁用了「保存」按钮，这里再守一道：空文本会把这一条字幕
            // 变成空 cue（播放器会闪一下空白、导出时被跳过），不是用户想要的编辑。
            if (newText.isBlank()) return@withContext Result.failure(400, "字幕内容不能为空")
            val existing = subtitleRepo.getSubtitleById(subtitleId)
                ?: return@withContext Result.failure(404, "字幕不存在，可能已被重新生成")
            subtitleRepo.saveSubtitle(existing.copy(text = newText.trim()))
            writeSubtitleFiles(lectureId)
            Result.success()
        } catch (e: Exception) {
            android.util.Log.e("LocalAiSummaryUseCase", "Update subtitle failed: ${e.message}", e)
            Result.failure(500, e.message ?: "保存字幕失败")
        }
    }

    /**
     * 按 DB 当前字幕重写 `files/lecture/{lectureId}/subtitles.{srt,vtt}`，
     * 并把绝对路径回写 lecture_sessions。
     *
     * 用固定文件名原地覆盖：编辑字幕不会产生一串 `subtitles_<ts>` 历史文件，
     * 删课删目录时也一定跟着走。
     */
    private suspend fun writeSubtitleFiles(lectureId: String): Int {
        val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
        if (subtitles.isEmpty()) return 0

        val srtFile = scopedStorageDataSource.createSubtitleFile(lectureId, "srt")
        val vttFile = scopedStorageDataSource.createSubtitleFile(lectureId, "vtt")
        srtFile.writeText(buildSrtContent(subtitles))
        vttFile.writeText(buildVttContent(subtitles))
        lectureRepo.updateSubtitleFiles(
            lectureId,
            srtFile.absolutePath,
            vttFile.absolutePath,
            subtitles.size
        )
        return subtitles.size
    }

    suspend fun exportSubtitlesToSrt(lectureId: String, outputPath: String): Result<String> {        return withContext(Dispatchers.IO) {
            try {
                val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
                if (subtitles.isEmpty()) {
                    return@withContext Result.failure(400, "没有可导出的字幕")
                }

                val srtContent = buildSrtContent(subtitles)

                java.io.File(outputPath).writeText(srtContent)
                android.util.Log.d("LocalAiSummaryUseCase", "Subtitles exported to: $outputPath")

                Result.success(outputPath)
            } catch (e: Exception) {
                android.util.Log.e("LocalAiSummaryUseCase", "Export subtitles failed: ${e.message}", e)
                Result.failure(500, e.message ?: "导出字幕失败")
            }
        }
    }

    private fun buildSrtContent(subtitles: List<Subtitle>): String {
        val sortedSubtitles = subtitles.sortedBy { it.startTimeMs }
        val builder = StringBuilder()

        sortedSubtitles.forEachIndexed { index, subtitle ->
            builder.appendLine(index + 1)
            builder.appendLine("${formatTime(subtitle.startTimeMs)} --> ${formatTime(subtitle.endTimeMs)}")
            builder.appendLine(subtitle.text)
            builder.appendLine()
        }

        return builder.toString()
    }

    private fun buildVttContent(subtitles: List<Subtitle>): String {
        val builder = StringBuilder("WEBVTT\n\n")
        subtitles.sortedBy { it.startTimeMs }.forEach { subtitle ->
            builder.appendLine("${formatVttTime(subtitle.startTimeMs)} --> ${formatVttTime(subtitle.endTimeMs)}")
            builder.appendLine(subtitle.text)
            builder.appendLine()
        }
        return builder.toString()
    }

    private fun formatTime(milliseconds: Long): String {
        val hours = (milliseconds / 3600000).toInt()
        val minutes = ((milliseconds % 3600000) / 60000).toInt()
        val seconds = ((milliseconds % 60000) / 1000).toInt()
        val ms = (milliseconds % 1000).toInt()

        // 字幕文件是数据格式，必须 ASCII 数字：默认 locale 在阿拉伯语等区域
        // 会输出本地数字，播放器解析失败（见 LectureProcessingWorker.formatSrtTime 同名注释）
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, ms)
    }

    /** VTT 时间格式：`HH:MM:SS.mmm`（与 SRT 只差逗号/句点）。 */
    private fun formatVttTime(milliseconds: Long): String {
        return formatTime(milliseconds).replace(',', '.')
    }
}