package com.lecturepal.app.domain.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 新讲座的默认标题（2026-12-19 加）。
 *
 * 此前固定写「未命名讲座」，录几场之后首页就是一列一模一样的行，只能靠缩略图
 * 和时长猜哪场是哪场（用户反馈「都一样很难区分」）。改成带日期时间的默认标题，
 * 不填标题也能一眼分开；用户点铅笔改名后照常覆盖。
 *
 * 纯函数 + 可注入时区，便于单测（`DefaultLectureTitleTest`）。
 */
object DefaultLectureTitle {

    private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 HH:mm")

    /**
     * @param startTimeMs 讲座开始时刻（毫秒时间戳），默认取当前时间
     * @param zone 时区，默认设备时区
     */
    fun of(
        startTimeMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String = "${Instant.ofEpochMilli(startTimeMs).atZone(zone).format(FORMAT)} 的讲座"
}
