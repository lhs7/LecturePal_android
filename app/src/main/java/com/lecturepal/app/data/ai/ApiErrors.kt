package com.lecturepal.app.data.ai

/**
 * 把 HTTP 错误翻译成「用户能照着做」的中文提示（2026-12-20 加）。
 *
 * 🔴 起因：用户重填商汤 Key 时多打了一个空格，界面上只显示「API error: 401」，
 * 排查只能翻 logcat 才看到商汤回的 `{"error":{"code":16,"message":"Forbidden"}}`。
 * 错误提示本身要写明「查什么」——HTTP 状态码对用户没有意义，401 可能是 Key 错、
 * Key 与平台不匹配、或多了空格，三种原因都要在提示里点出来。
 *
 * 四个调用点共用：`OpenAiCompatibleProvider`（OpenAI / 商汤）、`ClaudeAiProvider`、
 * `GeminiAiProvider`、`OpenAiAgentLlmClient`。新增厂商时别再各写一份。
 *
 * 响应体只用正则抠 `message` 字段，**不引 org.json**：android.jar 里的 org.json 在
 * JVM 单测中是空壳（调用即 "Stub!"），为了测这一个函数去加测试依赖不值得；
 * 正则对四家厂商的报错格式（`error.message` / 顶层 `message` / 顶层 `msg`）都够用。
 */
internal fun apiErrorMessage(provider: String, code: Int, serverBody: String): String {
    val hint = when (code) {
        400 -> "请求被拒绝，通常是模型名不被支持或参数格式不对"
        401 -> "API Key 无效、已停用，或 Key 与 Base URL 不属于同一平台"
        403 -> "当前 Key 没有访问该模型的权限，或账号未开通"
        404 -> "接口地址不存在，请检查 Base URL（一般以 /v1 结尾）和模型名"
        408 -> "请求超时，请检查网络后重试"
        429 -> "请求过于频繁或额度已用完，请稍后重试"
        in 500..599 -> "服务端暂时不可用，请稍后重试"
        else -> "请求未被接受"
    }
    val detail = serverMessage(serverBody)
    return buildString {
        append(provider).append(hint).append("（HTTP ").append(code).append('）')
        if (detail.isNotEmpty()) append("。服务端返回：").append(detail)
    }
}

/** 各家报错格式不同，但都至少有一个 `message` / `msg` 字段；没有就退回原文截断。 */
private val MESSAGE_FIELD = Regex("\"(?:message|msg)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")

private fun serverMessage(body: String): String {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return ""
    val raw = MESSAGE_FIELD.find(trimmed)?.groupValues?.get(1) ?: trimmed
    return raw.replace("\\\"", "\"").replace("\\n", " ").trim().take(80)
}
