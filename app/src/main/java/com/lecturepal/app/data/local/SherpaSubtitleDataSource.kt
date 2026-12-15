package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream
import com.lecturepal.service.SherpaModelAssets
import com.lecturepal.service.SherpaModelManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * Sherpa-ONNX 离线字幕数据源（迁移自 VoskSubtitleDataSource）
 *
 * 引擎：k2-fsa/sherpa-onnx（基于 next-gen Kaldi + onnxruntime），离线、全本地。
 * 模型：sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20（中英双语 Zipformer
 * transducer，int8 encoder/joiner + fp32 decoder，~95MB）。
 *
 * 相比旧 Vosk 实现的关键变化：
 *  1. acceptWaveform 接收 FloatArray（归一化浮点），不再是 16-bit PCM ByteArray，
 *     因此 PCM 解码后需先 /32768 转浮点。
 *  2. Sherpa 自带端点检测（enableEndpoint + isEndpoint + reset），能可靠地按停顿
 *     切句。旧 Vosk 的端点检测对连续中文几乎不触发，只能靠 PARTIAL_STABLE_MS /
 *     MAX_CUE_MS 兜底 hack（那是真机上"整段只出 1 条字幕"的根源）。本实现用
 *     isEndpoint 落一条完整 cue 并 reset，彻底去掉该 hack，切句更自然。
 *  3. 结果直接来自 result.tokens + result.timestamps（每 token 起始时间，秒），
 *     不需要解析 Vosk 的 JSON。
 *  4. 模型直接从 AssetManager 加载（newFromAsset），无需复制到 filesDir——
 *     旧 Vosk 的 Model() 需要真实目录路径，Sherpa 不需要。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class SherpaSubtitleDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sherpaModelManager: SherpaModelManager
) {

    private val TAG = "LecturePal_Sherpa"
    private var recognizer: OnlineRecognizer? = null

    companion object {
        private const val SHERPA_TARGET_SAMPLE_RATE = 16000
        private const val SHERPA_TARGET_CHANNELS = 1
        private const val PCM_BUFFER_SIZE = 4096
        // 端点切句后，给最后一条 cue 补一点尾部时长（token 只有起始时间，无结束时间）
        private const val ENDING_PADDING_MS = 600L
        // 单条字幕最大字符数。与旧 Vosk 实现一致：烧录进画面会超出宽度被裁切，
        // 超过此长度按字数比例拆成多条 cue。
        private const val MAX_CUE_CHARS = 16
    }

    // ================================================================
    // 模型加载与验证（统一使用 SherpaModelAssets / SherpaModelManager）
    // ================================================================

    private suspend fun ensureModelLoaded(): Boolean {
        return withContext(Dispatchers.IO) {
            if (recognizer != null) {
                return@withContext true
            }

            try {
                val validation = SherpaModelAssets.validateModelDir(context)

                if (!validation.ready) {
                    android.util.Log.e(TAG, "SHERPA_MODEL_INVALID reason=${validation.errorReason}")
                    return@withContext false
                }

                android.util.Log.d(TAG, "SHERPA_MODEL_VALID true")
                recognizer = sherpaModelManager.getRecognizer()
                android.util.Log.d(TAG, "SHERPA_MODEL_LOADED dir=${SherpaModelAssets.MODEL_ASSET_DIR}")
                true
            } catch (e: Exception) {
                android.util.Log.e(TAG, "SUBTITLE_MODEL_MISSING load_failed: ${e.message}", e)
                false
            }
        }
    }

    // ================================================================
    // 语音识别（AAC → PCM 解码 → 16kHz 单声道 → Float → Sherpa）
    // ================================================================

    suspend fun recognizeAudio(audioPath: String): List<SubtitleResult> {
        return withContext(Dispatchers.IO) {
            val audioFile = File(audioPath)
            android.util.Log.d(TAG, "SUBTITLE_AUDIO_INPUT path=$audioPath size=${if (audioFile.exists()) audioFile.length() else -1}")

            if (!ensureModelLoaded()) {
                android.util.Log.e(TAG, "SUBTITLE_ASR_FAILED reason=MODEL_MISSING")
                // 不要静默返回 emptyList()——调用方无法区分"模型缺失"与"真的没有语音"，
                // 会把降级场景误报成识别失败。改为抛出可判定的异常（与旧 Vosk 一致）。
                throw ModelUnavailableException("Sherpa 模型缺失或已损坏")
            }

            val results = mutableListOf<SubtitleResult>()
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            var stream: OnlineStream? = null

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
                android.util.Log.d(TAG, "SUBTITLE_ASR_START targetSampleRate=$SHERPA_TARGET_SAMPLE_RATE targetChannels=$SHERPA_TARGET_CHANNELS")

                // 2. 创建解码器
                codec = MediaCodec.createDecoderByType(mime)
                // 必须直接用 extractor 的 trackFormat 配置解码器，不能用
                // MediaFormat.createAudioFormat(...) 重建格式。重建的格式只含
                // mime/sampleRate/channelCount，丢掉 csd-0（AudioSpecificConfig）。
                // 裸 AAC 帧无 ADTS 头，解码器没有 csd-0 就解不出任何 PCM。
                codec.configure(trackFormat, null, null, 0)
                codec.start()

                extractor.selectTrack(audioTrackIndex)

                // 3. 创建 Sherpa 流（一次流对应一段连续语音，端点检测后 reset 复用）
                val rec = recognizer ?: throw IllegalStateException("Sherpa recognizer not loaded")
                val activeStream = rec.createStream()
                stream = activeStream

                // 4. 解码循环：AAC → PCM(16kHz mono) → Float → Sherpa
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var totalPcmBytes = 0L
                var cumulativeTimeMs = 0L
                var lastProgressLog = 0L
                // 🔴 result.timestamps 是**相对当前 stream** 的时间（每次 reset 归零），
                // 不是相对整段音频。此前直接拿它当绝对时间写进 SRT，于是每段都从
                // 0.1~0.4s 开始、彼此重叠 —— 真机字幕全挤在开头，和音频完全对不上。
                // sherpa 官方示例也只做 segment 编号、不管绝对时间（见
                // k2-fsa/sherpa-onnx c-api-examples/streaming-zipformer-c-api.c）。
                // 这里自己累计：每 reset 一次，就把「当前已解码的音频时长」记为下一段起点。
                var segmentStartMs = 0L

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

                            // 转换为 Sherpa 要求的格式：mono 16-bit PCM 16kHz
                            val sherpaReadyPcm = convertToPcm16k(pcmData, sourceSampleRate, sourceChannelCount)
                            totalPcmBytes += sherpaReadyPcm.size
                            cumulativeTimeMs = (totalPcmBytes * 1000L) / (SHERPA_TARGET_SAMPLE_RATE * SHERPA_TARGET_CHANNELS * 2)

                            // 送入 Sherpa：16-bit PCM → 归一化 Float
                            val floatSamples = pcmBytesToFloat(sherpaReadyPcm)
                            activeStream.acceptWaveform(floatSamples, SHERPA_TARGET_SAMPLE_RATE)

                            // 排空解码器就绪的帧
                            while (rec.isReady(activeStream)) {
                                rec.decode(activeStream)
                            }

                            // 端点检测：一段语音结束（停顿足够久）→ 提交一条完整 cue 并 reset
                            if (rec.isEndpoint(activeStream)) {
                                val result = rec.getResult(activeStream)
                                if (result.text.isNotBlank()) {
                                    emitCue(results, result.text, result.timestamps, cumulativeTimeMs, segmentStartMs)
                                    android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue=${result.text.take(30)}")
                                }
                                rec.reset(activeStream)
                                // reset 后 timestamps 从 0 重新计，记录下一段的绝对起点
                                segmentStartMs = cumulativeTimeMs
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

                // 5. 收尾：通知输入结束，排空剩余帧，提交最后一条 cue
                activeStream.inputFinished()
                while (rec.isReady(activeStream)) {
                    rec.decode(activeStream)
                }
                val finalResult = rec.getResult(activeStream)
                if (finalResult.text.isNotBlank()) {
                    emitCue(results, finalResult.text, finalResult.timestamps, cumulativeTimeMs, segmentStartMs)
                    android.util.Log.d(TAG, "SUBTITLE_ASR_PROGRESS cue=final: ${finalResult.text.take(30)}")
                }

                android.util.Log.d(TAG, "SUBTITLE_ASR_SUCCESS cueCount=${results.size} totalPcmBytes=$totalPcmBytes")
                results

            } catch (e: Exception) {
                android.util.Log.e(TAG, "SUBTITLE_ASR_FAILED reason=EXCEPTION: ${e.message}", e)
                results
            } finally {
                try { stream?.release() } catch (_: Exception) {}
                try { codec?.stop() } catch (_: Exception) {}
                try { codec?.release() } catch (_: Exception) {}
                try { extractor?.release() } catch (_: Exception) {}
                stream = null
            }
        }
    }

    /**
     * 把一条可能是过长的字幕按 [MAX_CUE_CHARS] 拆成多条，时间按字数比例分配。
     * （与旧 Vosk 实现一致：partial 兜底提交的文本常是一长串连续讲话，直接烧进
     * 画面会超出宽度被裁切。Sherpa 端点切句已把单条控制在较短，此处仅兜底。）
     */
    private fun emitCue(
        out: MutableList<SubtitleResult>,
        text: String,
        timestamps: FloatArray,
        currentTimeMs: Long,
        segmentStartMs: Long
    ) {
        val cleaned = cleanChineseText(text)
        if (cleaned.isEmpty()) return

        // timestamps 相对本段起点 → 加上 segmentStartMs 得到整段音频里的绝对时间。
        // 少了这一步，每段字幕都会落在音频开头并互相重叠（真机已复现）。
        val startMs = if (timestamps.isNotEmpty()) {
            (segmentStartMs + (timestamps.first() * 1000).toLong()).coerceAtLeast(0L)
        } else {
            segmentStartMs.coerceAtLeast(0L)
        }
        val endMs = if (timestamps.isNotEmpty()) {
            (segmentStartMs + (timestamps.last() * 1000).toLong() + ENDING_PADDING_MS)
                .coerceAtMost(currentTimeMs.coerceAtLeast(startMs))
                .coerceAtLeast(startMs)
        } else {
            currentTimeMs.coerceAtLeast(startMs)
        }
        addSplitCues(out, cleaned, startMs, endMs, 0.9f)
    }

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

    /**
     * 将原始 PCM 数据转换为 Sherpa 要求的格式（mono, 16-bit, 16kHz）
     * 源格式可能是：AAC 解码后的 PCM（各种采样率/声道）。
     */
    private fun convertToPcm16k(pcmData: ByteArray, sourceSampleRate: Int, sourceChannelCount: Int): ByteArray {
        // 1. 立体声 → 单声道
        val monoData = if (sourceChannelCount > 1) {
            convertStereoToMono(pcmData)
        } else {
            pcmData
        }

        // 2. 重采样到 16kHz（Sherpa 固定要求）
        return if (sourceSampleRate != SHERPA_TARGET_SAMPLE_RATE) {
            resampleTo16kHz(monoData, sourceSampleRate)
        } else {
            monoData
        }
    }

    /**
     * 立体声 → 单声道（16-bit PCM）：每个采样点取左右声道平均值
     */
    private fun convertStereoToMono(stereoData: ByteArray): ByteArray {
        val sampleCount = stereoData.size / 4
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
     * 重采样到 16kHz（线性插值，升降采样都支持）。
     *
     * 🔴 此前源采样率 <16kHz 时（ratio ≥ 1.0）原样返回 → 按错误采样率喂模型，
     * 识别必乱码（#26）。录制管线固定 44.1kHz，上采样路径是外部音频的兜底。
     */
    private fun resampleTo16kHz(pcmData: ByteArray, sourceSampleRate: Int): ByteArray {
        if (sourceSampleRate <= 0 || pcmData.size < 4) return pcmData
        if (sourceSampleRate == SHERPA_TARGET_SAMPLE_RATE) return pcmData

        val ratio = SHERPA_TARGET_SAMPLE_RATE.toDouble() / sourceSampleRate.toDouble()
        val sourceSampleCount = pcmData.size / 2
        val targetSampleCount = (sourceSampleCount * ratio).toInt()
        val targetData = ByteArray(targetSampleCount * 2)

        fun sampleAt(i: Int): Int =
            ((pcmData[i * 2 + 1].toInt() shl 8) or (pcmData[i * 2].toInt() and 0xFF)).toShort().toInt()

        for (i in 0 until targetSampleCount) {
            val pos = i / ratio
            val idx = pos.toInt().coerceIn(0, sourceSampleCount - 1)
            val next = (idx + 1).coerceAtMost(sourceSampleCount - 1)
            val frac = pos - idx
            val sample = (sampleAt(idx) * (1.0 - frac) + sampleAt(next) * frac).toInt().toShort()
            targetData[i * 2] = (sample.toInt() and 0xFF).toByte()
            targetData[i * 2 + 1] = (sample.toInt() shr 8 and 0xFF).toByte()
        }
        return targetData
    }

    /**
     * 16-bit 小端 PCM → 归一化 FloatArray（Sherpa acceptWaveform 要求）
     * 每个采样 short / 32768.0f，映射到 [-1, 1]。
     */
    private fun pcmBytesToFloat(pcm: ByteArray): FloatArray {
        val sampleCount = pcm.size / 2
        val floats = FloatArray(sampleCount)
        for (i in 0 until sampleCount) {
            val lo = pcm[i * 2].toInt() and 0xFF
            val hi = pcm[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toInt()
            floats[i] = sample / 32768.0f
        }
        return floats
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
     * 清理中文词间空格。Sherpa bilingual 模型输出英文词间有空格、中文词间无空格，
     * 但部分输出仍会带字间空格（如 "他 的 方差"），中文字幕不应有字间空格。
     * 策略：丢弃与中文相邻的空格，两侧都是英文/数字时保留（如 "GPT 4"）。
     */
    private fun cleanChineseText(text: String): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            val c = text[i]
            if (c == ' ' || c == '\t') {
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

    // 🔴 不提供 release()：recognizer 是 SherpaModelManager 持有的单例（有意常驻
    // 缓存，省去每次转写重载 ~95MB 模型）。此前这里的 release() 会释放那个单例，
    // 是双重所有权地雷（#26），已删除。生命周期由 SherpaModelManager 统一管理。

    fun isModelAvailable(): Boolean {
        return recognizer != null || SherpaModelAssets.validateModelDir(context).ready
    }

    data class SubtitleResult(
        val text: String,
        val startTimeMs: Long,
        val endTimeMs: Long,
        val confidence: Float
    )

    /**
     * Sherpa 模型不可用（缺失 / 损坏 / 加载失败）。
     * 区别于普通 ASR 失败：模型缺失属于可预期的降级场景，调用方应把它标为
     * UNAVAILABLE 而不是 FAILED（与旧 Vosk 实现一致的契约）。
     */
    class ModelUnavailableException(reason: String) :
        IllegalStateException("SHERPA_MODEL_UNAVAILABLE: $reason")
}
