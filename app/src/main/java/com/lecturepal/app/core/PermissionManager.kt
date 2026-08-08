package com.lecturepal.app.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

class PermissionManager(private val context: Context) {

    companion object {
        const val PERMISSION_CAMERA = android.Manifest.permission.CAMERA
        const val PERMISSION_RECORD_AUDIO = android.Manifest.permission.RECORD_AUDIO

        fun getRequiredPermissions(): Array<String> {
            val permissions = mutableListOf(PERMISSION_CAMERA, PERMISSION_RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.add(android.Manifest.permission.READ_MEDIA_VIDEO)
            }
            return permissions.toTypedArray()
        }
    }

    fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, PERMISSION_CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, PERMISSION_RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasVideoPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_MEDIA_VIDEO
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasAllPermissions(): Boolean {
        return hasCameraPermission() && hasAudioPermission() && hasVideoPermission()
    }
}