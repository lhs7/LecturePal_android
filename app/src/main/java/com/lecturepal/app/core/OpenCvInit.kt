package com.lecturepal.app.core

import android.util.Log
import org.opencv.android.OpenCVLoader

/**
 * OpenCV 原生库的懒初始化入口。
 *
 * 🔴 此前是在 `LectureApplication.onCreate()` 里**同步**调用 `OpenCVLoader.initLocal()`，
 * 那会加载约 30MB 的 `libopencv_java4.so`，直接把冷启动第一帧往后推 ——
 * 而 OpenCV 只有「录制期抓拍矫正」和「后处理矫正 Worker」用得到，与首屏无关。
 * （三个启动期磁盘迁移早已在 `Dispatchers.IO` 上，这是最后一个还压在主线程的重活。）
 *
 * 改成「启动时后台预热 + 真正用到时同步兜底」：
 *   - `onCreate()` 只发一个后台预热，不阻塞主线程；
 *   - [PerspectiveCorrector] 每次进入前调用 [ensureLoaded]，没加载完就同步补一次。
 *     `OpenCVLoader.initLocal()` 内部有静态标志，已加载时只是读一个 boolean，
 *     所以「预热」和「兜底」都调它不会重复加载。
 *
 * 这样既不牺牲首屏，也不会出现「矫正 Worker 比预热跑得快 → UnsatisfiedLinkError」——
 * 直接异步化而不加兜底，恰恰会留下这个窗口。
 */
object OpenCvInit {

    private const val TAG = "LecturePal_OpenCV"

    @Volatile
    private var ready = false

    /** 幂等：已加载直接返回 true；否则在锁内同步加载一次。 */
    fun ensureLoaded(): Boolean {
        if (ready) return true
        synchronized(this) {
            if (ready) return true
            val ok = try {
                OpenCVLoader.initLocal()
            } catch (t: Throwable) {
                // 某些机型上 ABI 不匹配会抛 UnsatisfiedLinkError（Error 而非 Exception），
                // 这里必须 catch Throwable，否则会直接崩掉录制流程
                Log.e(TAG, "OpenCV 初始化抛异常", t)
                false
            }
            ready = ok
            if (ok) {
                Log.d(TAG, "OpenCV initialized")
            } else {
                Log.e(TAG, "OpenCV initialization failed")
            }
            return ok
        }
    }
}
