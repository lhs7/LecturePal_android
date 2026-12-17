package com.lecturepal.app.data.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
import kotlin.math.abs
import kotlin.math.min

/**
 * 录制悬浮「停止」小按钮服务(系统级 overlay)。
 *
 * 职责:
 * 1. 录制期间在系统层显示一个可拖动的圆形「停止」小按钮
 * 2. 点击小按钮 → 启动 ControlPanelService 展开大控制面板(不直接停止)
 * 3. 录制结束(sessionState 离开 RECORDING)→ 自动消失并停止本服务
 * 4. 拖动结束后自动贴边吸附,且避开系统栏 / 底部手势区 / 软键盘
 *
 * 使用 TYPE_APPLICATION_OVERLAY,因此即使 App 切到后台或锁屏,用户仍能
 * 通过它停止录制 —— 这正是录制前台服务(RecordForegroundService)存在
 * 的意义:后台录制不能失去控制入口。
 *
 * ⚠️ 依赖 SYSTEM_ALERT_WINDOW 特殊权限,未授权时 addView 会抛异常,
 * 故 onStartCommand 先检查 Settings.canDrawOverlays,未授权直接退出。
 */
@AndroidEntryPoint
class RecordFloatButtonService : Service() {

    @Inject
    lateinit var lectureSessionManager: LectureSessionManager

    private lateinit var windowManager: WindowManager
    private var buttonView: StopButtonView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // 拖动状态(用 rawX/rawY 避免窗口坐标漂移)
    private var downRawX = 0f
    private var downRawY = 0f
    private var startParamsX = 0
    private var startParamsY = 0
    private var isDragging = false

    // 软键盘底部占用高度(ime inset),用于把按钮限制在键盘上方
    private var imeBottom = 0

    companion object {
        private const val TAG = "RecordFloatButton"
        private const val BUTTON_SIZE_DP = 56
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        LogTrack.d("RecordFloatButtonService created")
        observeSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // 🔴 没有悬浮窗权限时直接退出 —— 继续 addView 会抛 BadTokenException 崩溃
        if (!Settings.canDrawOverlays(this)) {
            LogTrack.w("No SYSTEM_ALERT_WINDOW permission — overlay button disabled")
            stopSelf()
            return START_NOT_STICKY
        }
        showButton()
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---- 显示小按钮 ----

    private fun showButton() {
        if (buttonView != null) return  // 已显示,幂等
        val size = OverlayWindowUtils.dp(this, BUTTON_SIZE_DP)
        val (_, h) = OverlayWindowUtils.screenSize(windowManager, this)

        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // FLAG_NOT_FOCUSABLE:不抢焦点,overlay 背后(含软键盘)仍可正常使用;
            // FLAG_LAYOUT_IN_SCREEN:允许全屏范围定位,便于贴边吸附到最边缘
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = h / 3  // 初始位置:屏幕左缘、上部 1/3 处
        }

        val view = StopButtonView(this).apply {
            setOnTouchListener(createTouchListener())
            // 软键盘弹出时收缩可用区域,把按钮限制在键盘上方
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                clampPosition(v)
                insets
            }
        }

        try {
            windowManager.addView(view, params)
            buttonView = view
            layoutParams = params
            // 只有 addView 真正成功后才通知 UI:可以收起 Compose 兜底停止按钮。
            OverlayState.floatButtonShown.value = true
            LogTrack.d("Overlay stop button shown")
        } catch (e: Exception) {
            LogTrack.e("Failed to add overlay button", e)
            OverlayState.floatButtonShown.value = false
            stopSelf()
        }
    }

    private fun createTouchListener(): View.OnTouchListener {
        return View.OnTouchListener { v, event ->
            val params = layoutParams ?: return@OnTouchListener false
            val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startParamsX = params.x
                    startParamsY = params.y
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    // 超过 touchSlop 才判定为拖动,区分「点击」与「拖动」
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        params.x = startParamsX + dx.toInt()
                        params.y = startParamsY + dy.toInt()
                        clampPosition(v)
                        try {
                            windowManager.updateViewLayout(v, params)
                        } catch (e: Exception) {
                            LogTrack.e("updateViewLayout failed", e)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (isDragging) snapToEdge()
                    else togglePanel()
                    true
                }
                else -> false
            }
        }
    }

    /** 把按钮限制在「状态栏下方 ~ 底部导航栏/键盘上方」的可用区域内。 */
    private fun clampPosition(v: View) {
        val params = layoutParams ?: return
        val (w, h) = OverlayWindowUtils.screenSize(windowManager, this)
        val (topInset, bottomInset) = OverlayWindowUtils.systemBarInsets(windowManager, this)
        // 未 layout 时 height 可能为 0,回退到按钮尺寸
        val viewH = v.height.takeIf { it > 0 } ?: OverlayWindowUtils.dp(this, BUTTON_SIZE_DP)
        // 底部上限:屏幕高 - 导航栏 - 按钮高;若有键盘,再被键盘压缩
        val bottomLimit = h - bottomInset - viewH
        val effectiveBottomLimit = min(bottomLimit, h - imeBottom - viewH)
        val maxX = w - v.width
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(topInset, effectiveBottomLimit.coerceAtLeast(topInset))
    }

    /** 拖动结束后贴边吸附:按钮中心在左半屏 → 贴左缘,否则贴右缘。 */
    private fun snapToEdge() {
        val params = layoutParams ?: return
        val view = buttonView ?: return
        val (w, _) = OverlayWindowUtils.screenSize(windowManager, this)
        val targetX = if (params.x + view.width / 2 < w / 2) 0 else w - view.width
        params.x = targetX
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            LogTrack.e("snapToEdge failed", e)
        }
    }

    /** 点击小按钮 → 通知 ControlPanelService 展开/收起面板(懒加载)。 */
    private fun togglePanel() {
        LogTrack.d("Overlay button clicked — toggling control panel")
        try {
            val intent = Intent(this, ControlPanelService::class.java).apply {
                action = ControlPanelService.ACTION_TOGGLE
            }
            startService(intent)
        } catch (e: Exception) {
            LogTrack.e("Failed to start ControlPanelService", e)
        }
    }

    /** 录制结束(sessionState 离开 RECORDING)→ 自动停止本服务,overlay 消失。 */
    private fun observeSession() {
        scope.launch {
            lectureSessionManager.sessionState.collect { state ->
                if (state != LectureSessionManager.SessionState.RECORDING) {
                    LogTrack.d("sessionState=$state — overlay button auto-dismiss")
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        buttonView?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                LogTrack.e("removeView failed", e)
            }
        }
        buttonView = null
        layoutParams = null
        // 悬浮按钮消失(录制结束 / 显示失败)→ 恢复 Compose 兜底停止按钮
        OverlayState.floatButtonShown.value = false
        LogTrack.d("RecordFloatButtonService destroyed")
    }

    /**
     * 圆形「停止」按钮:红色圆底 + 白色圆角方块。
     * 用 Canvas 绘制,免去 drawable 资源文件,自包含。
     */
    private inner class StopButtonView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // 颜色只在构造时解析一次：onDraw 每次拖动都会重画，别每帧查资源表
        private val stopColor = ContextCompat.getColor(context, R.color.overlay_stop)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = min(width, height) / 2f
            // 红底圆
            paint.color = stopColor
            canvas.drawCircle(cx, cy, radius, paint)
            // 白色方块(停止符号)
            val s = radius * 0.55f
            paint.color = Color.WHITE
            canvas.drawRoundRect(cx - s, cy - s, cx + s, cy + s, s * 0.25f, s * 0.25f, paint)
        }
    }
}
