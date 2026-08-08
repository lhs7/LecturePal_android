package com.lecturepal.app.data.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.lecturepal.app.core.BaseForegroundService
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.data.local.AudioRecordDataSource
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class RecordForegroundService : BaseForegroundService() {

    @Inject
    lateinit var audioRecordDataSource: AudioRecordDataSource

    private val coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private lateinit var wakeLock: PowerManager.WakeLock
    private var currentLectureId = ""
    private var recordingDurationMs = 0L

    companion object {
        const val EXTRA_LECTURE_ID = "lecture_id"
        const val ACTION_STOP_RECORDING = "stop_recording"
        const val ACTION_CAPTURE_IMAGE = "capture_image"
    }

    override fun getNotificationId(): Int = NOTIFICATION_ID_RECORD
    override fun getNotificationChannelId(): String = CHANNEL_ID_RECORD
    override fun getChannelName(): String = "讲座录制"
    override fun getChannelDescription(): String = "讲座录制前台服务，确保后台持续录音"

    override fun onCreate() {
        super.onCreate()
        LogTrack.d("RecordForegroundService created")

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "LecturePal::RecordingWakeLock"
        ).apply {
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        intent?.let {
            when (it.action) {
                ACTION_STOP_RECORDING -> stopRecording()
                ACTION_CAPTURE_IMAGE -> captureImage()
                else -> {
                    val lectureId = it.getStringExtra(EXTRA_LECTURE_ID)
                    if (lectureId != null) {
                        startRecording(lectureId)
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun startRecording(lectureId: String) {
        currentLectureId = lectureId
        LogTrack.d("Starting recording for lecture: $lectureId", lectureId, "RECORD_START")

        coroutineScope.launch {
            try {
                audioRecordDataSource.startRecording(lectureId)
                updateRecordingDuration()
            } catch (e: Exception) {
                LogTrack.e("Failed to start recording", e, lectureId, "RECORD_START_ERROR")
                stopSelf()
            }
        }
    }

    private fun stopRecording() {
        LogTrack.d("Stopping recording", currentLectureId, "RECORD_STOP")

        coroutineScope.launch {
            try {
                audioRecordDataSource.stopRecording()
            } catch (e: Exception) {
                LogTrack.e("Failed to stop recording", e, currentLectureId, "RECORD_STOP_ERROR")
            } finally {
                stopSelf()
            }
        }
    }

    private fun captureImage() {
        LogTrack.d("Volume key capture triggered", currentLectureId, "CAPTURE_VOLUME_KEY")
        audioRecordDataSource.addTimestampAnchor(null)
    }

    private fun updateRecordingDuration() {
        android.os.Handler(android.os.Looper.getMainLooper()).post(object : Runnable {
            override fun run() {
                if (audioRecordDataSource.isRecording()) {
                    recordingDurationMs = audioRecordDataSource.getCurrentRecordingOffsetUs() / 1000
                    updateNotification(createNotification())
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(this, 1000)
                }
            }
        })
    }

    override fun createNotification(): Notification {
        val durationStr = formatDuration(recordingDurationMs)
        return buildNotification(
            title = "讲座录制中",
            content = "时长: $durationStr",
            channelId = CHANNEL_ID_RECORD
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        LogTrack.d("RecordForegroundService destroyed", currentLectureId, "RECORD_DESTROY")

        try {
            if (this::wakeLock.isInitialized) {
                wakeLock.release()
            }
            coroutineScope.launch {
                audioRecordDataSource.stopRecording()
            }
        } catch (e: Exception) {
            LogTrack.e("Error during cleanup", e)
        }
    }

    private fun formatDuration(durationMs: Long): String {
        val seconds = (durationMs / 1000).toInt()
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60

        return if (hours > 0) {
            String.format("%02d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format("%02d:%02d", minutes, secs)
        }
    }
}