package com.lecturepal.app.domain.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 新讲座的默认标题。
 *
 * 标题必须能区分场次：固定写成「未命名讲座」时，录几场之后首页是一列完全相同的行，
 * 只能靠缩略图和时长辨认。默认标题取带日期时间的形式，用户改名后照常覆盖。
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
