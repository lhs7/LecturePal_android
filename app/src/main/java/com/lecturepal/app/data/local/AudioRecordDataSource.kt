package com.lecturepal.app.data.local

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import android.content.pm.PackageManager
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class AudioRecordDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private var audioRecord: AudioRecord? = null
    private var audioCodec: MediaCodec? = null
    private var mediaMuxer: MediaMuxer? = null
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private var isRecording = AtomicBoolean(false)
    private var isPaused = AtomicBoolean(false)
    private var recordingOffsetUs = AtomicLong(0)
    private var currentLectureId = ""
    private var audioFilePath = ""
    private val mutex = Mutex()
    private var encodeJob: Job? = null
    private val encodeScope = CoroutineScope(
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "AudioEncodeThread").apply { isDaemon = true }
        }.asCoroutineDispatcher()
    )

    companion object {
        private const val TAG = "LecturePal_DEBUG"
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

    suspend fun startRecording(lectureId: String): String {
        return mutex.withLock {
            if (isRecording.get()) {
                return audioFilePath
            }

            if (!hasAudioPermission()) {
                throw SecurityException("麦克风权限未授予")
            }

            currentLectureId = lectureId
            audioFilePath = scopedStorageDataSource.createAudioFile(lectureId)

            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT
            )

            if (minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
                throw Exception("无法获取音频缓冲区大小")
            }

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                CHANNEL_CONFIG,
                AUDIO_FORMAT,
                minBufferSize * 2
            )

            if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord?.release()
                audioRecord = null
                throw Exception("AudioRecord 初始化失败，状态: ${audioRecord?.state}")
            }

            val mediaFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                SAMPLE_RATE,
                1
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
                throw Exception("AudioRecord 启动录制失败")
            }

            encodeJob = encodeScope.launch {
                encodeAudio()
            }

            audioFilePath
        }
    }

    private fun stopRecordingInternal() {
        // 取消编码协程，防止资源释放后 encodeAudio() 还在运行
        encodeJob?.cancel()
        encodeJob = null

        audioRecord?.apply {
            try {
                stop()
            } catch (e: Exception) {
            }
            release()
        }
        audioRecord = null

        audioCodec?.apply {
            try {
                stop()
            } catch (e: Exception) {
            }
            release()
        }
        audioCodec = null

        mediaMuxer?.apply {
            try {
                if (muxerStarted) {
                    stop()
                }
            } catch (e: Exception) {
            }
            try {
                release()
            } catch (e: Exception) {
            }
        }
        mediaMuxer = null
        muxerStarted = false
        audioTrackIndex = -1

        isRecording.set(false)
        isPaused.set(false)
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
                    break
                }

                if (bytesRead == AudioRecord.ERROR_INVALID_OPERATION || bytesRead == AudioRecord.ERROR_DEAD_OBJECT) {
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

                                codec.queueInputBuffer(
                                    inputBufferIndex,
                                    0,
                                    bytesToPut,
                                    presentationTimeUs,
                                    0
                                )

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

                                            codec.queueInputBuffer(
                                                nextBufferIndex,
                                                0,
                                                chunkSize,
                                                presentationTimeUs,
                                                0
                                            )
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
            } catch (e: IllegalStateException) {
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "encodeAudio error: ${e.message}", e)
        }
    }

    suspend fun stopRecording(): String {
        return mutex.withLock {
            stopRecordingInternal()
            audioFilePath
        }
    }

    suspend fun pauseRecording() {
        mutex.withLock {
            isPaused.set(true)
        }
    }

    suspend fun resumeRecording() {
        mutex.withLock {
            isPaused.set(false)
        }
    }

    fun isRecording(): Boolean {
        return isRecording.get()
    }

    fun getCurrentRecordingOffsetUs(): Long {
        return recordingOffsetUs.get()
    }

    fun addTimestampAnchor(imagePath: String?): String {
        return UUID.randomUUID().toString()
    }
}