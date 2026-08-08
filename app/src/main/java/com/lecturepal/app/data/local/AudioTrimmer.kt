package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

@RequiresApi(Build.VERSION_CODES.Q)
class AudioTrimmer {

    private val TAG = "LecturePal_AudioTrimmer"

    suspend fun trimAudio(
        context: Context,
        srcUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFileName: String = "trimmed_${System.currentTimeMillis()}.m4a"
    ): Result<Uri> {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "Starting audio trim: $startMs - $endMs")

            val startTimeUs = startMs * 1000L
            val endTimeUs = endMs * 1000L

            if (startTimeUs >= endTimeUs) {
                return@withContext Result.failure(400, "开始时间必须小于结束时间")
            }

            val outputDir = File(context.filesDir, "audio_trims")
            if (!outputDir.exists() && !outputDir.mkdirs()) {
                return@withContext Result.failure(500, "无法创建输出目录")
            }
            val outputFile = File(outputDir, outputFileName)
            val outputPath = outputFile.absolutePath

            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null

            try {
                extractor = MediaExtractor().apply {
                    setDataSource(context, srcUri, null)
                }

                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    return@withContext Result.failure(400, "未找到音轨")
                }

                extractor.selectTrack(audioTrackIndex)
                val inputFormat = extractor.getTrackFormat(audioTrackIndex)

                val durationUs = inputFormat.getLong(MediaFormat.KEY_DURATION)
                if (endTimeUs > durationUs) {
                    return@withContext Result.failure(400, "结束时间超出音频时长")
                }

                muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outputTrackIndex = muxer.addTrack(inputFormat)
                muxer.start()

                extractor.seekTo(startTimeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val bufferInfo = android.media.MediaCodec.BufferInfo()
                val bufferSize = inputFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    .coerceAtLeast(8192)
                val byteBuffer = ByteBuffer.allocate(bufferSize)

                var firstSampleTimeUs = 0L
                var isFirstSample = true

                while (true) {
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs >= endTimeUs) {
                        break
                    }

                    byteBuffer.clear()
                    val bytesRead = extractor.readSampleData(byteBuffer, 0)
                    if (bytesRead < 0) {
                        break
                    }

                    byteBuffer.flip()

                    if (isFirstSample) {
                        firstSampleTimeUs = sampleTimeUs
                        isFirstSample = false
                    }

                    bufferInfo.apply {
                        offset = 0
                        size = bytesRead
                        presentationTimeUs = sampleTimeUs - firstSampleTimeUs
                        flags = extractor.sampleFlags
                    }

                    muxer.writeSampleData(outputTrackIndex, byteBuffer, bufferInfo)
                    extractor.advance()
                }

                muxer.stop()

                android.util.Log.d(TAG, "Audio trim completed: $outputPath")

                val outputUri = Uri.fromFile(outputFile)
                Result.success(outputUri)

            } catch (e: Exception) {
                android.util.Log.e(TAG, "Audio trim failed: ${e.message}", e)
                File(outputPath).delete()
                Result.failure(500, e.message ?: "音频切片失败")
            } finally {
                extractor?.release()
                muxer?.release()
            }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("audio/") == true) {
                return i
            }
        }
        return -1
    }
}