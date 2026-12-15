package com.lecturepal.app.data.local

import android.text.SpannableString
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import com.lecturepal.app.domain.model.Subtitle

/**
 * 把整场讲座的字幕烧录进视频画面的文本叠加层。
 *
 * 基于 Media3 的 [TextOverlay]：Transformer 在处理每一帧时会回调
 * [getText] / [getOverlaySettings]，传入该帧的 presentationTimeUs（微秒）。
 * 本类据此查到当前应显示的字幕条目并返回。
 *
 * ⚠️ 时间轴前提：本叠加层只能挂在**单个** [androidx.media3.transformer.EditedMediaItem]
 * 上使用（即对一个已经合成好的整段视频做二次烧录）。原因是 Media3 的
 * `EditedMediaItemSequence` 会把序列里每个 item 的效果时间戳按**该 item 本地
 * 从 0 起算**传给叠加层（见 SequenceAssetLoader.queueInputTexture 的实现），
 * 而不是整段视频的全局时间——挂在多图序列上会让字幕时间错位。因此合成流程是：
 *   Pass 1：图片+音频 → slideshow.mp4（无字幕）
 *   Pass 2：slideshow.mp4 + 本叠加层 → final.mp4（单 item，时间轴即全局）
 *
 * ⚠️ TextOverlay.getBitmap 对空文本会生成 0×0 Bitmap 并抛异常，因此无活跃字幕时
 * 必须返回一个空格 " "（保证 measureText > 0），并把 alphaScale 置 0 让它彻底不可见。
 *
 * @param cues 已按 startUs 升序排列、且文本非空、endUs > startUs 的字幕条目
 */
@UnstableApi
class SubtitleOverlay private constructor(
    private val cues: List<Cue>
) : TextOverlay() {

    /** 一条字幕：起止时间（微秒，全局视频时间轴）+ 文本。 */
    data class Cue(val startUs: Long, val endUs: Long, val text: String)

    private val blank = SpannableString(" ")

    /**
     * 二分查找 [startUs, endUs) 包含 [presentationTimeUs] 的条目。
     *
     * 帧按时间单调推进，但 TextOverlay 不保证按序回调（seek / 重排时可能回跳），
     * 因此用二分而非游标，保证任意顺序的调用都正确。O(log n) 每帧。
     */
    private fun activeCue(presentationTimeUs: Long): Cue? {
        if (cues.isEmpty()) return null
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startUs <= presentationTimeUs) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return null
        val c = cues[idx]
        return if (presentationTimeUs < c.endUs) c else null
    }

    override fun getText(presentationTimeUs: Long): SpannableString {
        val cue = activeCue(presentationTimeUs)
        // 不能返回空串 —— getBitmap 会生成 0×0 Bitmap 崩溃。用空格占位。
        return if (cue != null) SpannableString(cue.text) else blank
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val visible = activeCue(presentationTimeUs) != null
        // ⚠️ Media3 1.9 起：OverlaySettings 变成 androidx.media3.common 里的**接口**，
        // 原来的 effect.OverlaySettings.Builder 已删除；逐帧设置改由实现类
        // StaticOverlaySettings.Builder 构造（TextureOverlay.getOverlaySettings
        // 每帧仍会被回调，所以按帧切 alpha 的做法不受影响）。
        return StaticOverlaySettings.Builder()
            // backgroundFrameAnchor: 锚在画面下方居中（y=-1 为底边，-0.88 留一点底边距）
            .setBackgroundFrameAnchor(0f, -0.88f)
            // overlayFrameAnchor: 用叠加层自身的底边中央去对齐（y=-1）
            .setOverlayFrameAnchor(0f, -1f)
            .setAlphaScale(if (visible) 1f else 0f)
            .build()
    }

    companion object {
        /**
         * 从领域模型 [Subtitle]（毫秒时间轴）构造烧录用的叠加层。
         * 过滤掉空文本与时间非法的条目，转成微秒并按起始时间排序。
         */
        fun fromSubtitles(subtitles: List<Subtitle>): SubtitleOverlay {
            val cues = subtitles.asSequence()
                .filter { it.text.isNotBlank() && it.endTimeMs > it.startTimeMs }
                .map { Cue(it.startTimeMs * 1000L, it.endTimeMs * 1000L, it.text.trim()) }
                .sortedBy { it.startUs }
                .toList()
            return SubtitleOverlay(cues)
        }
    }
}
