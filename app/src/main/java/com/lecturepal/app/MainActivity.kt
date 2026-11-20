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
    private var onVolumeKeyPressed: () -> Unit = {}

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

    fun setVolumeKeyCallback(callback: () -> Unit) {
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
                        onVolumeKeyPressed = { onVolumeKeyPressed() }
                    )
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isVolumeKey(keyCode)) {
            // 🔴 只在非重复的 ACTION_DOWN 触发一次拍照。
            // 此前 onKeyDown 与 onKeyUp 都触发回调：一次按压 = 两次回调，
            // 第一次拍照完成(~500ms)后 key-up/长按 repeat 再拍一张 →
            // 按一次音量键 count +2（真机日志：44.7s 与 45.5s 连续两张）。
            // key-up 与 repeat 事件一律消费掉、不再回调。
            if (event?.repeatCount == 0) {
                onVolumeKeyPressed()
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // 音量键已在 onKeyDown 消费，key-up 仅拦截（不让系统调音量），不再触发拍照
        if (isVolumeKey(keyCode)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun isVolumeKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
    }
}