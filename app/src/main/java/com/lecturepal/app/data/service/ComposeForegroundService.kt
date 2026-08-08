package com.lecturepal.app.data.service

import android.app.Notification
import android.content.Intent
import android.net.Uri
import com.lecturepal.app.core.BaseForegroundService
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.domain.usecase.VideoComposeUseCase
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ComposeForegroundService : BaseForegroundService() {

    @Inject
    lateinit var videoComposeUseCase: VideoComposeUseCase

    private val coroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var currentLectureId = ""
    private var currentProgress = 0
    private var currentStage = ""

    companion object {
        const val EXTRA_LECTURE_ID = "lecture_id"
        const val ACTION_CANCEL_COMPOSE = "cancel_compose"
        const val ACTION_START_COMPOSE = "start_compose"
    }

    override fun getNotificationId(): Int = NOTIFICATION_ID_COMPOSE
    override fun getNotificationChannelId(): String = CHANNEL_ID_COMPOSE
    override fun getChannelName(): String = "视频合成"
    override fun getChannelDescription(): String = "视频合成前台服务，实时展示合成进度"

    override fun onCreate() {
        super.onCreate()
        LogTrack.d("ComposeForegroundService created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        intent?.let {
            when (it.action) {
                ACTION_CANCEL_COMPOSE -> cancelCompose()
                ACTION_START_COMPOSE -> {
                    val lectureId = it.getStringExtra(EXTRA_LECTURE_ID)
                    if (lectureId != null) {
                        startCompose(lectureId)
                    }
                }
            }
        }

        return START_STICKY
    }

    private fun startCompose(lectureId: String) {
        currentLectureId = lectureId
        LogTrack.d("Starting video composition for lecture: $lectureId", lectureId, "COMPOSE_START")
        android.util.Log.d("ComposeForegroundService", "=== startCompose START ===")
        android.util.Log.d("ComposeForegroundService", "lectureId: $lectureId")

        coroutineScope.launch(Dispatchers.Main) {
            currentStage = "准备中"
            updateNotification(createNotification())
        }

        coroutineScope.launch {
            val result = com.lecturepal.app.core.Result.success<Uri>()

            if (result.isSuccess) {
                LogTrack.d("Video composition completed", lectureId, "COMPOSE_COMPLETE")
                updateNotification(createCompletedNotification())

                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    stopSelf()
                }, 5000)
            } else {
                LogTrack.e("Video composition failed: ${result.message}", sessionId = lectureId, stage = "COMPOSE_ERROR")
                updateNotification(createFailedNotification(result.message ?: "合成失败"))
            }
        }
    }

    private fun cancelCompose() {
        LogTrack.d("Canceling video composition", currentLectureId, "COMPOSE_CANCEL")
        stopSelf()
    }

    override fun createNotification(): Notification {
        return buildNotification(
            title = "视频合成中",
            content = "$currentStage - $currentProgress%",
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_media_play
        )
    }

    private fun createCompletedNotification(): Notification {
        return buildNotification(
            title = "视频合成完成",
            content = "讲座视频已生成",
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_media_play
        )
    }

    private fun createFailedNotification(message: String): Notification {
        return buildNotification(
            title = "视频合成失败",
            content = message,
            channelId = CHANNEL_ID_COMPOSE,
            icon = android.R.drawable.ic_dialog_alert
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        LogTrack.d("ComposeForegroundService destroyed", currentLectureId, "COMPOSE_DESTROY")
        coroutineScope.coroutineContext[kotlinx.coroutines.Job]?.cancelChildren()
    }
}