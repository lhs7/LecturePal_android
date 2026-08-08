package com.lecturepal.app.core

import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import javax.inject.Inject
import javax.inject.Singleton
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@RequiresApi(Build.VERSION_CODES.Q)
@Singleton
class CrashHandler @Inject constructor(
    private val context: Context
) : Thread.UncaughtExceptionHandler {

    private val FILE_NAME_PREFIX = "crash_"
    private val FILE_NAME_SUFFIX = ".log"

    private var defaultHandler: Thread.UncaughtExceptionHandler? = null

    fun register() {
        defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(this)
    }

    override fun uncaughtException(thread: Thread, exception: Throwable) {
        LogTrack.e("Uncaught exception in thread: ${thread.name}", exception)

        val crashInfo = buildCrashInfo(exception)
        saveCrashLog(crashInfo)

        defaultHandler?.uncaughtException(thread, exception)

        Process.killProcess(Process.myPid())
        System.exit(1)
    }

    private fun buildCrashInfo(exception: Throwable): String {
        val sb = StringBuilder()
        sb.append("=== CRASH REPORT ===\n")
        sb.append("Time: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())}\n")
        sb.append("Device: ${android.os.Build.MODEL}\n")
        sb.append("OS Version: ${Build.VERSION.RELEASE}\n")
        sb.append("SDK Version: ${Build.VERSION.SDK_INT}\n")
        sb.append("Thread: ${Thread.currentThread().name}\n")
        sb.append("Exception: ${exception.javaClass.name}\n")
        sb.append("Message: ${exception.message}\n")
        sb.append("\nStack Trace:\n")

        val sw = StringWriter()
        val pw = PrintWriter(sw)
        exception.printStackTrace(pw)
        sb.append(sw.toString())

        return sb.toString()
    }

    private fun saveCrashLog(crashInfo: String) {
        try {
            val fileName = "${FILE_NAME_PREFIX}${System.currentTimeMillis()}${FILE_NAME_SUFFIX}"
            val logFile = context.filesDir.resolve("crashes").apply { mkdirs() }.resolve(fileName)
            logFile.writeText(crashInfo)
        } catch (e: Exception) {
            LogTrack.e("Failed to save crash log", e)
        }
    }

    fun getPendingCrashLog(): String? {
        return try {
            val crashDir = context.filesDir.resolve("crashes")
            val crashFiles = crashDir.listFiles()?.sortedByDescending { it.lastModified() }
            crashFiles?.firstOrNull()?.readText()
        } catch (e: Exception) {
            LogTrack.e("Failed to read crash log", e)
            null
        }
    }

    fun clearCrashLogs() {
        try {
            val crashDir = context.filesDir.resolve("crashes")
            crashDir.listFiles()?.forEach { it.delete() }
        } catch (e: Exception) {
            LogTrack.e("Failed to clear crash logs", e)
        }
    }
}
