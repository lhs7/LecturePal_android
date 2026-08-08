package com.lecturepal.ui.components

import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * CameraX 相机预览 Composable 组件
 *
 * 将 PreviewView 嵌入 Compose UI 中，通过 onReady 回调
 * 将 PreviewView 实例传递给 CameraCaptureService 进行初始化。
 *
 * @param modifier Compose 布局修饰符
 * @param onReady PreviewView 就绪回调，用于初始化 CameraX
 */
@Composable
fun CameraPreview(
    modifier: Modifier = Modifier,
    onReady: (PreviewView) -> Unit
) {
    AndroidView(
        factory = { context ->
            PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                onReady(this)
            }
        },
        modifier = modifier
    )
}