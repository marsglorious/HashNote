package com.marsglorious.blacknote

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Writes any uncaught exception (and any explicitly reported error) to private app storage so
 * we can diagnose crashes without adb/logcat. Two copies are written:
 *   1. <filesDir>/crash.log       (internal — survives even if external is unavailable)
 *   2. <externalFilesDir>/crash.log (app-private external at
 *      /Android/data/com.marsglorious.blacknote/files/crash.log)
 *
 * Note: no public MediaStore writes — crash logs are kept in app-private storage only.
 */
object CrashReporter {
    private const val TAG = "BlackNoteCrash"
    private const val FILENAME = "crash.log"
    private val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneOffset.UTC)

    fun install(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try { writeReport(ctx, t.name, e, fatal = true) } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
    }

    fun report(ctx: Context, where: String, e: Throwable) {
        try { writeReport(ctx, where, e, fatal = false) } catch (_: Throwable) {}
        Log.e(TAG, "[$where] ${e.javaClass.simpleName}: ${e.message}", e)
    }

    /** Returns the contents of the most recent crash log, or null if none exists. */
    fun lastReport(ctx: Context): String? {
        val f = internalFile(ctx)
        return if (f.exists() && f.length() > 0) runCatching { f.readText() }.getOrNull() else null
    }

    fun clear(ctx: Context) {
        runCatching { internalFile(ctx).delete() }
        runCatching { externalFile(ctx)?.delete() }
    }

    private fun internalFile(ctx: Context) = File(ctx.filesDir, FILENAME)
    private fun externalFile(ctx: Context) = ctx.getExternalFilesDir(null)?.let { File(it, FILENAME) }

    private fun writeReport(ctx: Context, where: String, e: Throwable, fatal: Boolean) {
        val timestamp = FMT.format(Instant.now())
        val sw = StringWriter()
        PrintWriter(sw).use { pw ->
            pw.println("---- BlackNote ${if (fatal) "FATAL" else "soft"} @ $timestamp ----")
            pw.println("where: $where")
            pw.println("device: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, sdk ${android.os.Build.VERSION.SDK_INT}, abi ${android.os.Build.SUPPORTED_ABIS.joinToString(",")}")
            pw.println("error : ${e.javaClass.name}: ${e.message}")
            pw.println()
            e.printStackTrace(pw)
            var cause: Throwable? = e.cause
            while (cause != null) {
                pw.println("--- caused by ---")
                cause.printStackTrace(pw)
                cause = cause.cause
            }
        }
        val text = redactPaths(sw.toString())
        runCatching { internalFile(ctx).writeText(text) }
        runCatching { externalFile(ctx)?.writeText(text) }
        Log.e(TAG, text)
    }

    /** Drop absolute paths so a private crash log cannot carry note locations. */
    private fun redactPaths(text: String): String =
        text.replace(Regex("""/(?:[\w.\-]+/)*[\w.\-]+"""), "/…")
}
