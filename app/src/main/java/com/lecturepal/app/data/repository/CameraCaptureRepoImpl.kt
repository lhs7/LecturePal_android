package com.lecturepal.app.data.repository

import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.lecturepal.app.data.local.CameraXDataSource
import com.lecturepal.app.domain.repository.ICameraCaptureRepo
import javax.inject.Inject

class CameraCaptureRepoImpl @Inject constructor(
    private val cameraXDataSource: CameraXDataSource
) : ICameraCaptureRepo {

    override suspend fun initializeCamera(lifecycleOwner: LifecycleOwner, previewView: PreviewView) {
        cameraXDataSource.initializeCamera(lifecycleOwner, previewView)
    }

    override suspend fun captureImage(lectureId: String): String {
        return cameraXDataSource.captureImage(lectureId)
    }

    override suspend fun releaseCamera() {
        cameraXDataSource.releaseCamera()
    }
}