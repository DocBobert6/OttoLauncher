package com.otto.launcher

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phone-only crash capture (P0.1): no bug report, no computer, no logcat
 * (an app cannot read logcat without ADB).
 *
 * [install] is called from [OttoApplication]'s init block — the first code
 * of ours that runs — so even a crash inside Application.onCreate or the
 * first UniFFI call in MainActivity is captured. On an uncaught exception
 * it writes the full stack trace + cause chain to a file, then chains to
 * the previous default handler so the process still dies normally.
 *
 * On the next launch MainActivity shows any pending crash file on screen
 * with a Share button, BEFORE making any Rust call — a startup crash would
 * otherwise kill the app again before the report could be seen or shared.
 *
 * The handler must never crash itself: every step is wrapped in try/catch.
 */
object CrashCapture {
    private const val TAG = "OttoCrash"
    private const val PREFIX = "otto-crash-"
    private const val SUFFIX = ".txt"
    private const val KEEP_NEWEST = 3

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                writeReport(context, thread, throwable)
            } catch (t: Throwable) {
                // Never let the handler itself throw.
                try {
                    Log.e(TAG, "failed to write crash report", t)
                } catch (_: Throwable) {
                }
            }
            try {
                previous?.uncaughtException(thread, throwable)
            } catch (_: Throwable) {
            }
            if (previous == null) {
                // No system handler to kill the process — do it ourselves so
                // the app does not limp on in a broken state.
                try {
                    android.os.Process.killProcess(android.os.Process.myPid())
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** Newest pending crash report, or null when there is none. */
    fun pendingFile(context: Context): File? {
        return try {
            listReports(context).maxByOrNull { it.lastModified() }
        } catch (_: Throwable) {
            null
        }
    }

    fun read(file: File): String {
        return try {
            file.readText()
        } catch (_: Throwable) {
            ""
        }
    }

    fun delete(file: File) {
        try {
            file.delete()
        } catch (_: Throwable) {
        }
    }

    private fun listReports(context: Context): List<File> {
        val dirs = listOfNotNull(
            runCatching { context.getExternalFilesDir(null) }.getOrNull(),
            runCatching { context.filesDir }.getOrNull(),
        )
        return dirs.flatMap { dir ->
            dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(SUFFIX) }
                ?.toList().orEmpty()
        }
    }

    private fun writeReport(context: Context, thread: Thread, throwable: Throwable) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val dir = runCatching { context.getExternalFilesDir(null) }.getOrNull()
            ?: context.filesDir
        val file = File(dir, "$PREFIX$stamp$SUFFIX")

        val sw = StringWriter()
        val pw = PrintWriter(sw)
        pw.println("Otto Launcher crash report")
        pw.println("time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        pw.println("app: com.otto.launcher ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        pw.println("device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
        pw.println("thread: ${thread.name}")
        pw.println()
        throwable.printStackTrace(pw)
        pw.flush()
        file.writeText(sw.toString())

        // Keep only the newest few reports; never fail the write over this.
        try {
            listReports(context)
                .sortedByDescending { it.lastModified() }
                .drop(KEEP_NEWEST)
                .forEach { it.delete() }
        } catch (_: Throwable) {
        }
    }
}
