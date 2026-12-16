package com.lecturepal.app.data.local

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.StaticOverlaySettings
import com.lecturepal.app.domain.model.Subtitle

/**
 * 把整场讲座的字幕烧录进视频画面的叠加层。
 *
 * 时间轴前提：本叠加层只能挂在**单个** [androidx.media3.transformer.EditedMediaItem]
 * 上使用（即对一个已经合成好的整段视频做二次烧录）。原因是 Media3 的
 * `EditedMediaItemSequence` 会把序列里每个 item 的效果时间戳按**该 item 本地
 * 从 0 起算**传给叠加层（见 SequenceAssetLoader.queueInputTexture 的实现），
 * 而不是整段视频的全局时间——挂在多图序列上会让字幕时间错位。因此合成流程是：
 *   Pass 1：图片+音频 → slideshow.mp4（无字幕）
 *   Pass 2：slideshow.mp4 + 本叠加层 → final.mp4（单 item，时间轴即全局）
 *
 * 🔴 为什么继承 [BitmapOverlay] 而不是 Media3 自带的 [androidx.media3.effect.TextOverlay]：
 * TextOverlay 内部硬编码 `new TextPaint()`（默认**黑色**画笔，字号固定 100px），
 * 且布局宽度 = 文本实测宽度，**不会自动换行**。真机后果（已抽帧确认）：
 *   1. 黑字落在画面底部的黑色信箱边里 → 完全看不见；
 *   2. 一行 17 个汉字 × 100px ≈ 1700px > 1280 画布 → 右半句被裁掉。
 * 自绘后颜色、字号（按画布宽度比例）、换行宽度、半透明底条全部可控。
 *
 * 无活跃字幕时返回 1×1 全透明位图 —— 不能返回 0×0，`glTexImage2D` 会直接崩。
 *
 * @param cues 已按 startUs 升序排列、且文本非空、endUs > startUs 的字幕条目
 */
@UnstableApi
class SubtitleOverlay private constructor(
    private val cues: List<Cue>
) : BitmapOverlay() {

    /** 一条字幕：起止时间（微秒，全局视频时间轴）+ 文本。 */
    data class Cue(val startUs: Long, val endUs: Long, val text: String)

    // 无字幕时用的占位位图：1×1 全透明。0×0 会让 glTexImage2D 抛
    // IllegalArgumentException，而 TextOverlay 时代返回空格位图的写法在这里不适用
    // （我们是自绘，可以彻底不画）。
    private val emptyBitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

    // configure(videoSize) 会告诉我们真实画布尺寸，据此按比例定字号。
    // 首次调用前给一个竖屏默认值兜底。
    private var frameWidth = 720
    private var frameHeight = 1280

    // 位图缓存：字幕一秒才换一条，而 getBitmap 每帧都会被调用（30fps）。
    // 只有文本变化时才重新排版+绘制。
    private var cachedText: String? = null
    private var cachedBitmap: Bitmap? = null

    /**
     * Media3 在开始处理前回调，告知背景帧尺寸。用来把字号、换行宽度、
     * 底条内边距全部按画布宽度等比缩放，避免 720p / 1080p 字号差异。
     */
    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        if (videoSize.width > 0) frameWidth = videoSize.width
        if (videoSize.height > 0) frameHeight = videoSize.height
        // 画布变了，缓存失效
        cachedText = null
        cachedBitmap = null
        // 关键诊断：这里打出来的是叠加层**实际看到的画布**。画布朝向现在跟随
        // 素材（横屏素材 → 1280x720，竖屏 → 720x1280，见 Media3ComposeDataSource
        // .chooseCanvasSize），所以这里可能是横也可能是竖，不再写死预期值。
        android.util.Log.i("LecturePal_Subtitle",
            "configure videoSize=${videoSize.width}x${videoSize.height} cues=${cues.size}")
    }

    /**
     * 二分查找 [startUs, endUs) 包含 [presentationTimeUs] 的条目。
     *
     * 帧按时间单调推进，但叠加层不保证按序回调（seek / 重排时可能回跳），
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

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val cue = activeCue(presentationTimeUs) ?: return emptyBitmap
        if (cue.text == cachedText) cachedBitmap?.let { return it }

        val bmp = render(cue.text)
        cachedText = cue.text
        cachedBitmap = bmp
        return bmp
    }

    /**
     * 把一句字幕画成位图：半透明黑底圆角条 + 白色粗体居中文字，自动换行。
     *
     * 底条宽度取「文字实际宽度 + 内边距」，而不是整幅画布宽 —— 整幅宽的底条
     * 在竖屏画面上会像一条黑色横杠，观感很差。
     */
    private fun render(text: String): Bitmap {
        // 字号取画布**短边**的 4.5%（720 短边 → 32px）。
        // 🔴 原来按宽度算：竖屏画布 720 宽时没问题，但画布改成横屏 1280x720 后
        // 会变成 57px，占画面高度 8%，字大得像标题。按短边算两种朝向一致。
        val textSizePx = (minOf(frameWidth, frameHeight) * 0.045f).coerceAtLeast(18f)
        val paint = TextPaint().apply {
            isAntiAlias = true
            color = Color.WHITE
            this.textSize = textSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        // 单行最宽不超过画布 88%，超出自动折行（TextOverlay 的致命缺陷之一）。
        // ⚠️ StaticLayout.width 恒等于传给 Builder 的约束宽度，不是文字实际宽度；
        // 若直接用 layout.width 算底条宽度，底条会永远撑满 88% 画布、变成一条
        // 黑横杠。所以先用 measureText 量出实际宽度，再以它为约束建布局。
        val maxTextWidth = (frameWidth * 0.88f).toInt().coerceAtLeast(1)
        val textWidth = paint.measureText(text).toInt().coerceIn(1, maxTextWidth)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.15f)
            .build()

        // 折行后每行宽度都 ≤ 约束宽度，取实际最长行来定底条宽度，
        // 这样多行字幕的底条也不会比文字宽出一大截。
        var widestLine = 0f
        for (i in 0 until layout.lineCount) {
            widestLine = maxOf(widestLine, layout.getLineWidth(i))
        }

        val padH = (textSizePx * 0.5f).toInt()
        val padV = (textSizePx * 0.28f).toInt()
        val bw = (widestLine.toInt() + padH * 2).coerceAtMost(frameWidth).coerceAtLeast(1)
        val bh = (layout.height + padV * 2).coerceAtLeast(1)

        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val radius = (textSizePx * 0.35f).coerceAtLeast(4f)
        val bgPaint = Paint().apply {
            isAntiAlias = true
            // 55% 不透明黑：亮背景（白纸 PPT）和暗背景上都够清晰，又不会挡住太多画面
            color = Color.argb(140, 0, 0, 0)
        }
        canvas.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), radius, radius, bgPaint)

        canvas.save()
        canvas.translate(padH.toFloat(), padV.toFloat())
        layout.draw(canvas)
        canvas.restore()
        return bmp
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        // ⚠️ Media3 1.9 起：OverlaySettings 变成 androidx.media3.common 里的**接口**，
        // 原来的 effect.OverlaySettings.Builder 已删除；逐帧设置改由实现类
        // StaticOverlaySettings.Builder 构造（TextureOverlay.getOverlaySettings
        // 每帧仍会被回调）。
        //
        // 位置：底边中央对齐到画布 92% 高度处，留出底部安全边距。
        // 「无字幕」不再靠 alphaScale=0 隐藏，而是直接返回全透明位图（见 getBitmap），
        // 少一次每帧设置。
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, -0.92f)
            .setOverlayFrameAnchor(0f, -1f)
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
