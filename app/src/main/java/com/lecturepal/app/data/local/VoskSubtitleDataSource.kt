package com.lecturepal.app.data.local

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import org.vosk.Model
import org.vosk.Recognizer
import java.nio.ByteBuffer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class VoskSubtitleDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private val TAG = "LecturePal_Vosk"
    private var model: Model? = null
    private var recognizer: Recognizer? = null

    companion object {
        private const val MODEL_ASSET_PATH = "vosk-model-small-cn-0.22"
        private const val SAMPLE_RATE = 16000
        private const val CHANNEL_COUNT = 1
    }

    private suspend fun ensureModelLoaded(): Boolean {
        return withContext(Dispatchers.IO) {
            if (model != null) {
                return@withContext true
            }

            val modelDir = File(context.filesDir, "vosk-model")
            val modelPath = modelDir.absolutePath

            if (!modelDir.exists()) {
                android.util.Log.d(TAG, "Copying Vosk model from assets")
                if (!copyModelFromAssets(MODEL_ASSET_PATH, modelDir)) {
                    android.util.Log.e(TAG, "Failed to copy Vosk model")
                    return@withContext false
                }
            }

            try {
                model = Model(modelPath)
                android.util.Log.d(TAG, "Vosk model loaded successfully")
                true
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to load Vosk model: ${e.message}", e)
                false
            }
        }
    }

    private fun copyModelFromAssets(sourcePath: String, destDir: File): Boolean {
        return try {
            destDir.mkdirs()

            val assetManager = context.assets
            val files = assetManager.list(sourcePath) ?: return false

            for (file in files) {
                val inputPath = "$sourcePath/$file"
                val outputFile = File(destDir, file)

                val subFiles = assetManager.list(inputPath)
                if (subFiles != null && subFiles.isNotEmpty()) {
                    copyModelFromAssets(inputPath, outputFile)
                    continue
                }

                val inputStream: InputStream = assetManager.open(inputPath)
                val outputStream = FileOutputStream(outputFile)

                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                }

                outputStream.close()
                inputStream.close()
            }

            android.util.Log.d(TAG, "Vosk model copied to: ${destDir.absolutePath}")
            true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to copy model: ${e.message}", e)
            false
        }
    }

    suspend fun recognizeAudio(audioPath: String): List<SubtitleResult> {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "Starting speech recognition for: $audioPath")

            if (!ensureModelLoaded()) {
                return@withContext emptyList()
            }

            val results = mutableListOf<SubtitleResult>()
            var extractor: MediaExtractor? = null
            var audioRecord: AudioRecord? = null

            try {
                val format = getAudioFormat(audioPath)
                if (format == null) {
                    android.util.Log.e(TAG, "Failed to get audio format")
                    return@withContext emptyList()
                }

                val sampleRate = format.sampleRate
                val channelCount = format.channelCount
                android.util.Log.d(TAG, "Audio format: $sampleRate Hz, $channelCount channels")

                recognizer = Recognizer(model, sampleRate.toFloat())
                recognizer?.setMaxAlternatives(1)
                recognizer?.setWords(true)

                extractor = MediaExtractor().apply {
                    val audioUri = Uri.parse(audioPath)
                    if (audioUri.scheme in listOf("content", "file")) {
                        setDataSource(context, audioUri, null)
                    } else {
                        setDataSource(audioPath)
                    }
                }

                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    android.util.Log.e(TAG, "No audio track found")
                    return@withContext emptyList()
                }

                extractor.selectTrack(audioTrackIndex)

                val bufferSize = AudioRecord.getMinBufferSize(
                    sampleRate,
                    if (channelCount == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )

                val buffer = ByteArray(bufferSize)
                var totalBytesRead = 0L
                var startTimeMs = 0L

                while (true) {
                    val bytesRead = extractor.readSampleData(ByteBuffer.wrap(buffer), 0)
                    if (bytesRead < 0) {
                        android.util.Log.d(TAG, "End of audio stream")
                        break
                    }

                    totalBytesRead += bytesRead

                    if (recognizer?.acceptWaveForm(buffer, bytesRead) == true) {
                            val result = recognizer?.result
                            result?.let {
                                val subtitle = parseVoskResult(it, startTimeMs)
                                subtitle?.let { sub ->
                                    results.add(sub)
                                    android.util.Log.d(TAG, "Recognized: ${sub.text} (${sub.startTimeMs}ms - ${sub.endTimeMs}ms)")
                                }
                            }
                        } else {
                            val partialResult = recognizer?.partialResult
                            partialResult?.let {
                                android.util.Log.v(TAG, "Partial: $it")
                            }
                        }

                    val durationMs = (totalBytesRead * 1000L) / (sampleRate * channelCount * 2)
                    startTimeMs = durationMs
                }

                val finalResult = recognizer?.finalResult
                finalResult?.let {
                    val subtitle = parseVoskResult(it, startTimeMs)
                    subtitle?.let { sub ->
                        results.add(sub)
                        android.util.Log.d(TAG, "Final: ${sub.text}")
                    }
                }

                android.util.Log.d(TAG, "Recognition completed, ${results.size} subtitles")
                results

            } catch (e: Exception) {
                android.util.Log.e(TAG, "Speech recognition failed: ${e.message}", e)
                results
            } finally {
                extractor?.release()
                recognizer?.close()
                recognizer = null
            }
        }
    }

    private fun getAudioFormat(audioPath: String): AudioFormatInfo? {
        var extractor: MediaExtractor? = null
        try {
            extractor = MediaExtractor().apply {
                val audioUri = Uri.parse(audioPath)
                if (audioUri.scheme in listOf("content", "file")) {
                    setDataSource(context, audioUri, null)
                } else {
                    setDataSource(audioPath)
                }
            }

            val audioTrackIndex = findAudioTrack(extractor)
            if (audioTrackIndex < 0) {
                return null
            }

            val format = extractor.getTrackFormat(audioTrackIndex)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            return AudioFormatInfo(sampleRate, channelCount)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to get audio format: ${e.message}")
            return null
        } finally {
            extractor?.release()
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

    private fun parseVoskResult(result: String, currentTimeMs: Long): SubtitleResult? {
        return try {
            val json = org.json.JSONObject(result)
            val text = json.optString("text", "").trim()

            if (text.isEmpty()) {
                return null
            }

            val words = json.optJSONArray("result")
            var startTimeMs = 0L
            var endTimeMs = currentTimeMs

            if (words != null && words.length() > 0) {
                val firstWord = words.getJSONObject(0)
                startTimeMs = (firstWord.optDouble("start", 0.0) * 1000).toLong()

                val lastWord = words.getJSONObject(words.length() - 1)
                endTimeMs = (lastWord.optDouble("end", 0.0) * 1000).toLong()
            }

            SubtitleResult(text, startTimeMs, endTimeMs, 0.9f)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to parse Vosk result: ${e.message}")
            null
        }
    }

    fun release() {
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
    }

    data class AudioFormatInfo(val sampleRate: Int, val channelCount: Int)

    data class SubtitleResult(
        val text: String,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val confidence: Float
    )
}