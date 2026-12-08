package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import org.vosk.Model
import org.vosk.Recognizer
import com.lecturepal.service.VoskModelAssets
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
        private const val VOSK_TARGET_SAMPLE_RATE = 16000
        private const val VOSK_TARGET_CHANNELS = 1
        private const val PCM_BUFFER_SIZE = 4096
        // 🔴 acceptWaveForm 在连续中文讲话里很少返回 true（Vosk 默认端点检测器
        // 对小模型 + 非安静环境几乎不触发静音断句），只靠它会得到 cueCount=0。
        // 改用 partial 兜底：partial 文本停止变化超过 PARTIAL_STABLE_MS 视为一句
        // 停顿结束，或单段超过 MAX_CUE_MS 强制切段，提交当前 partial 为一条字幕
        // 并重建识别器清空上下文，避免文本无限累积导致后续 cue 重复。
        private const val PARTIAL_STABLE_MS = 1200L
        // 🔴 此前 8000 过长：连续讲话时 partial 每 ~200ms 就变一次，stable 判定
        // 永远不满足，兜底上限又刚好差一口气没触发，整段 12s 讲话只产 1 条 cue。
        // 5000ms + MAX_CUE_CHARS 拆条，得到自然的字幕分段。
        private const val MAX_CUE_MS = 5000L
        // 单条字幕最大字符数。partial 兜底时一句话可能累积 20+ 字，烧录进画面会
        // 超出宽度被裁切；超过此长度按字数比例拆成多条 cue。
        private const val MAX_CUE_CHARS = 16
    }

    // ================================================================
    // 模型加载与验证（统一使用 VoskModelAssets）
    // ================================================================

    private suspend fun ensureModelLoaded(): Boolean {
        return withContext(Dispatchers.IO) {
            if (model != null) {
                return@withContext true
            }

            try {
                val modelDir = VoskModelAssets.ensureModelReady(context)
                val validation = VoskModelAssets.validateModelDir(modelDir)

                if (!validation.ready) {
                    android.util.Log.e(TAG, "VOSK_MODEL_INVALID reason=${validation.errorReason}")
                    return@withContext false
                }

                android.util.Log.d(TAG, "VOSK_MODEL_VALID true")
                model = Model(modelDir.absolutePath)
                android.util.Log.d(TAG, "VOSK_MODEL_LOADED path=${modelDir.absolutePath}")
                true
            } catch (e: Exception) {
                android.util.Log.e(TAG, "SUBTITLE_MODEL_MISSING load_failed: ${e.message}", e)
                false
            }
        }
    }

    // ================================================================
    // 语音识别（AAC → PCM 解码 → Vosk）
    // ================================================================

    suspend fun recognizeAudio(audioPath: String): List<SubtitleResult> {
        return withContext(Dispatchers.IO) {
            val audioFile = File(audioPath)
            android.util.Log.d(TAG, "SUBTITLE_AUDIO_INPUT path=$audioPath size=${if (audioFile.exists()) audioFile.length() else -1}")

            if (!ensureModelLoaded()) {
                android.util.Log.e(TAG, "SUBTITLE_ASR_FAILED reason=MODEL_MISSING")
                // 🔴 不要静默返回 emptyList()——调用方无法区分"模型缺失"与"真的没有语音"，
                // 会把降级场景误报成识别失败。改为抛出可判定的异常。
                throw ModelUnavailableException("Vosk 模型缺失或已损坏")
            }

            val results = mutableListOf<SubtitleResult>()
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null

            try {
                // 1. 打开音频文件，获取音轨信息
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
                    android.util.Log.e(TAG, "SUBTITLE_ASR_FAILED reason=NO_AUDIO_TRACK")
                    return@withContext emptyList()
                }

                val trackFormat = extractor.getTrackFormat(audioTrackIndex)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: "unknown"
                val sourceSampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val sourceChannelCount = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val durationUs = trackFormat.getLong(MediaFormat.KEY_DURATION)
                val totalDurationMs = durationUs / 1000

                android.util.Log.d(TAG, "SUBTITLE_PCM_FORMAT mime=$mime sampleRate=$sourceSampleRate channels=$sourceChannelCount durationMs=$totalDurationMs")
                android.util.Log.d(TAG, "SUBTITLE_ASR_START targetSampleRate=$VOSK_TARGET_SAMPLE_RATE targetChannels=$VOSK_TARGET_CHANNELS")

                // 2. 创建解码器
                codec = MediaCodec.createDecoderByType(mime)
                // 🔴 必须直接用 extractor 的 trackFormat 配置解码器，不能用
                // MediaFormat.createAudioFormat(...) 重建格式。
                // 重建的格式只含 mime/sampleRate/channelCount，丢掉了 csd-0
                // （AudioSpecificConfig）。而 worker 提取出来的是 muxed .m4a —— 裸 AAC
                // 帧、无 ADTS 头，解码器没有 csd-0 就解不出任何 PCM，Vosk 拿到空音频，
                // 表现为“语音没识别到”且不报错（异常被外层 catch 吞成空结果）。
                // trackFormat 由 extractor 从 mp4 容器读出，自带 csd-0/csd-1。
                codec.configure(trackFormat, null, null, 0)
                codec.start()

                extractor.selectTrack(audioTrackIndex)

                // 3. 创建 Vosk Recognizer（固定 16kHz）
                recognizer = Recognizer(model, VOSK_TARGET_SAMPLE_RATE.toFloat())
                recognizer?.setMaxAlternatives(1)
                recognizer?.setWords(true)

                // partial 兜底用到的句段跟踪状态。
                // 🔴 pendingStartMs 用 -1 作"未开始"哨兵，不能用 0——讲话恰好在 t=0
                // 开始时 pendingStartMs=0 会被 `> 0` 判定为"无 pending"，该 cue 永远丢。
                var lastPartialText = ""
                var lastPartialChangeMs = 0L
                var pendingStartMs = -1L

                // 4. 解码循环：AAC → PCM → Vosk
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var totalPcmBytes = 0L
                var cumulativeTimeMs = 0L
                var lastProgressLog = 0L

                while (!outputDone) {
                    // 输入：从 MediaExtractor 读取压缩数据送入解码器
                    if (!inputDone) {
                        val inputBufferIndex = codec.dequeueInputBuffer(10000)
                        if (inputBufferIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputBufferIndex) ?: continue
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inputBufferIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inputBufferIndex, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    // 输出：从解码器读取 PCM 数据
                    val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10000)
                    if (outputBufferIndex >= 0) {
                        val outputBuffer = codec.getOutputBuffer(outputBufferIndex) ?: continue
                        if (bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val pcmData = ByteArray(bufferInfo.size)
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.get(pcmData, 0, bufferInfo.size)

                            // 转换为 Vosk 要求的格式：mono 16-bit PCM 16kHz
                            val voskReadyPcm = convertToVoskFormat(pcmData, sourceSampleRate, sourceChannelCount)
                            totalPcmBytes += voskReadyPcm.size
                            // 时间进度先于识别更新，保证 partial 提交时时间戳与当前 PCM 对齐
                            cumulativeTimeMs = (totalPcmBytes * 1000L) / (VOSK_TARGET_SAMPLE_RATE * VOSK_TARGET_CHANNELS * 2)

                            // 送入 Vosk 识别
                            if (recognizer?.acceptWaveForm(voskReadyPcm, voskReadyPcm.size) == true) {
                                // 端点检测触发的完整句段（连续中文讲话里较少出现，但不能去掉）
                                val result = recognizer?.result
                                result?.let {
                                    val subtitle = parseVoskResult(it, cumulativeTimeMs)
                                    subtitle?.let { sub ->
                                        addSplitCues(results, sub.text, sub.startTimeMs, sub.endTimeMs, sub.confidence)
                                        android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue=${sub.text.take(30)} startMs=${sub.startTimeMs} endMs=${sub.endTimeMs}")
                                    }
                                }
                                // finalize 后识别器内部状态已清空，同步重置 pending
                                lastPartialText = ""
                                pendingStartMs = -1L
                            } else {
                                // partial 兜底：拿当前进行中的文本，按稳定度/超长切段
                                val partialJson = recognizer?.partialResult ?: ""
                                val partialText = parsePartialText(partialJson)
                                // 🔴 只用非空 partial 更新状态。讲话结束/停顿时 Vosk 会把 partial
                                // 重置成空，若照搬 `lastPartialText = partialText` 会把还没提交的
                                // pending 文本清空，收尾 flush 就丢字幕（真机复现：整段讲话最后
                                // partial 归零 → cueCount=0）。空 partial 不覆盖 pending。
                                if (partialText.isNotEmpty() && partialText != lastPartialText) {
                                    lastPartialChangeMs = cumulativeTimeMs
                                    if (lastPartialText.isEmpty() && pendingStartMs < 0L) {
                                        pendingStartMs = cumulativeTimeMs
                                    }
                                    lastPartialText = partialText
                                }
                                android.util.Log.v(TAG, "Vosk partial: $partialJson")

                                val stable = partialText.isNotEmpty() &&
                                    (cumulativeTimeMs - lastPartialChangeMs) >= PARTIAL_STABLE_MS
                                val tooLong = partialText.isNotEmpty() && pendingStartMs >= 0L &&
                                    (cumulativeTimeMs - pendingStartMs) >= MAX_CUE_MS
                                if (stable || tooLong) {
                                    addSplitCues(results, partialText, pendingStartMs, cumulativeTimeMs, 0.9f)
                                    android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue(partial)=${partialText.take(30)} startMs=$pendingStartMs endMs=$cumulativeTimeMs")
                                    // 重建识别器清空已提交文本，避免下一段重复累积
                                    try { recognizer?.close() } catch (_: Exception) {}
                                    recognizer = Recognizer(model, VOSK_TARGET_SAMPLE_RATE.toFloat())
                                    recognizer?.setMaxAlternatives(1)
                                    recognizer?.setWords(true)
                                    lastPartialText = ""
                                    pendingStartMs = -1L
                                }
                            }

                            if (cumulativeTimeMs - lastProgressLog > 10000) {
                                android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS timeMs=$cumulativeTimeMs cues=${results.size}")
                                lastProgressLog = cumulativeTimeMs
                            }
                        }
                        codec.releaseOutputBuffer(outputBufferIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                // 5. 获取最终结果 + pending partial 兜底
                val finalResult = recognizer?.finalResult
                finalResult?.let {
                    val subtitle = parseVoskResult(it, cumulativeTimeMs)
                    subtitle?.let { sub ->
                        addSplitCues(results, sub.text, sub.startTimeMs, sub.endTimeMs, sub.confidence)
                        android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue=final: ${sub.text.take(30)}")
                    }
                }
                // 若 finalResult 没产出（连续讲话末尾常为空），但还有未提交的 pending partial，
                // 不能丢——把它作为最后一条字幕落库。
                if (lastPartialText.isNotEmpty() && pendingStartMs >= 0L) {
                    addSplitCues(results, lastPartialText, pendingStartMs, cumulativeTimeMs, 0.9f)
                    android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue(pending)=${lastPartialText.take(30)} startMs=$pendingStartMs endMs=$cumulativeTimeMs")
                    lastPartialText = ""
                    pendingStartMs = -1L
                }

                android.util.Log.d(TAG, "SUBTITLE_ASR_SUCCESS cueCount=${results.size} totalPcmBytes=$totalPcmBytes")
                results

            } catch (e: Exception) {
                android.util.Log.e(TAG, "SUBTITLE_ASR_FAILED reason=EXCEPTION: ${e.message}", e)
                results
            } finally {
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                try { extractor?.release() } catch (_: Exception) {}
                try { recognizer?.close() } catch (_: Exception) {}
                recognizer = null
            }
        }
    }

    /**
     * 将原始 PCM 数据转换为 Vosk 要求的格式（mono, 16-bit, 16kHz）
     *
     * 源格式可能是：
     *   - AAC 解码后的 PCM（各种采样率/声道）
     *   - 需要做：立体声→单声道 + 重采样到 16kHz
     */
    private fun convertToVoskFormat(pcmData: ByteArray, sourceSampleRate: Int, sourceChannelCount: Int): ByteArray {
        // 1. 立体声 → 单声道
        val monoData = if (sourceChannelCount > 1) {
            convertStereoToMono(pcmData)
        } else {
            pcmData
        }

        // 2. 重采样到 16kHz（Vosk 固定要求）
        return if (sourceSampleRate != VOSK_TARGET_SAMPLE_RATE) {
            resampleTo16kHz(monoData, sourceSampleRate)
        } else {
            monoData
        }
    }

    /**
     * 立体声 → 单声道（16-bit PCM）
     * 每个采样点：取左右声道平均值
     */
    private fun convertStereoToMono(stereoData: ByteArray): ByteArray {
        val sampleCount = stereoData.size / 4  // 每个采样 2 声道 × 2 字节
        val monoData = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val left = ((stereoData[i * 4 + 1].toInt() shl 8) or (stereoData[i * 4].toInt() and 0xFF)).toShort()
            val right = ((stereoData[i * 4 + 3].toInt() shl 8) or (stereoData[i * 4 + 2].toInt() and 0xFF)).toShort()
            val mono = ((left.toInt() + right.toInt()) / 2).toShort()
            monoData[i * 2] = (mono.toInt() and 0xFF).toByte()
            monoData[i * 2 + 1] = (mono.toInt() shr 8 and 0xFF).toByte()
        }
        return monoData
    }

    /**
     * 重采样到 16kHz
     * 使用线性插值降采样
     */
    private fun resampleTo16kHz(pcmData: ByteArray, sourceSampleRate: Int): ByteArray {
        if (sourceSampleRate <= 0) return pcmData
        val ratio = VOSK_TARGET_SAMPLE_RATE.toDouble() / sourceSampleRate.toDouble()
        if (ratio >= 1.0) return pcmData  // 不需要降采样

        val sourceSampleCount = pcmData.size / 2
        val targetSampleCount = (sourceSampleCount * ratio).toInt()
        val targetData = ByteArray(targetSampleCount * 2)

        for (i in 0 until targetSampleCount) {
            val srcIndex = (i / ratio).toInt().coerceIn(0, sourceSampleCount - 1)
            val sample = ((pcmData[srcIndex * 2 + 1].toInt() shl 8) or (pcmData[srcIndex * 2].toInt() and 0xFF)).toShort()
            targetData[i * 2] = (sample.toInt() and 0xFF).toByte()
            targetData[i * 2 + 1] = (sample.toInt() shr 8 and 0xFF).toByte()
        }
        return targetData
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

    /**
     * 把一条可能过长的字幕按 [MAX_CUE_CHARS] 拆成多条，时间按字数比例分配。
     *
     * 背景：partial 兜底提交的文本常常是连续讲话累积的一长串（20~30 字），
     * 直接烧进画面会超出画面宽度被裁切。按字数切分后每条都能完整显示。
     */
    private fun addSplitCues(
        out: MutableList<SubtitleResult>,
        text: String,
        startTimeMs: Long,
        endTimeMs: Long,
        confidence: Float
    ) {
        if (text.isEmpty()) return
        if (endTimeMs <= startTimeMs) {
            out.add(SubtitleResult(text, startTimeMs, startTimeMs.coerceAtLeast(0L), confidence))
            return
        }
        if (text.length <= MAX_CUE_CHARS) {
            out.add(SubtitleResult(text, startTimeMs, endTimeMs, confidence))
            return
        }
        val chunks = text.chunked(MAX_CUE_CHARS)
        val totalChars = text.length.toFloat()
        val span = endTimeMs - startTimeMs
        var cursor = startTimeMs
        chunks.forEachIndexed { index, chunk ->
            val isLast = index == chunks.lastIndex
            val chunkEnd = if (isLast) {
                endTimeMs
            } else {
                (cursor + (span * (chunk.length / totalChars)).toLong()).coerceAtLeast(cursor + 1L)
            }
            out.add(SubtitleResult(chunk, cursor, chunkEnd, confidence))
            cursor = chunkEnd
        }
    }

    private fun parseVoskResult(result: String, currentTimeMs: Long): SubtitleResult? {
        return try {
            val json = org.json.JSONObject(result)
            val rawText = json.optString("text", "").trim()
            if (rawText.isEmpty()) return null
            // Vosk small-cn 中文输出每个字/词之间带空格（"他 的 方差"），
            // 中文字幕不应有字间空格，清理成 "他的方差"。
            val text = cleanChineseText(rawText)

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

    /**
     * 解析 Vosk partialResult JSON（形如 {"partial":"..."}），提取进行中的文本。
     * 用于 acceptWaveForm 不触发端点时的兜底落字幕。
     */
    private fun parsePartialText(partialJson: String): String {
        return try {
            val raw = org.json.JSONObject(partialJson).optString("partial", "").trim()
            cleanChineseText(raw)
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * 清理 Vosk small-cn 中文输出的字间空格。
     *
     * Vosk 中文模型以空格分隔每个词/字输出（如 "他 的 方差 等"），
     * 但中文字幕不应有字间空格。此函数去掉中文词之间的空格，
     * 保留数字/英文内部的空格（如 "3.14" 不会被拆）。
     *
     * 策略：去掉所有空格——中文不需要空格分词，而 Vosk 中文模型
     * 输出的空格仅是词边界标记，不是语义空格。数字小数点不会被影响
     * （Vosk 输出 "3.14" 是一个 token，不含空格）。
     */
    private fun cleanChineseText(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val c = text[i]
            if (c == ' ' || c == '\t') {
                // 只丢弃与中文相邻的空格；两侧都是英文/数字时保留（如 "GPT 4"）。
                val prev = sb.lastOrNull()
                val next = text.getOrNull(i + 1)
                if ((prev != null && isCjk(prev)) || (next != null && isCjk(next))) continue
            }
            sb.append(c)
        }
        return sb.toString().trim()
    }

    private fun isCjk(c: Char): Boolean =
        c in '一'..'鿿' || c in '㐀'..'䶿' ||
            c in '　'..'〿' || c in '＀'..'￯'

    fun release() {
        recognizer?.close()
        recognizer = null
        model?.close()
        model = null
    }

    fun isModelAvailable(): Boolean {
        return model != null
    }

    data class SubtitleResult(
        val text: String,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val confidence: Float
    )

    /**
     * Vosk 模型不可用（缺失 / 损坏 / 加载失败）。
     *
     * 区别于 [java.lang.IllegalStateException] 的普通 ASR 失败：模型缺失属于
     * 可预期的降级场景，调用方应把它标为 UNAVAILABLE 而不是 FAILED。
     */
    class ModelUnavailableException(reason: String) :
        IllegalStateException("VOSK_MODEL_UNAVAILABLE: $reason")
}