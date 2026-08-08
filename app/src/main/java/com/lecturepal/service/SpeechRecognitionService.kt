package com.lecturepal.service

import android.media.MediaExtractor
import android.media.MediaFormat
import com.lecturepal.model.SubtitleRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Recognizer
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 语音识别服务
 *
 * 使用 Vosk 离线引擎处理音频文件，生成带时间戳的字幕记录。
 * 输入：AAC/M4A 音频文件
 * 输出：List<SubtitleRecord> — 每个记录包含文本、开始时间、结束时间
 *
 * 处理流程：
 * 1. 使用 MediaExtractor 提取音频 PCM 数据
 * 2. 将 PCM 数据送入 Vosk Recognizer（16kHz / mono）
 * 3. 从 Vosk 获取逐词识别结果（含时间戳）
 * 4. 按语义断句合并为字幕段
 * 5. 输出 SubtitleRecord 列表
 */
@Singleton
class SpeechRecognitionService @Inject constructor(
    private val modelManager: VoskModelManager
) {

    companion object {
        private const val TAG = "LecturePal_ASR"
        private const val PCM_BUFFER_SIZE = 8192

        // 字幕分段参数：最大间隔（秒），超过则切分
        private const val MAX_SENTENCE_GAP_SECONDS = 0.5
        // 字幕段最大持续时间（秒），超过则强制切分
        private const val MAX_SENTENCE_DURATION_SECONDS = 8.0
        // 每段最大字数，防止过长
        private const val MAX_WORDS_PER_SEGMENT = 30
    }

    /**
     * 识别结果回调
     */
    fun interface ProgressCallback {
        fun onProgress(percent: Int, partialText: String?)
    }

    // =========================================================================
    // 公开 API
    // =========================================================================

    /**
     * 识别音频文件并生成字幕记录
     *
     * @param audioPath 音频文件路径（支持 AAC/M4A/WAV）
     * @param lectureId 讲座 ID
     * @param progressCallback 进度回调（可选）
     * @return 字幕记录列表
     */
    suspend fun recognize(
        audioPath: String,
        lectureId: String,
        progressCallback: ProgressCallback? = null
    ): List<SubtitleRecord> = withContext(Dispatchers.Default) {
        android.util.Log.d(TAG, "Starting speech recognition for: $audioPath")

        val startTime = System.currentTimeMillis()

        try {
            // 1. 获取音频格式信息
            val audioInfo = getAudioFormatInfo(audioPath)
                ?: throw IllegalStateException("Cannot read audio format from: $audioPath")

            android.util.Log.d(TAG, "Audio format: ${audioInfo.sampleRate}Hz, ${audioInfo.channelCount}ch")

            // 2. 加载 Vosk 模型
            val model = modelManager.getModel()

            // 3. 创建 Recognizer
            val recognizer = Recognizer(model, modelManager.getSampleRate()).apply {
                setMaxAlternatives(1)
                setWords(true)  // 启用逐词时间戳
            }

            // 4. 提取 PCM 并识别
            val wordResults = mutableListOf<WordResult>()
            var totalBytesRead = 0L

            // 使用 MediaExtractor 读取音频
            val extractor = MediaExtractor().apply {
                setDataSource(audioPath)
            }

            try {
                val audioTrackIndex = findAudioTrack(extractor)
                if (audioTrackIndex < 0) {
                    throw IllegalStateException("No audio track found in: $audioPath")
                }

                extractor.selectTrack(audioTrackIndex)
                // 获取音频时长
                val trackFormat = extractor.getTrackFormat(audioTrackIndex)
                val audioDurationUs = trackFormat.getLong(MediaFormat.KEY_DURATION)
                val totalBytes = audioDurationUs * audioInfo.sampleRate.toLong() * 2 / 1000000L

                val buffer = ByteBuffer.allocate(PCM_BUFFER_SIZE)

                while (true) {
                    buffer.clear()
                    val bytesRead = extractor.readSampleData(buffer, 0)
                    if (bytesRead < 0) break

                    totalBytesRead += bytesRead

                    // 提取 PCM 字节
                    val pcmBytes = ByteArray(bytesRead)
                    buffer.position(0)
                    buffer.get(pcmBytes)

                    // 如果是立体声，转换为单声道
                    val monoBytes = if (audioInfo.channelCount > 1) {
                        convertStereoToMono(pcmBytes)
                    } else {
                        pcmBytes
                    }

                    // 如果采样率不是 16kHz，需要重采样
                    // Vosk 固定要求 16kHz，这里简化处理，后续可添加重采样
                    val inputBytes = if (audioInfo.sampleRate != 16000) {
                        // 粗略降采样：跳过部分采样
                        resampleTo16000(monoBytes, audioInfo.sampleRate)
                    } else {
                        monoBytes
                    }

                    // 送入 Vosk 识别
                    if (recognizer.acceptWaveForm(inputBytes, inputBytes.size)) {
                        val resultJson = recognizer.result
                        parseWordsFromJson(resultJson, wordResults)
                    } else {
                        val partial = recognizer.partialResult
                        val partialText = try {
                            JSONObject(partial).optString("partial", null)
                        } catch (_: Exception) { null }
                        val progress = if (totalBytes > 0) {
                            ((totalBytesRead * 100) / totalBytes).toInt().coerceIn(0, 99)
                        } else 0
                        progressCallback?.onProgress(progress, partialText)
                    }

                    extractor.advance()
                }

                // 处理最终结果
                val finalResult = recognizer.finalResult
                parseWordsFromJson(finalResult, wordResults)

            } finally {
                extractor.release()
                recognizer.close()
            }

            // 5. 将逐词结果合并为字幕段
            val subtitleRecords = mergeWordsToSubtitles(wordResults, lectureId)

            val elapsed = System.currentTimeMillis() - startTime
            android.util.Log.d(TAG, "Recognition complete: ${subtitleRecords.size} subtitles in ${elapsed}ms")

            progressCallback?.onProgress(100, null)

            subtitleRecords

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Speech recognition failed: ${e.message}", e)
            throw e
        }
    }

    /**
     * 同步版本（用于非协程场景）
     */
    fun recognizeSync(
        audioPath: String,
        lectureId: String,
        progressCallback: ProgressCallback? = null
    ): List<SubtitleRecord> {
        return try {
            kotlinx.coroutines.runBlocking {
                recognize(audioPath, lectureId, progressCallback)
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Sync recognition failed: ${e.message}", e)
            emptyList()
        }
    }

    // =========================================================================
    // 音频处理
    // =========================================================================

    private data class AudioFormatInfo(
        val sampleRate: Int,
        val channelCount: Int
    )

    private fun getAudioFormatInfo(audioPath: String): AudioFormatInfo? {
        var extractor: MediaExtractor? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(audioPath) }
            val trackIndex = findAudioTrack(extractor)
            if (trackIndex < 0) return null
            val format = extractor.getTrackFormat(trackIndex)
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

    private fun findAudioTrack(extractor: MediaExtractor?): Int {
        if (extractor == null) return -1
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return -1
    }

    /**
     * 立体声 PCM 转单声道（取左声道）
     */
    private fun convertStereoToMono(stereoBytes: ByteArray): ByteArray {
        val monoBytes = ByteArray(stereoBytes.size / 2)
        var monoIdx = 0
        var stereoIdx = 0
        while (stereoIdx < stereoBytes.size - 1) {
            monoBytes[monoIdx++] = stereoBytes[stereoIdx++]
            monoBytes[monoIdx++] = stereoBytes[stereoIdx++]
            stereoIdx += 2
        }
        return monoBytes
    }

    /**
     * 粗略重采样到 16kHz
     * 通过取整倍数跳过采样点实现降采样
     */
    private fun resampleTo16000(input: ByteArray, originalSampleRate: Int): ByteArray {
        if (originalSampleRate <= 16000) return input
        val ratio = originalSampleRate.toDouble() / 16000.0
        val outputSize = (input.size / ratio / 2).toInt().coerceAtLeast(1) * 2
        val output = ByteArray(outputSize)
        var outIdx = 0
        var inIdx = 0
        var accumulator = 0.0
        while (outIdx < outputSize && inIdx < input.size - 1) {
            output[outIdx++] = input[inIdx++]
            output[outIdx++] = input[inIdx++]
            accumulator += ratio
            val skip = accumulator.toInt()
            accumulator -= skip
            inIdx += skip * 2
        }
        return output
    }

    // =========================================================================
    // Vosk 结果解析
    // =========================================================================

    private data class WordResult(
        val word: String,
        val startSec: Double,
        val endSec: Double
    )

    /**
     * 解析 Vosk JSON 结果中的逐词数据
     *
     * Vosk 返回格式：
     * {
     *   "result": [
     *     {"word": "你好", "start": 0.12, "end": 0.35, "conf": 1.0},
     *     {"word": "世界", "start": 0.36, "end": 0.58, "conf": 1.0}
     *   ],
     *   "text": "你好 世界"
     * }
     */
    private fun parseWordsFromJson(json: String, results: MutableList<WordResult>) {
        try {
            val jsonObj = JSONObject(json)
            val resultArray = jsonObj.optJSONArray("result") ?: return

            for (i in 0 until resultArray.length()) {
                val wordObj = resultArray.getJSONObject(i)
                val word = wordObj.optString("word", "").trim()
                if (word.isEmpty()) continue

                val start = wordObj.optDouble("start", 0.0)
                val end = wordObj.optDouble("end", 0.0)

                results.add(WordResult(word, start, end))
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to parse Vosk result: ${e.message}")
        }
    }

    // =========================================================================
    // 字幕合并
    // =========================================================================

    /**
     * 将逐词结果按语义合并为字幕段
     *
     * 合并策略：
     * 1. 按标点符号断句（句号、问号、感叹号）
     * 2. 单词间间隔超过 MAX_SENTENCE_GAP 则切分
     * 3. 每段不超过 MAX_SENTENCE_DURATION 秒
     * 4. 每段不超过 MAX_WORDS_PER_SEGMENT 个词
     */
    private fun mergeWordsToSubtitles(
        words: List<WordResult>,
        lectureId: String
    ): List<SubtitleRecord> {
        if (words.isEmpty()) return emptyList()

        val sentences = mutableListOf<SubtitleRecord>()
        var currentWords = mutableListOf<WordResult>()

        for (word in words) {
            val shouldSplit = shouldSplitSentence(currentWords, word)

            if (shouldSplit && currentWords.isNotEmpty()) {
                sentences.add(buildSubtitleRecord(currentWords, lectureId))
                currentWords = mutableListOf()
            }

            currentWords.add(word)
        }

        // 最后一段
        if (currentWords.isNotEmpty()) {
            sentences.add(buildSubtitleRecord(currentWords, lectureId))
        }

        return sentences
    }

    /**
     * 判断是否应当在当前词处切分
     */
    private fun shouldSplitSentence(
        currentWords: List<WordResult>,
        nextWord: WordResult
    ): Boolean {
        if (currentWords.isEmpty()) return false

        // 1. 字数上限
        if (currentWords.size >= MAX_WORDS_PER_SEGMENT) return true

        // 2. 持续时间上限
        val firstWord = currentWords.first()
        val duration = nextWord.endSec - firstWord.startSec
        if (duration >= MAX_SENTENCE_DURATION_SECONDS) return true

        // 3. 单词间隔过大
        val lastWord = currentWords.last()
        val gap = nextWord.startSec - lastWord.endSec
        if (gap > MAX_SENTENCE_GAP_SECONDS) return true

        // 4. 标点断句
        val lastText = lastWord.word
        if (lastText.endsWith("。") || lastText.endsWith("！") ||
            lastText.endsWith("？") || lastText.endsWith("，") ||
            lastText.endsWith(".") || lastText.endsWith("!") ||
            lastText.endsWith("?") || lastText.endsWith(",")
        ) {
            // 如果以逗号结尾但字数很少，不切分
            if (currentWords.size < 5 && (lastText.endsWith("，") || lastText.endsWith(","))) {
                return false
            }
            return true
        }

        return false
    }

    /**
     * 从一组单词构建 SubtitleRecord
     * 时间戳转换为毫秒
     */
    private fun buildSubtitleRecord(
        words: List<WordResult>,
        lectureId: String
    ): SubtitleRecord {
        val text = words.joinToString("") { it.word }
        val startTimeMs = (words.first().startSec * 1000).toLong()
        val endTimeMs = (words.last().endSec * 1000).toLong()

        return SubtitleRecord(
            id = UUID.randomUUID().toString(),
            lectureId = lectureId,
            text = text,
            startTime = startTimeMs,
            endTime = endTimeMs
        )
    }
}