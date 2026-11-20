package com.lecturepal.app.core

import android.util.Log
import com.lecturepal.BuildConfig

/**
 * 结构化日志工具
 *
 * 格式：
 *   [LECTURE][id=xxx][state=XXX] message
 *   [LECTURE][id=xxx][state=XXX][captureId=yyy] message
 *   [LECTURE][id=xxx][state=XXX][workerId=zzz] message
 *
 * 失败格式：
 *   [LECTURE][id=xxx][state=XXX] errorType=... errorMessage=... recoverable=true/false
 */
object LogTrack {

    private const val TAG = "LecturePal"

    // ---- 结构化讲座日志 ----

    fun lectureD(lectureId: String, state: String, message: String = "") {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "[LECTURE][id=$lectureId][state=$state] $message".trim())
        }
    }

    fun lectureI(lectureId: String, state: String, message: String = "") {
        Log.i(TAG, "[LECTURE][id=$lectureId][state=$state] $message".trim())
    }

    fun lectureW(lectureId: String, state: String, message: String = "") {
        Log.w(TAG, "[LECTURE][id=$lectureId][state=$state] $message".trim())
    }

    fun lectureE(lectureId: String, state: String, message: String = "", throwable: Throwable? = null) {
        val full = "[LECTURE][id=$lectureId][state=$state] $message".trim()
        if (throwable != null) Log.e(TAG, full, throwable) else Log.e(TAG, full)
    }

    fun lectureCapture(lectureId: String, state: String, captureId: String, message: String = "") {
        Log.i(TAG, "[LECTURE][id=$lectureId][state=$state][captureId=$captureId] $message".trim())
    }

    fun lectureWorker(lectureId: String, state: String, workerId: String, message: String = "") {
        Log.i(TAG, "[LECTURE][id=$lectureId][state=$state][workerId=$workerId] $message".trim())
    }

    fun lectureFail(
        lectureId: String, state: String,
        errorType: String, errorMessage: String, recoverable: Boolean
    ) {
        Log.e(TAG, "[LECTURE][id=$lectureId][state=$state] " +
                "errorType=$errorType errorMessage=$errorMessage recoverable=$recoverable")
    }

    // ---- 旧版兼容方法 ----

    fun d(message: String, sessionId: String = "", stage: String = "") {
        if (BuildConfig.DEBUG) {
            val sb = StringBuilder()
            if (sessionId.isNotEmpty()) sb.append("[session=$sessionId] ")
            if (stage.isNotEmpty()) sb.append("[stage=$stage] ")
            sb.append(message)
            Log.d(TAG, sb.toString())
        }
    }

    fun i(message: String, sessionId: String = "", stage: String = "") {
        if (BuildConfig.DEBUG) {
            Log.i(TAG, buildMessage(message, sessionId, stage))
        }
    }

    fun w(message: String, sessionId: String = "", stage: String = "") {
        Log.w(TAG, buildMessage(message, sessionId, stage))
    }

    fun e(message: String, throwable: Throwable? = null, sessionId: String = "", stage: String = "") {
        val full = buildMessage(message, sessionId, stage)
        if (throwable != null) Log.e(TAG, full, throwable) else Log.e(TAG, full)
    }

    fun frame(frameNumber: Int, timestampUs: Long, sessionId: String = "") {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "[FRAME] session=$sessionId frame=$frameNumber timestamp=$timestampUs")
        }
    }

    fun reportCrash(sessionId: String, exception: Exception, stage: String) {
        val sb = StringBuilder()
        sb.append("=== CRASH REPORT ===")
        sb.append("\nSession ID: $sessionId")
        sb.append("\nStage: $stage")
        sb.append("\nException: ${exception.javaClass.simpleName}")
        sb.append("\nMessage: ${exception.message}")
        sb.append("\nStack Trace:\n")
        exception.stackTrace.forEach {
            sb.append("  at ${it.className}.${it.methodName}(${it.fileName}:${it.lineNumber})\n")
        }
        Log.e(TAG, sb.toString())
    }

    private fun buildMessage(message: String, sessionId: String, stage: String): String {
        val sb = StringBuilder()
        if (sessionId.isNotEmpty()) sb.append("[session=$sessionId] ")
        if (stage.isNotEmpty()) sb.append("[stage=$stage] ")
        sb.append(message)
        return sb.toString()
    }
}