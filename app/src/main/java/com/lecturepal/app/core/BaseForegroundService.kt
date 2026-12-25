package com.lecturepal.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

abstract class BaseForegroundService : Service() {

    companion object {
        const val CHANNEL_ID_RECORD = "lecturepal_record"
        const val CHANNEL_ID_COMPOSE = "lecturepal_compose"
        const val CHANNEL_ID_PROCESSING = "lecturepal_processing"
        const val NOTIFICATION_ID_RECORD = 1001
        const val NOTIFICATION_ID_COMPOSE = 1002
    }

    abstract fun getNotificationId(): Int
    abstract fun getNotificationChannelId(): String
    abstract fun createNotification(): Notification

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(getNotificationId(), createNotification())
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    protected fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                getNotificationChannelId(),
                getChannelName(),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getChannelDescription()
                setShowBadge(false)
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    protected fun updateNotification(notification: Notification) {
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(getNotificationId(), notification)
    }

    protected fun buildNotification(
        title: String,
        content: String,
        channelId: String,
        icon: Int = android.R.drawable.ic_media_play
    ): Notification {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(icon)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    abstract fun getChannelName(): String
    abstract fun getChannelDescription(): String
}