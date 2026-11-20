package com.lecturepal.app.data.service

import android.content.Context
import android.os.Build
import android.view.WindowManager

/**
 * Overlay 服务共享工具。
 *
 * 集中处理悬浮窗窗口的「屏幕尺寸 / 系统栏 inset / dp 换算」,
 * 避免 RecordFloatButtonService 与 ControlPanelService 重复实现。
 * 同时把 API 29 / API 30+ 的差异收敛到一处。
 */
internal object OverlayWindowUtils {

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /**
     * 屏幕宽高(物理像素)。
     * API 30+ 用 currentWindowMetrics(正确处理刘海/挖孔),API 29 回退 displayMetrics。
     */
    fun screenSize(windowManager: WindowManager, context: Context): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            @Suppress("DEPRECATION")
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    /**
     * 系统栏(状态栏 + 底部导航栏/手势条)占用的 top / bottom inset。
     * API 30+ 用 WindowInsets,API 29 用系统资源近似。
     */
    fun systemBarInsets(windowManager: WindowManager, context: Context): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val insets = windowManager.currentWindowMetrics.windowInsets
                .getInsets(android.view.WindowInsets.Type.systemBars())
            insets.top to insets.bottom
        } else {
            val statusId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
            val navId = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            val status = if (statusId > 0) context.resources.getDimensionPixelSize(statusId) else 0
            val nav = if (navId > 0) context.resources.getDimensionPixelSize(navId) else 0
            status to nav
        }
    }
}
