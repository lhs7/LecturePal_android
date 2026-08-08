package com.lecturepal

import android.app.Application
import dagger.hilt.android.HiltAndroidApp
import org.opencv.android.OpenCVLoader

/**
 * 应用 Application 类
 * 使用 Hilt 依赖注入
 */
@HiltAndroidApp
class LectureApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        initOpenCV()
    }

    private fun initOpenCV() {
        if (OpenCVLoader.initLocal()) {
            android.util.Log.d("LectureApplication", "OpenCV initialized successfully")
        } else {
            android.util.Log.e("LectureApplication", "OpenCV initialization failed")
        }
    }
}