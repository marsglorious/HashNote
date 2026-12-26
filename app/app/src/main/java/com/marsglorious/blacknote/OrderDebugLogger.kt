package com.marsglorious.blacknote

import android.content.Context
import android.util.Log
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.viewmodel.SortMode
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Writes a snapshot of the note sort order after each loading phase so we can diagnose
 * why notes shuffle position between restarts.
 *
 * Phases logged per session: CACHE → REFRESH → ENRICH-DONE → SCAN-DONE (if scanner writes)
 * Between-session comparison: ENRICH-DONE of session N is saved to disk; on the next
 * session's CACHE load we compare and report whether the order changed across the restart.
 *
 * Output (app-private storage only — no public MediaStore writes):
 *   <filesDir>/order_debug.txt
 *   <externalFilesDir>/order_debug.txt
 */
object OrderDebugLogger {

    private const val TAG = "BNOrderDebug"
    private const val FILENAME = "order_debug.txt"
    private const val PREV_FP_FILENAME = "order_prev_fp.txt"  // persists across restarts
    private const val MAX_RUNS_TO_KEEP = 3
    private const val NOTES_PER_SNAPSHOT = 50

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)
    private val msDateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC)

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
        phaseLines.appendLine("=== RUN  ${dateFmt.format(Instant.now())} ===")
        phaseLines.appendLine()
    }

    fun snapshotCache(notes: List<Note>, sortMode: SortMode, pinned: Set<String>) {
        cacheFingerprint = fingerprint(notes)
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
        savePrevFingerprint(ctx, enrichFingerprint)
        flushRun(ctx)
    }

    /** Call if scanAndPatchQuoteTags actually wrote any files (pass null to skip). */
    fun snapshotScanDone(notes: List<Note>, sortMode: SortMode, pinned: Set<String>, ctx: Context) {
        val scanFp = fingerprint(notes)
        snapshot("SCAN-DONE", notes, sortMode, pinned)
        appendScanSection(ctx, scanFp)
    }

    // ── private ──────────────────────────────────────────────────────────────

    private fun snapshot(phase: String, notes: List<Note>, sortMode: SortMode, pinned: Set<String>) {
        if (!runStarted) return
        phaseLines.appendLine("--- $phase: ${notes.size} notes  sort=$sortMode  pinned=${pinned.size} ---")
        phaseLines.appendLine(
            "  %-3s  %-10s  %10s  %10s  %10s  %s"
                .format("#", "id", "disp", "created", "modified", "pinned")
        )
        notes.take(NOTES_PER_SNAPSHOT).forEachIndexed { i, n ->
            val disp  = msOrBlank(n.displayMillis)
            val cre   = msOrBlank(n.createdMillis)
            val mod   = msOrBlank(n.modifiedMillis)
            val pin   = if (n.path in pinned) "Y" else "-"
            // Stable id only. Titles and filenames stay out of the log file.
            val id = n.path.hashCode().toUInt().toString(16).padEnd(10)
            phaseLines.appendLine("  %-3d  %s  %10s  %10s  %10s  %s"
                .format(i + 1, id, disp, cre, mod, pin))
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
        }
    }

    private fun appendScanSection(ctx: Context, scanFp: String) {
        val scanText = phaseLines.substring(phaseLines.lastIndexOf("--- SCAN-DONE"))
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
                    val idx = text.lastIndexOf("ORDER CHANGED?")
                    val updated = if (idx >= 0) text.substring(0, idx) + scanText + "\n" + amendedSummary
                                 else text + scanText + "\n" + amendedSummary
                    f.writeText(updated)
                }
            }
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
        if (ms <= 0L) "    -     " else msDateFmt.format(Instant.ofEpochMilli(ms))

    private fun savePrevFingerprint(ctx: Context, fp: String) {
        runCatching { File(ctx.filesDir, PREV_FP_FILENAME).writeText(fp) }
    }

    private fun loadPrevFingerprint(ctx: Context): String {
        val f = File(ctx.filesDir, PREV_FP_FILENAME)
        return if (f.exists()) runCatching { f.readText().trim() }.getOrDefault("") else ""
    }
}
