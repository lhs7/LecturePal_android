package com.lecturepal.app.domain.repository

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner

interface ICameraCaptureRepo {
    suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView)
    suspend fun captureImage(lectureId: String): String
    suspend fun releaseCamera()
}