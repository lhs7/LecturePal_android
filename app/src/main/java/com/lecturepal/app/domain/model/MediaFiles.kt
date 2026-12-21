package com.lecturepal.app.domain.model

import java.io.File

/**
 * 「库里记了路径」与「磁盘上真有这个文件」是两件事。
 *
 * 2026-12-21 真机证据：2026-12-20 那次恢复只带回了 DB 行 + 抓拍图 + 字幕，
 * 6 场里 5 场的 `audioPath` / `videoPath` 全指向已经不存在的文件，状态卡却写
 * 「音频 已生成」、首页写「已合成」——用户点进去才发现没东西可播。
 *
 * 判据只此一处：详情页（`PlaybackViewModel`）、首页列表（`HomeViewModel`）
 * 都调它，别再各自写一遍 `File(path).exists()`——两处口径一旦分叉，
 * 就会出现「首页说已合成、详情页说视频丢失」。
 */
fun isMediaFileMissing(path: String?): Boolean {
    // 空路径返回 false：那是「从没录到 / 从没合成」，与「有过但丢了」是两回事，
    // 界面要分开表达（缺 vs 丢失）。
    if (path.isNullOrBlank()) return false
    val file = File(path)
    // 0 字节也算丢：录制中断、恢复只建了空壳文件时，File.exists() 为 true 但播不了。
    return !file.exists() || file.length() == 0L
}
