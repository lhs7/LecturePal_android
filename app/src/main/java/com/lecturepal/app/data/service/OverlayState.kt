package com.lecturepal.app.data.service

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 悬浮「停止」小按钮的**实际显示状态**(进程内共享)。
 *
 * 为什么需要它:RecordScreen 在 overlay 权限已授权时会隐藏自己的 Compose
 * 停止按钮,把停止入口交给悬浮按钮。但「有权限」不等于「按钮真的显示出来了」——
 * 之前 startOverlayButtonService() 因协程阻塞从未被调用,权限检查却是通过的,
 * 结果两个停止入口同时消失,用户录制中彻底停不下来。
 *
 * 因此 RecordScreen 只依据本状态决定是否隐藏 Compose 兜底按钮:
 * 只有 [floatButtonShown] == true(服务里 addView 成功)才隐藏。
 */
internal object OverlayState {

    /** true = 悬浮小按钮已成功 addView,录制期间可随时点击。 */
    val floatButtonShown = MutableStateFlow(false)
}
