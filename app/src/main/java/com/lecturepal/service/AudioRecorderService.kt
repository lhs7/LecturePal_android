package com.lecturepal.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 音频录制前台服务
 *
 * 使用 AudioRecord + MediaCodec + MediaMuxer 实现高质量 AAC/M4A 录制。
 * 状态机：IDLE → RECORDING ↔ PAUSED → STOPPED / FINISHED
 *
 * 支持：
 * - 后台录音（Foreground Service）
 * - 息屏录音（WakeLock）
 * - 暂停/恢复/停止
 *
 * 文件保存：
 * - 通过 MediaStore.Audio.Media 保存到 Music/LecturePal/
 * - 文件名：LecturePal_audio_timestamp.m4a
 */
class AudioRecorderService : Service() {

    // =========================================================================
    // 状态定义
    // =========================================================================

    enum class State {
        IDLE, RECORDING, PAUSED, STOPPED, FINISHED
    }

    // =========================================================================
    // 常量
    // =========================================================================

    companion object {
        private const val TAG = "LecturePal_AudioRec"

        // 最新一次录制的结果 content URI，ViewModel 通过此字段获取真实 URI
        @Volatile
        var lastRecordingPath: String = ""

        // 录制是否已完成（文件已写入并关闭 MediaStore Pending 状态）
        @Volatile
        var isRecordingReady: Boolean = false

        // Intent Actions
        const val ACTION_START = "com.lecturepal.action.RECORD_START"
        const val ACTION_PAUSE = "com.lecturepal.action.RECORD_PAUSE"
        const val ACTION_RESUME = "com.lecturepal.action.RECORD_RESUME"
        const val ACTION_STOP = "com.lecturepal.action.RECORD_STOP"

        // Extras
        const val EXTRA_LECTURE_ID = "extra_lecture_id"

        // 音频参数
        private const val SAMPLE_RATE = 44100
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val BIT_RATE = 128000
        private const val BUFFER_SIZE = 4096

        // 通知
        private const val CHANNEL_ID = "lecturepal_audio_record"
        private const val NOTIFICATION_ID = 2001

        // WakeLock
        private const val WAKE_LOCK_TAG = "LecturePal::AudioRecordWakeLock"

        /**
         * 启动录音的静态方法
         */
        fun startIntent(
            context: Context,
            lectureId: String
        ): Intent {
            return Intent(context, AudioRecorderService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LECTURE_ID, lectureId)
            }
        }

        /**
         * 暂停录音的静态方法
         */
        fun pauseIntent(context: Context): Intent {
            return Intent(context, AudioRecorderService::class.java).apply {
                action = ACTION_PAUSE
            }
        }

        /**
         * 恢复录音的静态方法
         */
        fun resumeIntent(context: Context): Intent {
            return Intent(context, AudioRecorderService::class.java).apply {
                action = ACTION_RESUME
            }
        }

        /**
         * 停止录音的静态方法
         */
        fun stopIntent(context: Context): Intent {
            return Intent(context, AudioRecorderService::class.java).apply {
                action = ACTION_STOP
            }
        }
    }

    // =========================================================================
    // 状态
    // =========================================================================

    private var currentState = State.IDLE
    private var lectureId: String = ""
    private var mediaStoreUri: Uri? = null
    private var mediaStoreFd: ParcelFileDescriptor? = null

    // 录音时间
    private var startTimeMs: Long = 0L
    private var pauseStartTimeMs: Long = 0L
    private var totalPausedDurationMs: Long = 0L

    // 录音组件
    private var audioRecord: AudioRecord? = null
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var audioTrackIndex = -1
    private var muxerStarted = false

    // 线程控制
    private val isRecording = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val recordingOffsetUs = AtomicLong(0)
    private var encodeThread: Thread? = null

    // WakeLock
    private var wakeLock: PowerManager.WakeLock? = null

    // =========================================================================
    // Service 生命周期
    // =========================================================================

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_PAUSE -> handlePause()
            ACTION_RESUME -> handleResume()
            ACTION_STOP -> handleStop()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    // =========================================================================
    // 动作处理
    // =========================================================================

    private fun handleStart(intent: Intent) {
        if (currentState == State.RECORDING) return

        lectureId = intent.getStringExtra(EXTRA_LECTURE_ID) ?: UUID.randomUUID().toString()

        // 重置完成标记
        isRecordingReady = false

        // 创建 MediaStore 条目
        val displayName = "LecturePal_audio_${System.currentTimeMillis()}.m4a"
        val contentValues = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/LecturePal")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
            put(MediaStore.Audio.Media.TITLE, "LecturePal_${lectureId.take(8)}")
        }

        val uri = contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
        if (uri == null) {
            android.util.Log.e(TAG, "Failed to create MediaStore entry for audio")
            return
        }

        val fd = contentResolver.openFileDescriptor(uri, "w")
        if (fd == null) {
            android.util.Log.e(TAG, "Failed to open file descriptor for audio")
            try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            return
        }

        mediaStoreUri = uri
        mediaStoreFd = fd
        lastRecordingPath = uri.toString()

        android.util.Log.d(TAG, "Audio MediaStore URI: $uri")

        startForeground(NOTIFICATION_ID, createNotification("准备录音..."))
        currentState = State.RECORDING
        startTimeMs = System.currentTimeMillis()
        totalPausedDurationMs = 0L

        isRecording.set(true)
        isPaused.set(false)

        // 在后台线程启动录音
        encodeThread = Thread({ encodeLoop() }, "AudioEncodeThread").apply {
            isDaemon = true
            start()
        }

        updateNotification("录音中")
    }

    private fun handlePause() {
        if (currentState != State.RECORDING) return
        currentState = State.PAUSED
        isPaused.set(true)
        pauseStartTimeMs = System.currentTimeMillis()
        updateNotification("已暂停")
    }

    private fun handleResume() {
        if (currentState != State.PAUSED) return
        currentState = State.RECORDING

        // 计算暂停持续时间
        val pauseDuration = System.currentTimeMillis() - pauseStartTimeMs
        totalPausedDurationMs += pauseDuration

        // 刷新 AudioRecord 缓冲区，丢弃暂停期间积累的旧数据
        audioRecord?.let { record ->
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                val flushBuffer = ByteArray(BUFFER_SIZE)
                var bytesRead: Int
                do {
                    bytesRead = record.read(flushBuffer, 0, flushBuffer.size)
                } while (bytesRead > 0)
            }
        }

        isPaused.set(false)
        updateNotification("录音中")
    }

    private fun handleStop() {
        if (currentState == State.IDLE || currentState == State.STOPPED) return

        currentState = State.STOPPED
        isRecording.set(false)
        isPaused.set(false)

        // 等待编码线程结束
        try {
            encodeThread?.join(3000)
        } catch (_: InterruptedException) {}

        // 计算最终时长
        val endTime = System.currentTimeMillis()
        val totalDuration = endTime - startTimeMs - totalPausedDurationMs

        // 停止前台服务
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()

        android.util.Log.d(TAG, "Recording finished: lecture=$lectureId, duration=${totalDuration}ms, uri=${lastRecordingPath}")
    }

    // =========================================================================
    // 录音编码循环
    // =========================================================================

    private fun encodeLoop() {
        try {
            // 检查麦克风权限
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                android.util.Log.e(TAG, "RECORD_AUDIO permission not granted")
                currentState = State.STOPPED
                return
            }

            // 检查 MediaStore FD
            val fd = mediaStoreFd ?: run {
                android.util.Log.e(TAG, "MediaStore file descriptor not available")
                currentState = State.STOPPED
                return
            }

            // 初始化 AudioRecord
            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            if (minBufferSize == AudioRecord.ERROR_BAD_VALUE) {
                android.util.Log.e(TAG, "AudioRecord ERROR_BAD_VALUE: getMinBufferSize failed for SAMPLE_RATE=$SAMPLE_RATE")
                return
            }
            if (minBufferSize == AudioRecord.ERROR) {
                android.util.Log.e(TAG, "AudioRecord ERROR: getMinBufferSize returned ERROR")
                return
            }

            val record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT,
                minBufferSize * 4   // 更大的缓冲区降低丢帧率
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                android.util.Log.e(TAG, "AudioRecord init failed: state=${record.state}, expected STATE_INITIALIZED")
                record.release()
                return
            }
            audioRecord = record

            // 初始化 MediaCodec (AAC 编码器)
            val mediaFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 1
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, BUFFER_SIZE * 4)
            }

            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            encoder = codec

            // 初始化 MediaMuxer (M4A 容器) — 使用 MediaStore 文件描述符
            val mux = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux

            // 开始录音
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                android.util.Log.e(TAG, "AudioRecord failed to start: recordingState=${record.recordingState}, expected RECORDSTATE_RECORDING")
                return
            }

            val bufferInfo = MediaCodec.BufferInfo()
            val pcmBuffer = ByteArray(BUFFER_SIZE)
            var presentationTimeUs = 0L

            // 主循环
            while (isRecording.get()) {
                // 暂停状态：跳过读取
                if (isPaused.get()) {
                    Thread.sleep(50)
                    continue
                }

                // 读取 PCM 数据
                val bytesRead = try {
                    record.read(pcmBuffer, 0, pcmBuffer.size)
                } catch (e: Exception) {
                    android.util.Log.e(TAG, "AudioRecord read error: ${e.message}")
                    break
                }

                if (bytesRead == AudioRecord.ERROR_INVALID_OPERATION) {
                    android.util.Log.e(TAG, "AudioRecord ERROR_INVALID_OPERATION: read() called in wrong state, state=${record.recordingState}")
                    break
                }
                if (bytesRead == AudioRecord.ERROR_BAD_VALUE) {
                    android.util.Log.e(TAG, "AudioRecord ERROR_BAD_VALUE: invalid buffer parameters")
                    break
                }
                if (bytesRead == AudioRecord.ERROR_DEAD_OBJECT) {
                    android.util.Log.e(TAG, "AudioRecord ERROR_DEAD_OBJECT: AudioRecord instance is dead")
                    break
                }

                if (bytesRead <= 0) continue

                // 编码 PCM → AAC
                try {
                    val inputBufferIndex = codec.dequeueInputBuffer(10000)
                    if (inputBufferIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputBufferIndex)
                        if (inputBuffer != null) {
                            val capacity = inputBuffer.remaining()
                            val bytesToWrite = bytesRead.coerceAtMost(capacity)

                            inputBuffer.clear()
                            inputBuffer.put(pcmBuffer, 0, bytesToWrite)

                            // 计算时间戳：每个 PCM 采样 = 2 字节 (16-bit) / 通道数(1) / 采样率
                            presentationTimeUs += (bytesToWrite * 1000000L) / (SAMPLE_RATE * 2)
                            recordingOffsetUs.set(presentationTimeUs)

                            codec.queueInputBuffer(
                                inputBufferIndex, 0, bytesToWrite,
                                presentationTimeUs, 0
                            )
                        }
                    }
                } catch (_: IllegalStateException) {
                    break
                }

                // 取出编码后的 AAC 数据，写入 Muxer
                drainEncoder(codec, mux, bufferInfo)
            }

            // 通知编码器结束
            try {
                codec.signalEndOfInputStream()
                drainEncoder(codec, mux, bufferInfo)
            } catch (_: IllegalStateException) {}

            currentState = State.FINISHED

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Encode loop error: ${e.message}", e)
            currentState = State.STOPPED
        } finally {
            releaseResources()
        }
    }

    /**
     * 从编码器取出输出数据并写入 Muxer
     */
    private fun drainEncoder(
        codec: MediaCodec,
        mux: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        try {
            var outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10000)

            while (outputIndex >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputIndex)

                // 首次收到数据时，初始化 Muxer 轨道
                if (!muxerStarted) {
                    audioTrackIndex = mux.addTrack(codec.outputFormat)
                    mux.start()
                    muxerStarted = true
                }

                if (bufferInfo.size > 0 && outputBuffer != null) {
                    // 跳过 CODEC_CONFIG 数据（Muxer 会自动处理）
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        codec.releaseOutputBuffer(outputIndex, false)
                        outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
                        continue
                    }

                    mux.writeSampleData(audioTrackIndex, outputBuffer, bufferInfo)
                }

                codec.releaseOutputBuffer(outputIndex, false)
                outputIndex = codec.dequeueOutputBuffer(bufferInfo, 0)
            }
        } catch (e: IllegalStateException) {
            android.util.Log.w(TAG, "Drain encoder error: ${e.message}")
        }
    }

    // =========================================================================
    // 资源管理
    // =========================================================================

    private fun releaseResources() {
        try {
            audioRecord?.apply {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    stop()
                }
                release()
            }
        } catch (_: Exception) {}
        audioRecord = null

        try {
            encoder?.apply {
                stop()
                release()
            }
        } catch (_: Exception) {}
        encoder = null

        try {
            muxer?.apply {
                if (muxerStarted) {
                    stop()
                }
                release()
            }
        } catch (_: Exception) {}
        muxer = null
        muxerStarted = false
        audioTrackIndex = -1

        // 关闭 MediaStore 文件描述符并更新 IS_PENDING = 0
        try {
            mediaStoreFd?.close()
        } catch (_: Exception) {}
        mediaStoreFd = null

        val uri = mediaStoreUri
        if (uri != null) {
            try {
                val updateValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                contentResolver.update(uri, updateValues, null, null)
                android.util.Log.d(TAG, "MediaStore audio finalized: $uri")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Failed to finalize MediaStore audio: ${e.message}")
            }
        }
        mediaStoreUri = null

        // 标记录制完成
        isRecordingReady = true
    }

    private fun cleanup() {
        isRecording.set(false)
        isPaused.set(false)
        releaseResources()
        releaseWakeLock()
    }

    // =========================================================================
    // 通知
    // =========================================================================

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "音频录制",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "录音前台服务通知"
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(text: String): Notification {
        val stopIntent = Intent(this, AudioRecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("讲座录音")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                android.R.drawable.ic_media_pause, "停止",
                stopPendingIntent
            )
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, createNotification(text))
    }

    // =========================================================================
    // WakeLock
    // =========================================================================

    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG
            ).apply {
                acquire()
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to acquire WakeLock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.apply {
                if (isHeld) release()
            }
        } catch (_: Exception) {}
        wakeLock = null
    }

    // =========================================================================
    // 查询接口
    // =========================================================================

    fun getState(): State = currentState
    fun getOutputPath(): String = lastRecordingPath
    fun getLectureId(): String = lectureId

    /**
     * 获取当前录音时长（不含暂停时间）
     */
    fun getElapsedDurationMs(): Long {
        if (startTimeMs == 0L) return 0L
        val base = System.currentTimeMillis() - startTimeMs - totalPausedDurationMs
        return if (isPaused.get()) {
            base - (System.currentTimeMillis() - pauseStartTimeMs)
        } else {
            base
        }
    }

}