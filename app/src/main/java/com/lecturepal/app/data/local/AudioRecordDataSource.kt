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
                stopRecordingInternal()
                audioState = AudioState.IDLE
                throw Exception("AudioRecord 启动录制失败")
            }

            audioState = AudioState.RECORDING
            encodeJob = encodeScope.launch { encodeAudio() }
            audioFilePath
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
                        val inputBufferIndex = codec.dequeueInputBuffer(10000)
                        if (inputBufferIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputBufferIndex)
                            if (inputBuffer != null) {
                                val availableCapacity = inputBuffer.remaining()
                                val bytesToPut = bytesRead.coerceAtMost(availableCapacity)
                                inputBuffer.clear()
                                inputBuffer.put(pcmBuffer, 0, bytesToPut)
                                presentationTimeUs += (bytesToPut * 1000000L) / (SAMPLE_RATE * 2)
                                recordingOffsetUs.set(presentationTimeUs)
                                codec.queueInputBuffer(inputBufferIndex, 0, bytesToPut, presentationTimeUs, 0)

                                if (bytesRead > bytesToPut) {
                                    for (offset in bytesToPut until bytesRead step availableCapacity) {
                                        val remaining = bytesRead - offset
                                        val chunkSize = remaining.coerceAtMost(availableCapacity)
                                        val nextBufferIndex = codec.dequeueInputBuffer(10000)
                                        if (nextBufferIndex >= 0) {
                                            val nextBuffer = codec.getInputBuffer(nextBufferIndex)
                                            nextBuffer?.clear()
                                            nextBuffer?.put(pcmBuffer, offset, chunkSize)
                                            presentationTimeUs += (chunkSize * 1000000L) / (SAMPLE_RATE * 2)
                                            recordingOffsetUs.set(presentationTimeUs)
                                            codec.queueInputBuffer(nextBufferIndex, 0, chunkSize, presentationTimeUs, 0)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: IllegalStateException) {
                        break
                    }
                }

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
                    break
                }
            }

            // Drain remaining output
            try {
                codec.signalEndOfInputStream()
                var outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 30000)
                while (outputBufferIndex >= 0) {
                    val outputBuffer = codec.getOutputBuffer(outputBufferIndex)
                    if (!muxerStarted) {
                        audioTrackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    if (bufferInfo.size > 0 && outputBuffer != null) {
                        muxer.writeSampleData(audioTrackIndex, outputBuffer, bufferInfo)
                    }
                    codec.releaseOutputBuffer(outputBufferIndex, false)
                    outputBufferIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
                }
            } catch (e: IllegalStateException) { }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AUDIO_ENCODE_ERROR: ${e.message}", e)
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