package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.SherpaSubtitleDataSource
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

class LocalAiSummaryUseCase @Inject constructor(
    private val subtitleRepo: ISubtitleRepo,
    private val lectureRepo: ILectureRepo,
    private val sherpaSubtitleDataSource: SherpaSubtitleDataSource
) {

    suspend fun generateSummary(lectureId: String): Result<String> {
        return withContext(Dispatchers.Default) {
            try {
                lectureRepo.updateProcessingProgress(lectureId, 50, "SUMMARIZING", "AI摘要生成中")

                val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
                val summaryText = subtitles.joinToString(" ") { it.text }

                lectureRepo.updateSummary(lectureId, summaryText)
                lectureRepo.updateProcessingProgress(lectureId, 60, "SUMMARIZING", "摘要生成完成")

                Result.success(summaryText)
            } catch (e: Exception) {
                android.util.Log.e("LocalAiSummaryUseCase", "Generate summary failed: ${e.message}", e)
                Result.failure(500, e.message ?: "摘要生成失败")
            }
        }
    }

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

    suspend fun exportSubtitlesToSrt(lectureId: String, outputPath: String): Result<String> {
        return withContext(Dispatchers.IO) {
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

    private fun formatTime(milliseconds: Long): String {
        val hours = (milliseconds / 3600000).toInt()
        val minutes = ((milliseconds % 3600000) / 60000).toInt()
        val seconds = ((milliseconds % 60000) / 1000).toInt()
        val ms = (milliseconds % 1000).toInt()

        return String.format("%02d:%02d:%02d,%03d", hours, minutes, seconds, ms)
    }
}