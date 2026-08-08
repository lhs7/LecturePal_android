package com.lecturepal.app.core

import android.util.Log
import com.lecturepal.BuildConfig

object LogTrack {

    private const val TAG = "LecturePal_DEBUG"

    fun d(message: String, sessionId: String = "", stage: String = "") {
        if (BuildConfig.DEBUG) {
            val fullMessage = buildMessage(message, sessionId, stage)
            Log.d(TAG, fullMessage)
        }
    }

    fun i(message: String, sessionId: String = "", stage: String = "") {
        if (BuildConfig.DEBUG) {
            val fullMessage = buildMessage(message, sessionId, stage)
            Log.i(TAG, fullMessage)
        }
    }

    fun w(message: String, sessionId: String = "", stage: String = "") {
        val fullMessage = buildMessage(message, sessionId, stage)
        Log.w(TAG, fullMessage)
    }

    fun e(message: String, throwable: Throwable? = null, sessionId: String = "", stage: String = "") {
        val fullMessage = buildMessage(message, sessionId, stage)
        if (throwable != null) {
            Log.e(TAG, fullMessage, throwable)
        } else {
            Log.e(TAG, fullMessage)
        }
    }

    fun frame(frameNumber: Int, timestampUs: Long, sessionId: String = "") {
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "[FRAME] session=$sessionId frame=$frameNumber timestamp=$timestampUs")
        }
    }

    private fun buildMessage(message: String, sessionId: String, stage: String): String {
        val sb = StringBuilder()
        if (sessionId.isNotEmpty()) {
            sb.append("[session=$sessionId] ")
        }
        if (stage.isNotEmpty()) {
            sb.append("[stage=$stage] ")
        }
        sb.append(message)
        return sb.toString()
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
}