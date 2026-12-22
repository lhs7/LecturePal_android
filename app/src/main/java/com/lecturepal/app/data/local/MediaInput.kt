package com.lecturepal.app.data.local

import android.net.Uri

/**
 * 合成管线的输入素材。
 *
 * 只有图片一种：成片永远是「PPT 抓拍图 + 录音」的幻灯片视频，摄像头原片不参与
 * 合成。旧实现还留着一个从未被构造过的 `VideoClip` 变体，它让 `when` 多出两条
 * 不可达分支（且都在骗读者「支持拼接视频」），已删除。
 */
sealed class MediaInput {
    data class Image(val uri: Uri, val durationUs: Long) : MediaInput()
}
