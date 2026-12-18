package com.lecturepal.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.pinch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lecturepal.app.feature.ui.playback.ZoomableImagePage
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 图片查看器手势的真机回归（2026-12-18）。
 *
 * 为什么必须放 androidTest：`adb shell input` 在这台 vivo 上每次调用要起一个
 * JVM（实测两次 tap 间隔 ~330ms > 300ms 双击阈值），也没法合成双指手势，
 * 双击 / 捏合在真机上根本点不出来。Compose 测试可以精确注入多指事件。
 *
 * 断言读 `stateDescription`（"缩放 250%"）而不是比像素：
 * - 缩放比例本来就应该进无障碍描述，顺手就给了测试一个确定的观测点；
 * - 真机上 PixelCopy 抓帧与手势注入的时序不稳（首版比像素会出现「模型到 5x、
 *   画面没变」的假阴性）。
 *
 * 🔴 用 `createAndroidComposeRule<MainActivity>()` 而不是 `createComposeRule()`：
 * 后者要在后台进程里拉起 ui-test-manifest 的空 ComponentActivity，这台 vivo
 * 的 ROM 直接拦掉（活动永远不 resume，测试挂死）。用 App 自己的 launcher
 * activity 没有这个限制。它自己已经 setContent 过，所以这里手动挂 ComposeView。
 */
@RunWith(AndroidJUnit4::class)
class ImageZoomGestureTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun doubleTapZoomsRestoresAndPinchZooms() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "zoom_gesture_test.jpg")
        writeTestImage(file)

        composeRule.runOnUiThread {
            val composeView = ComposeView(composeRule.activity).apply {
                setContent {
                    Box(Modifier.fillMaxSize()) {
                        ZoomableImagePage(
                            path = file.absolutePath,
                            contentDescription = "zoomable-test",
                            active = true,
                            onTap = {}
                        )
                    }
                }
            }
            composeRule.activity.setContentView(composeView)
        }
        composeRule.waitForIdle()
        // Coil 解码不参与 Compose idle 判定，给图片落盘/解码留点时间，
        // 让缩放后的边界计算用的是真实显示尺寸。
        Thread.sleep(1_500)
        composeRule.waitForIdle()

        val node = composeRule.onNodeWithContentDescription("zoomable-test")
        node.assertExists()
        assertEquals("初始应为 100%", "缩放 100%", zoomOf(node.fetchSemanticsNode().config))

        composeRule.onRoot().performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        assertEquals("双击应放大到 250%", "缩放 250%", zoomOf(node.fetchSemanticsNode().config))

        composeRule.onRoot().performTouchInput { doubleClick(center) }
        composeRule.waitForIdle()
        assertEquals("再双击应还原", "缩放 100%", zoomOf(node.fetchSemanticsNode().config))

        composeRule.onRoot().performTouchInput {
            pinch(
                start0 = center - Offset(20f, 0f),
                end0 = center - Offset(220f, 0f),
                start1 = center + Offset(20f, 0f),
                end1 = center + Offset(220f, 0f)
            )
        }
        composeRule.waitForIdle()
        assertEquals("双指张开应放大到上限 500%", "缩放 500%", zoomOf(node.fetchSemanticsNode().config))
    }

    private fun zoomOf(config: androidx.compose.ui.semantics.SemanticsConfiguration): String =
        config[SemanticsProperties.StateDescription]

    /** 彩色格测试图：即使不加载也能跑，加载后也能看出缩放差异。 */
    private fun writeTestImage(file: File) {
        val width = 900
        val height = 1200
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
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
        canvas.drawCircle(
            width / 2f, height / 2f, 120f,
            android.graphics.Paint().apply { color = AndroidColor.BLACK }
        )
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
    }
}
