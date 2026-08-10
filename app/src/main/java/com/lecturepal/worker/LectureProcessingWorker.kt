package com.lecturepal.worker

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lecturepal.app.data.local.VoskSubtitleDataSource
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import com.lecturepal.app.domain.usecase.LocalAiSummaryUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 讲座处理 Worker
 *
 * 输入：lectureId, videoUri, audioUri
 * 流程：
 *   1. 如果提供了 videoUri，提取音频
 *   2. ASR 语音识别（Vosk）
 *   3. 生成字幕
 *   4. AI 总结
 *   5. 保存到数据库
 *
 * 所有步骤在后台线程执行，不阻塞 UI。
 */
@HiltWorker
class LectureProcessingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val lectureRepo: ILectureRepo,
    private val subtitleRepo: ISubtitleRepo,
    private val voskSubtitleDataSource: VoskSubtitleDataSource,
    private val localAiSummaryUseCase: LocalAiSummaryUseCase
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val TAG = "LecturePal_Worker"
        const val KEY_LECTURE_ID = "lecture_id"
        const val KEY_VIDEO_URI = "video_uri"
        const val KEY_AUDIO_URI = "audio_uri"
        const val KEY_RESULT = "result"

        // 进度
        const val PROGRESS_EXTRACT_AUDIO = 10
        const val PROGRESS_ASR = 40
        const val PROGRESS_SUBTITLE = 60
        const val PROGRESS_SUMMARY = 80
        const val PROGRESS_DONE = 100
    }

    override suspend fun doWork(): Result {
        val lectureId = inputData.getString(KEY_LECTURE_ID) ?: return failure("Missing lecture_id")
        val videoUri = inputData.getString(KEY_VIDEO_URI)
        val audioUri = inputData.getString(KEY_AUDIO_URI)

        android.util.Log.d(TAG, "LectureProcessingWorker started for lectureId=$lectureId")
        setProgress(workDataOf("progress" to 0, "stage" to "STARTED"))

        try {
            // Step 1: 提取音频（如果提供了 videoUri 但没有 audioUri）
            val effectiveAudioUri = if (videoUri != null && !videoUri.isNullOrEmpty()) {
                extractAudioFromVideo(videoUri, lectureId)
            } else {
                audioUri ?: ""
            }

            if (effectiveAudioUri.isNullOrEmpty()) {
                return failure("No audio source available")
            }

            android.util.Log.d(TAG, "AUDIO_EXTRACTED lectureId=$lectureId audio=$effectiveAudioUri")
            setProgress(workDataOf("progress" to PROGRESS_EXTRACT_AUDIO, "stage" to "AUDIO_EXTRACTED"))

            // 更新讲座处理状态
            lectureRepo.updateProcessingProgress(lectureId, PROGRESS_EXTRACT_AUDIO, "PROCESSING", "音频提取完成")

            // Step 2: ASR 语音识别
            android.util.Log.d(TAG, "ASR_STARTED lectureId=$lectureId")
            setProgress(workDataOf("progress" to PROGRESS_EXTRACT_AUDIO, "stage" to "ASR_STARTED"))

            val subtitleRecords = voskSubtitleDataSource.recognizeAudio(effectiveAudioUri)
            android.util.Log.d(TAG, "ASR_FINISHED lectureId=$lectureId words=${subtitleRecords.size}")

            lectureRepo.updateProcessingProgress(lectureId, PROGRESS_ASR, "PROCESSING", "语音识别完成")
            setProgress(workDataOf("progress" to PROGRESS_ASR, "stage" to "ASR_FINISHED"))

            // Step 3: 生成字幕
            android.util.Log.d(TAG, "SUBTITLE_STARTED lectureId=$lectureId")
            val subtitles = subtitleRecords.mapIndexed { index, result ->
                com.lecturepal.app.domain.model.Subtitle(
                    subtitleId = java.util.UUID.randomUUID().toString(),
                    lectureId = lectureId,
                    text = result.text,
                    startTimeMs = result.startTimeMs,
                    endTimeMs = result.endTimeMs,
                    confidence = result.confidence,
                    orderIndex = index,
                    createTime = System.currentTimeMillis()
                )
            }
            subtitles.forEach { subtitleRepo.saveSubtitle(it) }
            android.util.Log.d(TAG, "SUBTITLE_GENERATED lectureId=$lectureId subtitles=${subtitles.size}")

            lectureRepo.updateProcessingProgress(lectureId, PROGRESS_SUBTITLE, "PROCESSING", "字幕生成完成")
            setProgress(workDataOf("progress" to PROGRESS_SUBTITLE, "stage" to "SUBTITLE_GENERATED"))

            // Step 4: AI 总结
            android.util.Log.d(TAG, "SUMMARY_STARTED lectureId=$lectureId")
            val summaryResult = localAiSummaryUseCase.generateSummary(lectureId)
            if (summaryResult.isSuccess) {
                android.util.Log.d(TAG, "SUMMARY_COMPLETED lectureId=$lectureId")
            } else {
                android.util.Log.w(TAG, "SUMMARY_FAILED lectureId=$lectureId: ${summaryResult.message}")
            }

            lectureRepo.updateProcessingProgress(lectureId, PROGRESS_DONE, "COMPLETED", "处理完成")
            setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "COMPLETED"))

            android.util.Log.d(TAG, "LectureProcessingWorker completed for lectureId=$lectureId")
            return Result.success(workDataOf(KEY_RESULT to "success"))

        } catch (e: Exception) {
            android.util.Log.e(TAG, "LectureProcessingWorker failed for lectureId=$lectureId: ${e.message}", e)
            lectureRepo.updateProcessingProgress(lectureId, PROGRESS_DONE, "FAILED", "处理失败: ${e.message}")
            setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "FAILED"))
            return Result.failure(workDataOf(KEY_RESULT to "failed: ${e.message}"))
        }
    }

    /**
     * 从视频文件中提取音频轨道，保存为临时 AAC 文件
     */
    private suspend fun extractAudioFromVideo(videoUriStr: String, lectureId: String): String {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "AUDIO_EXTRACT_START video=$videoUriStr")
            val videoUri = Uri.parse(videoUriStr)
            val outputFile = File(applicationContext.cacheDir, "audio_${lectureId}_${System.currentTimeMillis()}.m4a")

            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null
            try {
                extractor = MediaExtractor().apply {
                    setDataSource(applicationContext, videoUri, null)
                }

                // 找到音频轨道
                var audioTrackIndex = -1
                var trackFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        audioTrackIndex = i
                        trackFormat = format
                        break
                    }
                }

                if (audioTrackIndex < 0 || trackFormat == null) {
                    throw IllegalStateException("No audio track found in video")
                }

                extractor.selectTrack(audioTrackIndex)
                muxer = MediaMuxer(
                    outputFile.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                )
                val writeTrackIndex = muxer.addTrack(trackFormat)
                muxer.start()

                val buffer = ByteBuffer.allocate(64 * 1024)
                val bufferInfo = MediaCodec.BufferInfo()

                while (true) {
                    buffer.clear()
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break

                    buffer.rewind()
                    buffer.limit(sampleSize)
                    bufferInfo.set(0, sampleSize, extractor.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(writeTrackIndex, buffer, bufferInfo)
                    extractor.advance()
                }

                muxer.stop()
                android.util.Log.d(TAG, "AUDIO_EXTRACT_FINISHED file=${outputFile.absolutePath}")

                // 返回 content URI（通过 MediaStore 保存）
                val audioFileUri = saveToMediaStore(outputFile, lectureId)
                outputFile.delete()
                audioFileUri

            } finally {
                extractor?.release()
                try { muxer?.release() } catch (_: Exception) {}
            }
        }
    }

    private fun saveToMediaStore(file: File, lectureId: String): String {
        val contentValues = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Audio.Media.DISPLAY_NAME, "lecture_audio_${lectureId.take(8)}.m4a")
            put(android.provider.MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(android.provider.MediaStore.Audio.Media.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_MUSIC}/LecturePal")
            put(android.provider.MediaStore.Audio.Media.IS_PENDING, 0)
        }
        val collectionUri = android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val uri = applicationContext.contentResolver.insert(collectionUri, contentValues)
            ?: return file.absolutePath

        applicationContext.contentResolver.openOutputStream(uri)?.use { output ->
            file.inputStream().use { input -> input.copyTo(output) }
        }
        return uri.toString()
    }

    private fun failure(message: String): Result {
        android.util.Log.e(TAG, "LectureProcessingWorker failed: $message")
        return Result.failure(workDataOf(KEY_RESULT to message))
    }
}