package com.lecturepal.app

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.lecturepal.app.feature.ui.navigation.AppNavigation
import com.lecturepal.app.feature.ui.theme.LecturePalTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    val requestPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.all { it.value }
        onPermissionsResult(allGranted)
    }

    private var onPermissionsResult: (Boolean) -> Unit = {}
    // 🔴 null = 当前没有页面要用音量键拍照。此时必须把音量键**交还给系统**，
    // 否则 Activity 会全局吞掉音量键：播放页按音量键系统音量纹丝不动
    // （真机症状：「播放视频没声音、还调不了」）。此前默认值是空 lambda `{}`，
    // onKeyDown 照样 return true 消费掉按键，是同一个坑。
    private var onVolumeKeyPressed: (() -> Unit)? = null

    fun requestPermissions(callback: (Boolean) -> Unit) {
        onPermissionsResult = callback
        val permissions = mutableListOf(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        requestPermissionsLauncher.launch(permissions.toTypedArray())
    }

    /** 传 null 表示「不再拦截音量键」，按键归还系统音量控制。 */
    fun setVolumeKeyCallback(callback: (() -> Unit)?) {
        onVolumeKeyPressed = callback
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            LecturePalTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppNavigation(
                        requestPermissions = this::requestPermissions,
                        onVolumeKeyPressed = { onVolumeKeyPressed?.invoke() }
                    )
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val callback = onVolumeKeyPressed
        if (callback != null && isVolumeKey(keyCode)) {
            // 🔴 只在非重复的 ACTION_DOWN 触发一次拍照。
            // 此前 onKeyDown 与 onKeyUp 都触发回调：一次按压 = 两次回调，
            // 第一次拍照完成(~500ms)后 key-up/长按 repeat 再拍一张 →
            // 按一次音量键 count +2（真机日志：44.7s 与 45.5s 连续两张）。
            // key-up 与 repeat 事件一律消费掉、不再回调。
            if (event?.repeatCount == 0) {
                callback()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // 仅在「有页面接管音量键」时拦截 key-up（避免系统重复调音量）；
        // 没接管时交还系统，否则播放页的音量键会失效。
        if (onVolumeKeyPressed != null && isVolumeKey(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun isVolumeKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
    }
}