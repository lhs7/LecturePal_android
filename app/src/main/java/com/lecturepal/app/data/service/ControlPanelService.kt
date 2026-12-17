package com.lecturepal.app.data.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.lecturepal.R
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.data.manager.LectureSessionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * 录制控制面板服务(系统级 overlay)。
 *
 * 由 RecordFloatButtonService 点击小按钮时触发(ACTION_TOGGLE),显示一个
 * 「停止录制」大面板,替代 RecordScreen 里原有的 Compose 停止大按钮。
 *
 * 面板内容:当前录制时长 + 「停止录制」大按钮 + 「收起」按钮。
 * 点击「停止录制」→ LectureSessionManager.stopRecording()(幂等)→
 * sessionState 离开 RECORDING → 本服务与小按钮服务都自动停止。
 *
 * 收起(×/「收起」)→ 移除面板并 stopSelf,但小按钮服务仍在,可再次展开。
 */
@AndroidEntryPoint
class ControlPanelService : Service() {

    @Inject
    lateinit var lectureSessionManager: LectureSessionManager

    private lateinit var windowManager: WindowManager
    private var panelView: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var durationText: TextView? = null
    private var isShowing = false

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    companion object {
        const val ACTION_TOGGLE = "com.lecturepal.app.action.TOGGLE_PANEL"
        private const val TAG = "ControlPanel"
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        LogTrack.d("ControlPanelService created")
        observeSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_TOGGLE) {
            toggle()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun toggle() {
        if (isShowing) hide() else show()
    }

    private fun show() {
        // 🔴 无悬浮窗权限直接退出,addView 会抛 BadTokenException
        if (!Settings.canDrawOverlays(this)) {
            LogTrack.w("No overlay permission — panel disabled")
            stopSelf()
            return
        }
        val panel = buildPanel()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            // 面板固定在屏幕底部中间(不拖动),替代原 Compose 底部停止按钮的位置
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = OverlayWindowUtils.dp(this@ControlPanelService, 96)
        }
        try {
            windowManager.addView(panel, params)
            panelView = panel
            layoutParams = params
            isShowing = true
            startDurationUpdates()
            LogTrack.d("Control panel shown")
        } catch (e: Exception) {
            LogTrack.e("Failed to add panel", e)
            stopSelf()
        }
    }

    private fun hide() {
        panelView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                LogTrack.e("removeView panel failed", e)
            }
        }
        panelView = null
        layoutParams = null
        durationText = null
        isShowing = false
        stopSelf()
    }

    private fun buildPanel(): LinearLayout {
        val context = this
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(
                OverlayWindowUtils.dp(context, 32),
                OverlayWindowUtils.dp(context, 24),
                OverlayWindowUtils.dp(context, 32),
                OverlayWindowUtils.dp(context, 24)
            )
            // 半透明黑圆角卡片（overlay 底下是什么背景都可能，必须自带对比度）
            background = GradientDrawable().apply {
                cornerRadius = OverlayWindowUtils.dp(context, 24).toFloat()
                setColor(ContextCompat.getColor(context, R.color.overlay_panel_scrim))
            }
        }

        // 当前录制时长
        val duration = TextView(context).apply {
            text = "00:00"
            textSize = 36f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        durationText = duration
        panel.addView(duration, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = OverlayWindowUtils.dp(context, 20) })

        // 「停止录制」大按钮(替代原 Compose 停止按钮)
        val stopBtn = TextView(context).apply {
            text = "■  停止录制"
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = OverlayWindowUtils.dp(context, 16).toFloat()
                setColor(ContextCompat.getColor(context, R.color.overlay_stop))
            }
            setPadding(
                OverlayWindowUtils.dp(context, 48),
                OverlayWindowUtils.dp(context, 20),
                OverlayWindowUtils.dp(context, 48),
                OverlayWindowUtils.dp(context, 20)
            )
            setOnClickListener { stopRecording() }
        }
        panel.addView(stopBtn)

        // 「收起」按钮
        val collapseBtn = TextView(context).apply {
            text = "收起"
            textSize = 14f
            setTextColor(ContextCompat.getColor(context, R.color.overlay_text_secondary))
            gravity = Gravity.CENTER
            setPadding(
                OverlayWindowUtils.dp(context, 24),
                OverlayWindowUtils.dp(context, 12),
                OverlayWindowUtils.dp(context, 24),
                OverlayWindowUtils.dp(context, 12)
            )
            setOnClickListener { hide() }
        }
        panel.addView(collapseBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = OverlayWindowUtils.dp(context, 8) })

        return panel
    }

    /** 点击「停止录制」→ 触发停止。stopRecording() 幂等,不会重复停止。 */
    private fun stopRecording() {
        LogTrack.d("Panel stop button clicked — stopping recording")
        // 立即禁用整个面板,防连点触发多次 stopRecording
        panelView?.isEnabled = false
        scope.launch {
            try {
                lectureSessionManager.stopRecording()
            } catch (e: Exception) {
                LogTrack.e("stopRecording failed", e)
            }
            // sessionState 离开 RECORDING 后由 observeSession() 负责 stopSelf()
        }
    }

    /** 面板显示期间,实时刷新时长。 */
    private fun startDurationUpdates() {
        scope.launch {
            lectureSessionManager.recordedDurationMs.collect { ms ->
                durationText?.text = formatDuration(ms)
            }
        }
    }

    /** 录制结束(sessionState 离开 RECORDING)→ 面板自动收起并停止服务。 */
    private fun observeSession() {
        scope.launch {
            lectureSessionManager.sessionState.collect { state ->
                if (state != LectureSessionManager.SessionState.RECORDING) {
                    LogTrack.d("sessionState=$state — panel auto-dismiss")
                    if (isShowing) hide()
                    else stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        panelView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                LogTrack.e("removeView onDestroy failed", e)
            }
        }
        panelView = null
        isShowing = false
        LogTrack.d("ControlPanelService destroyed")
    }

    private fun formatDuration(durationMs: Long): String {
        val seconds = (durationMs / 1000).toInt()
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) {
            String.format("%02d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format("%02d:%02d", minutes, secs)
        }
    }
}
