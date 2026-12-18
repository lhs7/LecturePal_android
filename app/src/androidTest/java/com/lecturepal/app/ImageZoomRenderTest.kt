package com.lecturepal.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lecturepal.app.feature.ui.playback.ZoomableImagePage
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 用**真实抓拍分辨率**（2256x4000）验证查看器在缩放后仍然画得出来（2026-12-18）。
 *
 * 背景：用户报「点开图片放大后屏幕变黑，退出去又恢复」。缩略图（小尺寸解码）正常，
 * 只有查看器里 `Size.ORIGINAL` 解码的大图可能画不出来 —— 一张 2256x4000 的图
 * 在 ARGB_8888 下是 36MB，Coil 默认解成 HARDWARE 位图，而 hardware bitmap
 * 在「软件画布」上是**静默不画**的（不抛异常，就是一片黑，见 coil #1560）。
 * 现有的 [ImageZoomGestureTest] 用的是 900x1200 的小图，覆盖不到这条路径。
 *
 * 断言方式：抓根节点像素，统计「非黑像素占比」。黑屏时占比接近 0，
 * 正常时整张测试图都是彩色格子。同时把数值打到 E 级日志（这台 vivo 只留 E）。
 */
@RunWith(AndroidJUnit4::class)
class ImageZoomRenderTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun realSizeImageRendersBeforeAndAfterZoom() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "zoom_render_real_size.jpg")
        writeTestImage(file, width = 2256, height = 4000)

        composeRule.runOnUiThread {
            val composeView = ComposeView(composeRule.activity).apply {
                setContent {
                    Box(Modifier.fillMaxSize()) {
                        ZoomableImagePage(
                            path = file.absolutePath,
                            contentDescription = "zoomable-render-test",
                            active = true,
                            onTap = {}
                        )
                    }
                }
            }
            composeRule.activity.setContentView(composeView)
        }
        composeRule.waitForIdle()
        Thread.sleep(2_500)
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("zoomable-render-test").assertExists()

        val before = nonBlackRatio()
        Log.e(TAG, "before zoom: nonBlack=${"%.3f".format(before)}")
        assertTrue("加载后应能看到图片（当前非黑占比 $before）", before > 0.05f)

        composeRule.onRoot().performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        Thread.sleep(600)
        composeRule.waitForIdle()

        val afterDoubleTap = nonBlackRatio()
        Log.e(TAG, "after double tap: nonBlack=${"%.3f".format(afterDoubleTap)}")
        assertTrue("双击放大后不应黑屏（当前非黑占比 $afterDoubleTap）", afterDoubleTap > 0.05f)

        composeRule.onRoot().performTouchInput {
            pinch(
                start0 = center - Offset(30f, 0f),
                end0 = center - Offset(300f, 0f),
                start1 = center + Offset(30f, 0f),
                end1 = center + Offset(300f, 0f)
            )
        }
        composeRule.waitForIdle()
        Thread.sleep(600)
        composeRule.waitForIdle()

        val afterPinch = nonBlackRatio()
        Log.e(TAG, "after pinch: nonBlack=${"%.3f".format(afterPinch)}")
        assertTrue("捏合放大后不应黑屏（当前非黑占比 $afterPinch）", afterPinch > 0.05f)
    }

    /** 根节点截图里「明显不是黑」的像素占比。 */
    private fun nonBlackRatio(): Float {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val width = bitmap.width
        val height = bitmap.height
        var nonBlack = 0
        var total = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val pixel = bitmap.getPixel(x, y)
                val r = AndroidColor.red(pixel)
                val g = AndroidColor.green(pixel)
                val b = AndroidColor.blue(pixel)
                if (r + g + b > 90) nonBlack++
                total++
                x += 4
            }
            y += 4
        }
        return if (total == 0) 0f else nonBlack.toFloat() / total
    }

    private fun writeTestImage(file: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(AndroidColor.WHITE)
        val colors = intArrayOf(
            AndroidColor.RED, AndroidColor.GREEN, AndroidColor.BLUE,
            AndroidColor.YELLOW, AndroidColor.CYAN, AndroidColor.MAGENTA
        )
        val cellW = width / 3
        val cellH = height / 4
        for (row in 0 until 4) {
            for (col in 0 until 3) {
                canvas.drawRect(
                    (col * cellW).toFloat(),
                    (row * cellH).toFloat(),
                    ((col + 1) * cellW).toFloat(),
                    ((row + 1) * cellH).toFloat(),
                    android.graphics.Paint().apply {
                        color = colors[(row * 3 + col) % colors.size]
                    }
                )
            }
        }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
    }

    private companion object {
        const val TAG = "ImageZoomRenderTest"
    }
}
