package com.lecturepal.app.data.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HTTP 错误提示的行为测试（2026-12-20 加）。
 *
 * 锁住三件事：状态码要翻译成用户能动手排查的说明、服务端的原话要带出来、
 * 空响应体不能拼出「服务端返回：」这样的半句话。
 * 起因：用户重填 Key 时多打一个空格，界面只显示「API error: 401」，
 * 排查只能靠 logcat。
 */
class ApiErrorMessageTest {

    @Test
    fun `401 要提示 Key 与平台不匹配`() {
        val message = apiErrorMessage(
            provider = "商汤日日新",
            code = 401,
            serverBody = """{"error":{"code":16,"message":"Forbidden"}}"""
        )
        assertTrue(message.contains("API Key 无效"))
        assertTrue(message.contains("Base URL"))
        assertTrue(message.contains("HTTP 401"))
        assertTrue(message.contains("Forbidden"))
    }

    @Test
    fun `404 要提示检查地址和模型名`() {
        val message = apiErrorMessage("OpenAI", 404, """{"error":{"message":"model not found"}}""")
        assertTrue(message.contains("Base URL"))
        assertTrue(message.contains("model not found"))
    }

    @Test
    fun `429 要提示额度或频率`() {
        val message = apiErrorMessage("Claude", 429, "")
        assertTrue(message.contains("额度"))
        assertFalse(message.contains("服务端返回"))
    }

    @Test
    fun `5xx 要提示稍后重试`() {
        assertTrue(apiErrorMessage("Gemini", 503, "").contains("服务端暂时不可用"))
    }

    @Test
    fun `未知状态码不丢状态码本身`() {
        val message = apiErrorMessage("商汤日日新", 418, "teapot")
        assertTrue(message.contains("HTTP 418"))
        assertTrue(message.contains("teapot"))
    }

    @Test
    fun `非 JSON 的错误体按原文截断`() {
        val longBody = "x".repeat(200)
        val message = apiErrorMessage("OpenAI", 400, longBody)
        assertTrue(message.contains("服务端返回：${"x".repeat(80)}"))
    }

    // ---- 网络层异常（2026-12-22 加） ----

    @Test
    fun `解析不到域名要提示检查网络而不是报英文原文`() {
        val message = networkErrorMessage(java.net.UnknownHostException("token.sensenova.cn"))
        assertNotNull(message)
        assertTrue(message!!.contains("网络不可用"))
        assertTrue(message.contains("token.sensenova.cn"))
        assertTrue(message.contains("Wi-Fi"))
    }

    @Test
    fun `超时与连接失败各有中文提示`() {
        assertTrue(networkErrorMessage(java.net.SocketTimeoutException())!!.contains("请求超时"))
        assertTrue(
            networkErrorMessage(java.net.ConnectException("Connection refused"))!!.contains("连不上服务器")
        )
    }

    @Test
    fun `认不出的异常返回 null 交给上层保留原文`() {
        assertNull(networkErrorMessage(IllegalStateException("别的错误")))
    }
}
