package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import androidx.annotation.RequiresApi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class AudioSliceDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private val TAG = "LecturePal_AudioSlice"

    suspend fun sliceAudio(
        inputAudioPath: String,
        lectureId: String,
        startTimeUs: Long,
        endTimeUs: Long
    ): String {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "Starting audio slice: $startTimeUs - $endTimeUs")
            
            val outputPath = scopedStorageDataSource.createAudioSliceFile(lectureId)
            android.util.Log.d(TAG, "Output path: $outputPath")

            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null

            try {
                extractor = MediaExtractor().apply {
                    setDataSource(inputAudioPath)
                }

                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    throw Exception("No audio track found in input file")
                }

                extractor.selectTrack(audioTrackIndex)
                val inputFormat = extractor.getTrackFormat(audioTrackIndex)

                val sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                android.util.Log.d(TAG, "Audio format: $sampleRate Hz, $channelCount channels")

                muxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val outputTrackIndex = muxer.addTrack(inputFormat)
                muxer.start()

                extractor.seekTo(startTimeUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val bufferInfo = android.media.MediaCodec.BufferInfo()
                val bufferSize = inputFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                    .coerceAtLeast(8192)
                val byteBuffer = ByteBuffer.allocate(bufferSize)

                var totalSamples = 0

                while (true) {
                    val sampleTimeUs = extractor.sampleTime
                    if (sampleTimeUs >= endTimeUs) {
                        android.util.Log.d(TAG, "Reached end time: $sampleTimeUs >= $endTimeUs")
                        break
                    }

                    byteBuffer.clear()
                    val bytesRead = extractor.readSampleData(byteBuffer, 0)
                    if (bytesRead < 0) {
                        android.util.Log.d(TAG, "End of stream")
                        break
                    }

                    byteBuffer.flip()

                    bufferInfo.apply {
                        offset = 0
                        size = bytesRead
                        presentationTimeUs = sampleTimeUs - startTimeUs
                        flags = extractor.sampleFlags
                    }

                    muxer.writeSampleData(outputTrackIndex, byteBuffer, bufferInfo)
                    extractor.advance()
                    totalSamples++
                }

                android.util.Log.d(TAG, "Sliced $totalSamples samples")
                outputPath

            } catch (e: Exception) {
                android.util.Log.e(TAG, "Audio slicing failed: ${e.message}", e)
                File(outputPath).delete()
                throw e
            } finally {
                extractor?.release()
                try {
                    muxer?.stop()
                } catch (e: Exception) {
                }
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

    suspend fun sliceAudioIntoSegments(
        inputAudioPath: String,
        lectureId: String,
        segmentDurationMs: Long
    ): List<String> {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "Slicing audio into segments of ${segmentDurationMs}ms")

            var extractor: MediaExtractor? = null
            val segmentPaths = mutableListOf<String>()

            try {
                extractor = MediaExtractor().apply {
                    setDataSource(inputAudioPath)
                }

                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    throw Exception("No audio track found")
                }

                extractor.selectTrack(audioTrackIndex)
                val inputFormat = extractor.getTrackFormat(audioTrackIndex)

                val durationUs = inputFormat.getLong(MediaFormat.KEY_DURATION)
                val segmentDurationUs = segmentDurationMs * 1000L

                android.util.Log.d(TAG, "Total duration: ${durationUs / 1000000.0}s")

                var currentStartUs = 0L
                var segmentIndex = 0

                while (currentStartUs < durationUs) {
                    val currentEndUs = (currentStartUs + segmentDurationUs).coerceAtMost(durationUs)
                    
                    if (currentEndUs - currentStartUs > 100000L) {
                        val segmentPath = sliceAudio(inputAudioPath, lectureId, currentStartUs, currentEndUs)
                        segmentPaths.add(segmentPath)
                        android.util.Log.d(TAG, "Created segment $segmentIndex: ${currentStartUs/1000000.0}s - ${currentEndUs/1000000.0}s")
                    }

                    currentStartUs = currentEndUs
                    segmentIndex++
                }

                segmentPaths

            } finally {
                extractor?.release()
            }
        }
    }

    suspend fun getAudioDurationUs(audioPath: String): Long {
        return withContext(Dispatchers.IO) {
            var extractor: MediaExtractor? = null
            try {
                extractor = MediaExtractor().apply {
                    setDataSource(audioPath)
                }

                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    return@withContext 0L
                }

                val format = extractor.getTrackFormat(audioTrackIndex)
                format.getLong(MediaFormat.KEY_DURATION)

            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to get audio duration: ${e.message}")
                0L
            } finally {
                extractor?.release()
            }
        }
    }
}