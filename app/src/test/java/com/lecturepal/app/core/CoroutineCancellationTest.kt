package com.lecturepal.app.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定 [rethrowIfCancellation]：取消必须原样抛出，业务异常照常返回。 */
class CoroutineCancellationTest {

    @Test
    fun cancellationException_isRethrown() {
        val original = CancellationException("scope cancelled")
        val thrown = try {
            original.rethrowIfCancellation()
            null
        } catch (e: CancellationException) {
            e
        }
        assertTrue("取消异常必须原样抛出", thrown === original)
    }

    @Test
    fun timeoutCancellation_isAlsoCancellation() {
        // TimeoutCancellationException 是 CancellationException 的子类：调用方想把它
        // 当业务结果，必须自己先 catch，否则会被当成取消抛给上层。
        // 构造器是 internal，只能通过 withTimeout 真实触发一次。
        val thrown = try {
            runBlocking {
                try {
                    withTimeout(1) { delay(10_000) }
                } catch (e: TimeoutCancellationException) {
                    e.rethrowIfCancellation()
                }
            }
            null
        } catch (e: CancellationException) {
            e
        }
        assertTrue(
            "超时也属于取消，必须被原样抛出，实际: $thrown",
            thrown is TimeoutCancellationException
        )
    }

    @Test
    fun businessException_isNotRethrown() {
        val e = IOException("disk full")
        e.rethrowIfCancellation()
        assertEquals("disk full", e.message)
    }
}
