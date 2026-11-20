package com.lecturepal.app.data.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import com.lecturepal.app.core.BaseForegroundService
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.data.manager.LectureSessionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 录制前台服务
 *
 * 主要职责：
 * 1. 保持进程存活（锁屏/切后台时录音不中断）
 * 2. 显示通知栏状态
 * 3. 持有 WakeLock 防止 CPU 休眠
 *
 * 实际录制逻辑由 LectureSessionManager 统一管理。
 */
@AndroidEntryPoint
class RecordForegroundService : BaseForegroundService() {

    @Inject
    lateinit var lectureSessionManager: LectureSessionManager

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
                ACTION_STOP_RECORDING -> stopService()
                ACTION_CAPTURE_IMAGE -> captureImage()
                else -> {
                    val lectureId = it.getStringExtra(EXTRA_LECTURE_ID)
                    if (lectureId != null) {
                        currentLectureId = lectureId
                        LogTrack.d("Foreground service active for lecture: $lectureId", lectureId, "FOREGROUND_ACTIVE")
                        updateRecordingDuration()
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun stopService() {
        LogTrack.d("Stopping foreground service", currentLectureId, "FOREGROUND_STOP")
        stopSelf()
    }

    private fun captureImage() {
        LogTrack.d("Volume key capture triggered", currentLectureId, "CAPTURE_VOLUME_KEY")
        coroutineScope.launch {
            if (currentLectureId.isNotEmpty()) {
                lectureSessionManager.capturePptImage(currentLectureId)
            }
        }
    }

    private fun updateRecordingDuration() {
        android.os.Handler(android.os.Looper.getMainLooper()).post(object : Runnable {
            override fun run() {
                if (lectureSessionManager.isRecording()) {
                    recordingDurationMs = lectureSessionManager.getCurrentRecordingOffsetUs() / 1000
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
        LogTrack.d("RecordForegroundService destroyed", currentLectureId, "FOREGROUND_DESTROY")

        try {
            if (this::wakeLock.isInitialized) {
                wakeLock.release()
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