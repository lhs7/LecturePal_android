package com.lecturepal.app.data.local

/**
 * 转义 SQLite `LIKE` 的通配符，配合查询里的 `ESCAPE '\'` 使用。
 *
 * 不转义时：搜「50%」等于 `LIKE '%50%%'`（命中全库），搜「a_b」里的 `_`
 * 会匹配任意单字符。转义责任统一放在实现层，调用方直接传用户原始输入。
 */
internal fun escapeLike(raw: String): String = raw
    .replace("\\", "\\\\")
    .replace("%", "\\%")
    .replace("_", "\\_")
