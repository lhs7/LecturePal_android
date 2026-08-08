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
        return handleVolumeKey(keyCode) || super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        return handleVolumeKey(keyCode) || super.onKeyUp(keyCode, event)
    }

    private fun handleVolumeKey(keyCode: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }

        onVolumeKeyPressed()
        return true
    }
}