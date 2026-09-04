package com.marsglorious.blacknote

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.viewmodel.SortMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes a snapshot of the note sort order after each loading phase so we can diagnose
 * why notes shuffle position between restarts.
 *
 * Phases logged per session: CACHE → REFRESH → ENRICH-DONE → SCAN-DONE (if scanner writes)
 * Between-session comparison: ENRICH-DONE of session N is saved to disk; on the next
 * session's CACHE load we compare and report whether the order changed across the restart.
 *
 * Output: /Android/data/com.marsglorious.blacknote/files/order_debug.txt
 *         /sdcard/Download/blacknote-order-debug.txt  (public, easy to access)
 */
object OrderDebugLogger {

    private const val TAG = "BNOrderDebug"
    private const val FILENAME = "order_debug.txt"
    private const val PUBLIC_FILENAME = "blacknote-order-debug.txt"
    private const val PREV_FP_FILENAME = "order_prev_fp.txt"  // persists across restarts
    private const val MAX_RUNS_TO_KEEP = 3
    private const val NOTES_PER_SNAPSHOT = 50

    private val dateFmt   = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private val msDateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    private val phaseLines      = StringBuilder()
    private var runStarted      = false
    private var cacheFingerprint   = ""
    private var refreshFingerprint = ""
    private var enrichFingerprint  = ""

    fun startRun(ctx: Context) {
        phaseLines.clear()
        runStarted = true
        cacheFingerprint   = ""
        refreshFingerprint = ""
        enrichFingerprint  = ""
        phaseLines.appendLine("=== RUN  ${dateFmt.format(Date())} ===")
        phaseLines.appendLine()
    }

    fun snapshotCache(notes: List<Note>, sortMode: SortMode, pinned: Set<String>) {
        cacheFingerprint = fingerprint(notes)
        // Between-session comparison: compare this CACHE against previous session's ENRICH-DONE.
        // The previous fingerprint was saved to disk at the end of the last run.
        snapshot("CACHE", notes, sortMode, pinned)
    }

    fun snapshotCacheBetweenSession(notes: List<Note>, ctx: Context) {
        val prevFp = loadPrevFingerprint(ctx)
        if (prevFp.isNotEmpty()) {
            phaseLines.appendLine("BETWEEN-SESSION (prev ENRICH-DONE → this CACHE): ${changed(prevFp, cacheFingerprint)}")
            if (prevFp != cacheFingerprint) {
                phaseLines.appendLine("  prev fp: $prevFp")
                phaseLines.appendLine("  curr fp: $cacheFingerprint")
            }
            phaseLines.appendLine()
        } else {
            phaseLines.appendLine("BETWEEN-SESSION: no previous fingerprint saved (first run with this logger)")
            phaseLines.appendLine()
        }
    }

    fun snapshotRefresh(notes: List<Note>, sortMode: SortMode, pinned: Set<String>) {
        refreshFingerprint = fingerprint(notes)
        snapshot("REFRESH", notes, sortMode, pinned)
    }

    fun snapshotEnrichDone(notes: List<Note>, sortMode: SortMode, pinned: Set<String>, ctx: Context) {
        enrichFingerprint = fingerprint(notes)
        snapshot("ENRICH-DONE", notes, sortMode, pinned)
        appendChangeSummary(cacheFingerprint, refreshFingerprint, enrichFingerprint, scanFp = null)
        // Persist fingerprint so the next session can compare against it.
        savePrevFingerprint(ctx, enrichFingerprint)
        flushRun(ctx)
    }

    /** Call if scanAndPatchQuoteTags actually wrote any files (pass null to skip). */
    fun snapshotScanDone(notes: List<Note>, sortMode: SortMode, pinned: Set<String>, ctx: Context) {
        val scanFp = fingerprint(notes)
        snapshot("SCAN-DONE", notes, sortMode, pinned)
        // Re-open the file and append this section (flushRun already wrote through ENRICH-DONE).
        appendScanSection(ctx, scanFp)
    }

    // ── private ──────────────────────────────────────────────────────────────

    private fun snapshot(phase: String, notes: List<Note>, sortMode: SortMode, pinned: Set<String>) {
        if (!runStarted) return
        phaseLines.appendLine("--- $phase: ${notes.size} notes  sort=$sortMode  pinned=${pinned.size} ---")
        phaseLines.appendLine(
            "  %-3s  %-40s  %10s  %10s  %10s  %-6s  path"
                .format("#", "title", "disp", "created", "modified", "pinned")
        )
        notes.take(NOTES_PER_SNAPSHOT).forEachIndexed { i, n ->
            val title = n.title.take(40).padEnd(40)
            val disp  = msOrBlank(n.displayMillis)
            val cre   = msOrBlank(n.createdMillis)
            val mod   = msOrBlank(n.modifiedMillis)
            val pin   = if (n.path in pinned) "  Y   " else "  -   "
            val base  = n.path.substringAfterLast('/')
            phaseLines.appendLine("  %-3d  %-40s  %10s  %10s  %10s%s%s"
                .format(i + 1, title, disp, cre, mod, pin, base))
        }
        phaseLines.appendLine()
        Log.d(TAG, "$phase snapshot taken (${notes.size} notes, fp=${fingerprint(notes)})")
    }

    private fun appendChangeSummary(cacheFp: String, refreshFp: String, enrichFp: String, scanFp: String?) {
        phaseLines.appendLine("ORDER CHANGED?")
        phaseLines.appendLine("  cache → refresh   : ${changed(cacheFp, refreshFp)}")
        phaseLines.appendLine("  refresh → enrich  : ${changed(refreshFp, enrichFp)}")
        if (scanFp != null) {
            phaseLines.appendLine("  enrich → scan     : ${changed(enrichFp, scanFp)}")
        }
        phaseLines.appendLine()
    }

    private fun flushRun(ctx: Context) {
        val runText = phaseLines.toString()
        runStarted = false

        // A diagnostic logger must never crash a hot path. Guard every context access:
        // ctx.filesDir throws if the Context has no attached base (e.g. under unit tests).
        runCatching {
            val internal = File(ctx.filesDir, FILENAME)
            val external = ctx.getExternalFilesDir(null)?.let { File(it, FILENAME) }

            for (f in listOfNotNull(internal, external)) {
                runCatching {
                    val existing = if (f.exists()) f.readText() else ""
                    val trimmed  = trimToLastNRuns(existing, MAX_RUNS_TO_KEEP - 1)
                    f.writeText(trimmed + runText)
                }
            }
            runCatching { writePublicDownload(ctx, buildReadableFile(internal)) }
        }
    }

    private fun appendScanSection(ctx: Context, scanFp: String) {
        val scanText = phaseLines.substring(phaseLines.lastIndexOf("--- SCAN-DONE"))
        // Guard every context access — see flushRun. ctx.filesDir throws on a base-less Context.
        runCatching {
            val internal = File(ctx.filesDir, FILENAME)
            val external = ctx.getExternalFilesDir(null)?.let { File(it, FILENAME) }
            val amendedSummary = buildString {
                appendLine("ORDER CHANGED?")
                appendLine("  cache → refresh   : ${changed(cacheFingerprint, refreshFingerprint)}")
                appendLine("  refresh → enrich  : ${changed(refreshFingerprint, enrichFingerprint)}")
                appendLine("  enrich → scan     : ${changed(enrichFingerprint, scanFp)}")
                appendLine()
            }
            for (f in listOfNotNull(internal, external)) {
                runCatching {
                    val text = f.readText()
                    // Replace the ORDER CHANGED block that was written without scan info.
                    val idx = text.lastIndexOf("ORDER CHANGED?")
                    val updated = if (idx >= 0) text.substring(0, idx) + scanText + "\n" + amendedSummary
                                 else text + scanText + "\n" + amendedSummary
                    f.writeText(updated)
                }
            }
            runCatching { writePublicDownload(ctx, buildReadableFile(internal)) }
        }
        savePrevFingerprint(ctx, scanFp)
    }

    private fun trimToLastNRuns(text: String, keep: Int): String {
        if (keep <= 0) return ""
        val marker = "=== RUN "
        val indices = mutableListOf<Int>()
        var search = 0
        while (true) {
            val idx = text.indexOf(marker, search)
            if (idx < 0) break
            indices.add(idx)
            search = idx + marker.length
        }
        return if (indices.size <= keep) text else text.substring(indices[indices.size - keep])
    }

    private fun buildReadableFile(f: File?): String =
        f?.let { runCatching { it.readText() }.getOrNull() } ?: "(no internal file)"

    /**
     * Fingerprint covering the FULL sorted list (not just the top 20).
     * Uses a two-pass hash: first hash all (path + displayMillis) pairs, then hash the
     * running hash itself so insertion/deletion anywhere in the list is detectable.
     */
    private fun fingerprint(notes: List<Note>): String {
        var h = 1L
        for (n in notes) {
            h = h * 31 + (n.path + "@" + n.displayMillis).hashCode().toLong()
        }
        return h.toString(16)
    }

    private fun changed(a: String, b: String): String =
        if (a == b || a.isEmpty() || b.isEmpty()) "NO (same order)" else "YES  ← ORDER SHIFTED"

    private fun msOrBlank(ms: Long): String =
        if (ms <= 0L) "    -     " else msDateFmt.format(Date(ms))

    // ── persistent fingerprint across sessions ────────────────────────────────

    private fun savePrevFingerprint(ctx: Context, fp: String) {
        runCatching { File(ctx.filesDir, PREV_FP_FILENAME).writeText(fp) }
    }

    private fun loadPrevFingerprint(ctx: Context): String {
        val f = File(ctx.filesDir, PREV_FP_FILENAME)
        return if (f.exists()) runCatching { f.readText().trim() }.getOrDefault("") else ""
    }

    // ── public download ───────────────────────────────────────────────────────

    private fun writePublicDownload(ctx: Context, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            runCatching {
                resolver.delete(collection, "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(PUBLIC_FILENAME))
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, PUBLIC_FILENAME)
                put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(collection, values) ?: return
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            File(dir, PUBLIC_FILENAME).writeText(text)
        }
    }
}
