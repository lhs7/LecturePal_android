package com.lecturepal.app.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import org.junit.Rule
import org.junit.Test

/**
 * 冷启动 → 首页列表 的 baseline profile 生成器。
 *
 * 采集范围刻意只取真实热点：冷启动、首页列表组合、滚动一屏。
 * **不要把设置页 / 分析页也塞进来** —— profile 有大小预算，混进低频页面
 * 会摊薄首页的 AOT 覆盖率，反而变慢。
 *
 * 运行：`./gradlew :app:generateBaselineProfile`（需要 API 33+ 或 root 设备）
 */
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(
        packageName = "com.lecturepal.app",
        includeInStartupProfile = true
    ) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()

        // 上下各滚一屏：把 LectureCard / 状态胶囊 / Coil 缩略图解码路径纳入 profile。
        // 用 UiDevice 的坐标滑动而不是 testTag 定位 —— 首页有没有数据、数据有几条
        // 取决于设备状态，用 testTag 会要求「必须至少有一条讲座」这个前提。
        val cx = device.displayWidth / 2
        repeat(2) {
            device.swipe(cx, device.displayHeight * 3 / 4, cx, device.displayHeight / 4, 20)
            device.waitForIdle()
        }
        device.swipe(cx, device.displayHeight / 4, cx, device.displayHeight * 3 / 4, 20)
        device.waitForIdle()
    }
}
