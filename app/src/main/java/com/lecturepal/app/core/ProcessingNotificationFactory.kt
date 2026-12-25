package com.lecturepal.app.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 讲座后台处理的前台通知。
 *
 * 单独成类而不是写在 Worker 内部：JVM 单测没有可用的 NotificationCompat 运行时，
 * 通知构建必须可替换，否则取消语义的测试只能绕开前台提升这一步。
 */
@Singleton
class ProcessingNotificationFactory @Inject constructor(
    @ApplicationContext private val context: Context
) {

    /**
     * 建立处理进度通知渠道。
     *
     * 渠道重复创建是幂等的，因此每次构建通知前调用即可，不依赖启动期预热。
     */
    fun ensureChannel() {
        val channel = NotificationChannel(
            BaseForegroundService.CHANNEL_ID_PROCESSING,
            "后台处理",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "讲座语音识别、字幕生成与 AI 分析的后台进度"
            setShowBadge(false)
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.createNotificationChannel(channel)
    }

    /**
     * 按任务实例生成通知 ID。
     *
     * 多个讲座可能同时处理，通知 ID 必须随任务实例变化，否则后一个会覆盖前一个；
     * 同一次处理内 ID 必须稳定，进度更新才会更新同一条通知而不是堆一列。
     */
    fun notificationIdFor(workId: UUID): Int =
        NOTIFICATION_ID_BASE + (workId.hashCode() and 0x0FFF_FFFF)

    /**
     * 构建处理进度通知。
     *
     * @param lectureTitle 讲座标题，为空时只显示阶段文案
     * @param stageText 当前阶段，如「语音识别中…」
     */
    fun build(lectureTitle: String, stageText: String): Notification {
        ensureChannel()
        val content = if (lectureTitle.isBlank()) stageText else "《$lectureTitle》$stageText"
        return NotificationCompat.Builder(context, BaseForegroundService.CHANNEL_ID_PROCESSING)
            .setContentTitle("讲忆 · 正在处理讲座")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        /** 与录制(1001)/合成(1002)的通知 ID 拉开区间，避免覆盖它们的通知 */
        const val NOTIFICATION_ID_BASE = 2000
    }
}
