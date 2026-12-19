package com.lecturepal.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 默认标题的行为测试（2026-12-19 加）。
 *
 * 锁住两件事：默认标题必须带日期时间（否则首页一列「未命名讲座」无法区分），
 * 且格式用的是应用统一的中文日期写法（`12月18日 15:00`，与详情页元信息一致）。
 */
class DefaultLectureTitleTest {

    @Test
    fun `默认标题带日期和时间`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val startMs = LocalDateTime.of(2026, 12, 18, 15, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

        assertEquals("12月18日 15:00 的讲座", DefaultLectureTitle.of(startMs, zone))
    }

    @Test
    fun `个位数月份和小时不补零`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val startMs = LocalDateTime.of(2026, 3, 5, 9, 7)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

        assertEquals("3月5日 09:07 的讲座", DefaultLectureTitle.of(startMs, zone))
    }
}
