package com.lecturepal.app.data.local

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * AudioRecord 数据源
 *
 * 生命周期状态机：IDLE → INITIALIZING → RECORDING → STOPPING → IDLE
 * 注意：RELEASED 状态已消除，stopRecording 完成后自动恢复到 IDLE，
 * 确保下一次 startRecording 可以重新创建 AudioRecord 对象。
 * 所有操作通过单一 Mutex 串行化，禁止多线程同时操作 AudioRecord。
 *
 * 停止流程：
 *   STOP_REQUEST → 停止 read loop → 等待 encodeJob 完全退出 →
 *   停止 AudioRecord → 释放 AudioRecord → 停止/释放 Codec/Muxer → 清空引用 → 恢复 IDLE
 */
@RequiresApi(Build.VERSION_CODES.Q)
class AudioRecordDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    enum class AudioState {
        IDLE,
        INITIALIZING,
        RECORDING,
        STOPPING
        // RELEASED 已移除 — stopRecording 完成后自动恢复 IDLE，支持跨 Session 重建
    }

    private var audioRecord: AudioRecord? = null
    private var audioCodec: MediaCodec? = null
    private var mediaMuxer: MediaMuxer? = null
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private val isRecording = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private var recordingOffsetUs = AtomicLong(0)
    private var currentLectureId = ""
    private var audioFilePath = ""
    private val lifecycleMutex = Mutex()
    private var encodeJob: Job? = null
    private var audioState = AudioState.IDLE
    private val encodeScope = CoroutineScope(
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "AudioEncodeThread").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )

    companion object {
        private const val TAG = "LecturePal_Audio"
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BIT_RATE = 128000
        private const val BUFFER_SIZE = 4096
    }

    fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun getState(): AudioState = audioState

    suspend fun startRecording(lectureId: String): String {
        return lifecycleMutex.withLock {
            if (audioState == AudioState.RECORDING) {
                return audioFilePath
            }
            if (audioState != AudioState.IDLE) {
                throw IllegalStateException("Cannot start: audio state is $audioState")
            }

            if (!hasAudioPermission()) {
                throw SecurityException("麦克风权限未授予")
            }

            audioState = AudioState.INITIALIZING
            currentLectureId = lectureId
            audioFilePath = scopedStorageDataSource.createAudioFile(lectureId)

            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT
            )
            if (minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
                audioState = AudioState.IDLE
                throw Exception("无法获取音频缓冲区大小")
            }

            try {
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT,
                    minBufferSize * 2
                )

                if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                    audioRecord?.release()
                    audioRecord = null
                    audioState = AudioState.IDLE
                    throw Exception("AudioRecord 初始化失败")
                }

                val mediaFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1
                ).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }

                audioCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }

                mediaMuxer = MediaMuxer(audioFilePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

                isRecording.set(true)
                isPaused.set(false)
                recordingOffsetUs.set(0)

                audioRecord?.startRecording()
                if (audioRecord?.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw Exception("AudioRecord 启动录制失败")
                }

                audioState = AudioState.RECORDING
                encodeJob = encodeScope.launch { encodeAudio() }
                audioFilePath
            } catch (e: Exception) {
                // 🔴 资源创建中途失败必须把已分配的东西收掉并复位到 IDLE。
                // 此前 AudioRecord / MediaCodec / MediaMuxer 三处创建都没有 try/catch：
                // 一旦 MediaMuxer 创建失败（磁盘满、路径异常），异常冒到上层，
                // 而 audioState 永远停在 INITIALIZING → 之后每次 startRecording 都在
                // "Cannot start: audio state is INITIALIZING" 处被拒，直到杀进程。
                android.util.Log.e(TAG, "AUDIO_START_FAILED_RESET: ${e.message}", e)
                try { stopRecordingInternal() } catch (_: Exception) { }
                audioState = AudioState.IDLE
                throw e
            }
        }
    }

    /**
     * 停止录制
     *
     * 流程：STOPPING → 等待 encodeJob → 释放资源 → RELEASED
     */
    suspend fun stopRecording(): String {
        return lifecycleMutex.withLock {
            stopRecordingInternal()
            audioFilePath
        }
    }

    /**
     * 内部停止方法（必须在 lifecycleMutex.withLock 内调用）
     *
     * 严格顺序：
     *   1. 设置 STOPPING 状态，停止 read loop
     *   2. 等待 encodeJob 完全退出（cancelAndJoin），确保音频写入完成
     *   3. 停止 AudioRecord
     *   4. 释放 AudioRecord
     *   5. 停止/释放 Codec + Muxer → flush 音频数据
     *   6. 清空引用
     */
    private suspend fun stopRecordingInternal() {
        if (audioState == AudioState.IDLE) return

        audioState = AudioState.STOPPING
        android.util.Log.d(TAG, "AUDIO_STOPPING")

        // 1. 停止 read loop
        isRecording.set(false)

        // 2. 等待 encodeJob 完全退出 — 确保 encodeAudio 的 drain 完成后才释放资源
        encodeJob?.cancel()
        encodeJob?.join()
        encodeJob = null
        android.util.Log.d(TAG, "AUDIO_ENCODE_DRAIN_COMPLETE")

        // 3. 停止 AudioRecord（必须在 release 之前）
        audioRecord?.apply {
            try {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    stop()
                    android.util.Log.d(TAG, "AUDIO_STOPPED")
                }
            } catch (e: Exception) {
                android.util.Log.e(TAG, "AUDIO_STOP_ERROR: ${e.message}", e)
            }
        }

        // 4. 释放 AudioRecord
        audioRecord?.apply {
            try {
                release()
                android.util.Log.d(TAG, "AUDIO_RELEASED")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "AUDIO_RELEASE_ERROR: ${e.message}", e)
            }
        }
        audioRecord = null

        // 5. 停止/释放 Codec — 先 stop 再 release，确保 flush 完成
        audioCodec?.apply {
            try {
                stop()
                android.util.Log.d(TAG, "AUDIO_CODEC_STOPPED")
            } catch (e: Exception) { }
            try {
                release()
                android.util.Log.d(TAG, "AUDIO_CODEC_RELEASED")
            } catch (e: Exception) { }
        }
        audioCodec = null

        // 6. 停止/释放 Muxer
        mediaMuxer?.apply {
            try {
                if (muxerStarted) {
                    stop()
                    android.util.Log.d(TAG, "AUDIO_MUXER_STOPPED")
                }
            } catch (e: Exception) { }
            try {
                release()
                android.util.Log.d(TAG, "AUDIO_MUXER_RELEASED")
            } catch (e: Exception) { }
        }
        mediaMuxer = null
        muxerStarted = false
        audioTrackIndex = -1

        isPaused.set(false)
        // 恢复到 IDLE，确保下一次 startRecording 可以重新创建 AudioRecord
        audioState = AudioState.IDLE
        android.util.Log.d(TAG, "AUDIO_RESET_TO_IDLE")
    }

    private suspend fun encodeAudio() {
        try {
            val codec = audioCodec ?: return
            val record = audioRecord ?: return
            val muxer = mediaMuxer ?: return

            val bufferInfo = MediaCodec.BufferInfo()
            val inputFormat = codec.inputFormat
            val bufferSize = inputFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                .coerceAtMost(BUFFER_SIZE)
            val pcmBuffer = ByteArray(bufferSize)
            var presentationTimeUs = 0L

            while (isRecording.get() && currentCoroutineContext().isActive) {
                if (isPaused.get()) {
                    Thread.sleep(100)
                    continue
                }

                val bytesRead = try {
                    record.read(pcmBuffer, 0, pcmBuffer.size)
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "AUDIO_READ_ERROR: ${e.message}")
                    break
                }

                if (bytesRead == AudioRecord.ERROR_INVALID_OPERATION || bytesRead == AudioRecord.ERROR_DEAD_OBJECT) {
                    android.util.Log.w(TAG, "AUDIO_READ_DEAD_OBJECT")
                    break
                }

                if (bytesRead > 0) {
                    try {
                        // 分段入队，直到本次读出的 PCM 全部交给编码器。
                        // 🔴 dequeueInputBuffer 超时返回 <0 时绝不能跳过——已读出的
                        // PCM 静默丢弃会造成音频空洞（此前即如此）。超时说明编码器
                        // 输入缓冲耗尽，先排空输出腾位置再重试；限重试防编码器卡死。
                        var offset = 0
                        var retries = 0
                        while (offset < bytesRead && retries < 200) {
                            val inputBufferIndex = codec.dequeueInputBuffer(10000)
                            if (inputBufferIndex < 0) {
                                retries++
                                drainEncoderOutput(codec, muxer, bufferInfo)
                                continue
                            }
                            retries = 0
                            val inputBuffer = codec.getInputBuffer(inputBufferIndex) ?: continue
                            val chunkSize = (bytesRead - offset).coerceAtMost(inputBuffer.remaining())
                            inputBuffer.clear()
                            inputBuffer.put(pcmBuffer, offset, chunkSize)
                            presentationTimeUs += (chunkSize * 1000000L) / (SAMPLE_RATE * 2)
                            recordingOffsetUs.set(presentationTimeUs)
                            codec.queueInputBuffer(inputBufferIndex, 0, chunkSize, presentationTimeUs, 0)
                            offset += chunkSize
                        }
                    } catch (e: IllegalStateException) {
                        break
                    }
                }

                drainEncoderOutput(codec, muxer, bufferInfo)
            }

            // Drain 残余输出。
            // 🔴 ByteBuffer 输入的编码器必须用「空输入缓冲 + BUFFER_FLAG_END_OF_STREAM」
            // 标记流结束；signalEndOfInputStream() 只对 Surface 输入合法，用在这里必抛
            // IllegalStateException 并被静默吞掉 → drain 从未执行，录音末尾残留在
            // 编码器里的 AAC 帧丢失（结尾被截）。勿回退。
            try {
                val eosIndex = codec.dequeueInputBuffer(10000)
                val eosQueued = eosIndex >= 0
                if (eosQueued) {
                    codec.queueInputBuffer(eosIndex, 0, 0, presentationTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
                var tryAgainCount = 0
                while (true) {
                    val outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 30000)
                    if (outputBufferIndex >= 0) {
                        val outputBuffer = codec.getOutputBuffer(outputBufferIndex)
                        val isConfig = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (bufferInfo.size > 0 && outputBuffer != null && !isConfig) {
                            if (!muxerStarted) {
                                audioTrackIndex = muxer.addTrack(codec.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                            muxer.writeSampleData(audioTrackIndex, outputBuffer, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outputBufferIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    } else if (outputBufferIndex == MediaCodec.INFO_TRY_AGAIN_LATER) {
                        // EOS 未入队 → 残余输出已排空，立即退出；
                        // EOS 已入队 → 编码器收尾可能要几百 ms，30ms（注意超时单位是 µs）
                        // 无输出不算完，限重试约 2s 防编码器卡死。
                        if (!eosQueued || ++tryAgainCount > 66) break
                    }
                    // INFO_OUTPUT_FORMAT_CHANGED 等：继续轮询
                }
            } catch (e: IllegalStateException) { }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AUDIO_ENCODE_ERROR: ${e.message}", e)
        }
    }

    /**
     * 排空编码器当前可用的输出并写入 Muxer（不阻塞到 EOS）。
     * 供录制主循环与输入缓冲耗尽时的腾位重试共用。
     */
    private fun drainEncoderOutput(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        try {
            var outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 10000)
            while (outputBufferIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputBufferIndex)
                if (!muxerStarted) {
                    audioTrackIndex = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
                if (bufferInfo.size > 0 && outputBuffer != null) {
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        codec.releaseOutputBuffer(outputBufferIndex, false)
                        outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
                        continue
                    }
                    muxer.writeSampleData(audioTrackIndex, outputBuffer, bufferInfo)
                }
                codec.releaseOutputBuffer(outputBufferIndex, false)
                outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            }
        } catch (e: IllegalStateException) {
            // 编码器已停止/出错：吞掉，由下一轮 dequeueInputBuffer 的异常或外层 break 收尾
            android.util.Log.w(TAG, "AUDIO_DRAIN_CODEC_ERROR: ${e.message}")
        }
    }

    suspend fun pauseRecording() {
        lifecycleMutex.withLock { isPaused.set(true) }
    }

    suspend fun resumeRecording() {
        lifecycleMutex.withLock { isPaused.set(false) }
    }

    fun isRecording(): Boolean = isRecording.get()

    fun getCurrentRecordingOffsetUs(): Long = recordingOffsetUs.get()

    fun addTimestampAnchor(imagePath: String?): String = UUID.randomUUID().toString()
}