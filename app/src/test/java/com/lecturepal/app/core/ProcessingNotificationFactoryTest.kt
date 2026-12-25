package com.lecturepal.app.core

import android.content.Context
import io.mockk.mockk
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁定处理进度通知的通知 ID 规则：多个讲座并行处理时不得互相覆盖，
 * 也不得与录制(1001)/合成(1002)的通知撞车。
 */
class ProcessingNotificationFactoryTest {

    private val factory = ProcessingNotificationFactory(mockk<Context>(relaxed = true))

    @Test
    fun `同一任务的通知 ID 稳定`() {
        val workId = UUID.randomUUID()
        assertEquals(factory.notificationIdFor(workId), factory.notificationIdFor(workId))
    }

    @Test
    fun `不同任务的通知 ID 不冲突`() {
        val workIds = List(100) { UUID.randomUUID() }
        val ids = workIds.map(factory::notificationIdFor)
        assertEquals("通知 ID 必须两两不同", ids.size, ids.toSet().size)
        assertNotEquals(ids.first(), ids.last())
    }

    @Test
    fun `通知 ID 不与录制和合成重叠`() {
        repeat(100) {
            val id = factory.notificationIdFor(UUID.randomUUID())
            assertTrue(
                "通知 ID 必须不小于 ${ProcessingNotificationFactory.NOTIFICATION_ID_BASE}，" +
                    "避免覆盖录制/合成的通知，实际: $id",
                id >= ProcessingNotificationFactory.NOTIFICATION_ID_BASE
            )
        }
    }
}
