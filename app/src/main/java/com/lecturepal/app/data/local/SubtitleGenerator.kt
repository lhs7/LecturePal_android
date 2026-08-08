package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

@RequiresApi(Build.VERSION_CODES.Q)
class SubtitleGenerator(private val context: Context) {

    private val TAG = "LecturePal_Subtitle"
    private val MODEL_ASSET_PATH = "vosk-model-small-cn-0.22"
    private val TARGET_SAMPLE_RATE = 16000
    private val TARGET_CHANNELS = 1

    private var model: Model? = null

    suspend fun prepareModel(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val modelDir = File(context.filesDir, "vosk-model-small-cn-0.22")
            if (modelDir.exists() && modelDir.listFiles()?.isNotEmpty() == true) {
                return@withContext Result.success(Unit)
            }

            val assetManager = context.assets
            val files = assetManager.list(MODEL_ASSET_PATH) ?: emptyArray()
            modelDir.mkdirs()

            for (fileName in files) {
                val destFile = File(modelDir, fileName)
                assetManager.open("$MODEL_ASSET_PATH/$fileName").use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
            }

            android.util.Log.d(TAG, "Vosk model copied successfully")
            Result.success(Unit)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to prepare model: ${e.message}", e)
            Result.failure(500, e.message ?: "模型准备失败")
        }
    }

    suspend fun generateSubtitle(
        audioUri: Uri,
        onProgress: (Float) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.Default) {
        try {
            val prepareResult = prepareModel()
            if (!prepareResult.isSuccess) {
                return@withContext Result.failure(prepareResult.errorCode, prepareResult.message)
            }

            val pcmFile = extractPcm(audioUri)
            val durationMs = getAudioDurationMs(audioUri)

            val modelDir = File(context.filesDir, "vosk-model-small-cn-0.22")
            if (model == null) {
                model = Model(modelDir.absolutePath)
            }

            val recognizer = Recognizer(model, TARGET_SAMPLE_RATE.toFloat())
            recognizer.setMaxAlternatives(1)
            recognizer.setWords(true)

            val results = mutableListOf<SubtitleWord>()
            val bufferSize = 4096
            val pcmData = pcmFile.readBytes()
            var processedBytes = 0L

            for (offset in pcmData.indices step bufferSize) {
                val end = (offset + bufferSize).coerceAtMost(pcmData.size)
                val chunk = pcmData.copyOfRange(offset, end)

                if (recognizer.acceptWaveForm(chunk, chunk.size)) {
                    val jsonResult = JSONObject(recognizer.result)
                    parseWords(jsonResult, results)
                }

                processedBytes += chunk.size
                val progress = (processedBytes.toFloat() / pcmData.size.toFloat()).coerceIn(0f, 1f)
                onProgress(progress)
            }

            val finalResult = JSONObject(recognizer.finalResult)
            parseWords(finalResult, results)

            recognizer.close()
            pcmFile.delete()

            val srtPath = writeSrtFile(results)
            android.util.Log.d(TAG, "Subtitle generation completed: $srtPath")

            onProgress(1f)
            Result.success(srtPath)

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Subtitle generation failed: ${e.message}", e)
            Result.failure(500, e.message ?: "字幕生成失败")
        }
    }

    private fun parseWords(json: JSONObject, results: MutableList<SubtitleWord>) {
        try {
            val resultArray = json.getJSONArray("result")
            for (i in 0 until resultArray.length()) {
                val wordObj = resultArray.getJSONObject(i)
                val word = wordObj.getString("word")
                val start = wordObj.getDouble("start")
                val end = wordObj.getDouble("end")
                results.add(SubtitleWord(word, start, end))
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to parse words: ${e.message}")
        }
    }

    private fun writeSrtFile(words: List<SubtitleWord>): String {
        val outputDir = File(context.filesDir, "subtitles")
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        val outputFile = File(outputDir, "subtitle_${System.currentTimeMillis()}.srt")

        val sentences = mergeWordsIntoSentences(words)

        FileOutputStream(outputFile).use { outputStream ->
            sentences.forEachIndexed { index, sentence ->
                val srtEntry = buildString {
                    append("${index + 1}\n")
                    append("${formatTime(sentence.start)} --> ${formatTime(sentence.end)}\n")
                    append("${sentence.text}\n\n")
                }
                outputStream.write(srtEntry.toByteArray())
            }
        }

        return outputFile.absolutePath
    }

    private fun mergeWordsIntoSentences(words: List<SubtitleWord>): List<SubtitleSentence> {
        if (words.isEmpty()) return emptyList()

        val sentences = mutableListOf<SubtitleSentence>()
        var currentSentence = SubtitleSentence(words[0].word, words[0].start, words[0].end)

        for (i in 1 until words.size) {
            val word = words[i]
            val gap = word.start - currentSentence.end

            if (gap > 0.5 || word.word.endsWith("。") || word.word.endsWith("！") || word.word.endsWith("？")) {
                sentences.add(currentSentence)
                currentSentence = SubtitleSentence(word.word, word.start, word.end)
            } else {
                currentSentence.text += " ${word.word}"
                currentSentence.end = word.end
            }
        }
        sentences.add(currentSentence)

        return sentences
    }

    private fun formatTime(seconds: Double): String {
        val hours = (seconds / 3600).toInt()
        val minutes = ((seconds % 3600) / 60).toInt()
        val secs = (seconds % 60)
        val millis = ((secs - secs.toInt()) * 1000).toInt()
        return String.format("%02d:%02d:%02d,%03d", hours, minutes, secs.toInt(), millis)
    }

    private suspend fun extractPcm(audioUri: Uri): File = withContext(Dispatchers.IO) {
        val pcmFile = File(context.cacheDir, "temp_audio_${System.currentTimeMillis()}.pcm")

        var extractor: MediaExtractor? = null
        var outputStream: FileOutputStream? = null

        try {
            extractor = MediaExtractor().apply {
                setDataSource(context, audioUri, null)
            }

            val audioTrackIndex = findAudioTrack(extractor)
            extractor.selectTrack(audioTrackIndex)
            val format = extractor.getTrackFormat(audioTrackIndex)

            val originalChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            outputStream = FileOutputStream(pcmFile)
            val buffer = ByteBuffer.allocate(8192)

            while (true) {
                buffer.clear()
                val bytesRead = extractor.readSampleData(buffer, 0)
                if (bytesRead <= 0) break

                val pcmBytes = ByteArray(bytesRead)
                buffer.get(pcmBytes)

                if (originalChannels > 1 && TARGET_CHANNELS == 1) {
                    val monoBytes = convertToMono(pcmBytes)
                    outputStream.write(monoBytes)
                } else {
                    outputStream.write(pcmBytes)
                }

                extractor.advance()
            }

        } finally {
            extractor?.release()
            outputStream?.close()
        }

        pcmFile
    }

    private fun convertToMono(stereoBytes: ByteArray): ByteArray {
        val monoBytes = ByteArray(stereoBytes.size / 2)
        var monoIndex = 0
        var stereoIndex = 0
        while (stereoIndex < stereoBytes.size) {
            monoBytes[monoIndex++] = stereoBytes[stereoIndex++]
            monoBytes[monoIndex++] = stereoBytes[stereoIndex++]
            stereoIndex += 2
        }
        return monoBytes
    }

    private fun getAudioDurationMs(audioUri: Uri): Long {
        var extractor: MediaExtractor? = null
        try {
            extractor = MediaExtractor().apply {
                setDataSource(context, audioUri, null)
            }
            val audioTrackIndex = findAudioTrack(extractor)
            val format = extractor.getTrackFormat(audioTrackIndex)
            return format.getLong(MediaFormat.KEY_DURATION) / 1000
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
        return 0
    }

    data class SubtitleWord(val word: String, val start: Double, val end: Double)
    data class SubtitleSentence(var text: String, var start: Double, var end: Double)
}
