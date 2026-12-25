package com.astrlocal.ai.core

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.core.content.edit

/**
 * Remembers the last uncaught exception on disk so the next launch can show it.
 *
 * The phone this app is tested on has no adb attached, so without this the only thing a
 * user can report is "闪退" — with it, one tap copies a real stack trace.
 */
object CrashGuard {

    private const val PREFS = "astr_crash"
    private const val KEY = "pending"
    private const val FILE_NAME = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sb = StringBuilder()
                sb.append("时间: ")
                    .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date()))
                    .append('\n')
                sb.append("设备: ")
                    .append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    .append(" / Android ").append(Build.VERSION.RELEASE)
                    .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
                sb.append("线程: ").append(thread.name).append("\n")
                val trail = breadcrumbs(app)
                if (trail.isNotBlank()) {
                    sb.append("最近操作:\n").append(trail).append("\n\n")
                }
                sb.append(Log.getStackTraceString(error))
                File(app.filesDir, FILE_NAME).writeText(sb.toString())
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit { putBoolean(KEY, true) }
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Returns the previous crash trace once; call [clear] when the user dismisses it. */
    fun peek(context: Context): String? {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY, false)) return null
        return runCatching { File(app.filesDir, FILE_NAME).readText() }
            .getOrNull()
            ?: "（崩溃时未能写入日志文件）"
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit {putBoolean(KEY, false)}
    }

    private const val TRAIL_FILE = "breadcrumbs.txt"
    private const val TRAIL_MAX = 40

    /**
     * Cheap flight recorder: UI-level breadcrumbs ("打开 模型", "载入 xxx") so a report of
     * "打开模型页就闪退" points at the actual step even when the death is a native abort
     * or an LMK kill (both leave no Java stack).
     */
    fun note(context: Context, what: String) {
        runCatching {
            val app = context.applicationContext
            val file = File(app.filesDir, TRAIL_FILE)
            val line = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date()) + "  " + what
            val old = if (file.isFile) file.readLines() else emptyList()
            file.writeText((old + line).takeLast(TRAIL_MAX).joinToString("\n"))
        }
    }

    private fun breadcrumbs(app: Context): String = runCatching {
        File(app.filesDir, TRAIL_FILE).takeIf { it.isFile }?.readLines()
            ?.takeLast(12)?.joinToString("\n").orEmpty()
    }.getOrDefault("")
}
