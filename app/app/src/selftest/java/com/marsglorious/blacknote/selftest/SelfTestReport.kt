package com.marsglorious.blacknote.selftest

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Status(val label: String) {
    PASS("PASS"),
    FAIL("FAIL"),
    /** A real, already-known app bug reproduced as expected. */
    KNOWN_BUG("KNOWN BUG"),
    /** A known bug that did NOT reproduce on this phone (fixed, or phone-specific). */
    KNOWN_BUG_NOT_SEEN("BUG NOT SEEN"),
    SKIP("SKIP"),
}

data class CaseResult(
    val group: String,
    val name: String,
    val status: Status,
    val ms: Double?,
    val detail: String = "",
)

/** One timing measurement for a given note count. */
data class TimingRow(val metric: String, val notes: Int, val value: String, val raw: Double)

data class Progress(val done: Int, val total: Int, val step: String)

class SelfTestReport(
    val startedAt: Long,
    val finishedAt: Long,
    val header: List<String>,
    val results: List<CaseResult>,
    val timings: List<TimingRow>,
    val cleanup: String,
) {
    fun count(s: Status) = results.count { it.status == s }

    val summary: String get() =
        "${count(Status.PASS)} passed, ${count(Status.FAIL)} failed, ${count(Status.KNOWN_BUG)} known bugs" +
            (if (count(Status.KNOWN_BUG_NOT_SEEN) > 0) ", ${count(Status.KNOWN_BUG_NOT_SEEN)} known bugs not seen" else "") +
            (if (count(Status.SKIP) > 0) ", ${count(Status.SKIP)} skipped" else "") +
            " in ${fmtDuration(finishedAt - startedAt)}"

    fun toText(): String = buildString {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        appendLine("HashNote self test — ${df.format(Date(startedAt))}")
        header.forEach { appendLine(it) }
        appendLine()
        appendLine("RESULT: $summary")
        appendLine("Cleanup: $cleanup")
        appendLine()

        val failed = results.filter { it.status == Status.FAIL }
        if (failed.isNotEmpty()) {
            appendLine("== FAILED (not expected) ==")
            failed.forEach { appendLine(line(it)); if (it.detail.isNotBlank()) appendLine("      ${it.detail}") }
            appendLine()
        }
        val known = results.filter { it.status == Status.KNOWN_BUG }
        if (known.isNotEmpty()) {
            appendLine("== KNOWN BUGS (reproduced on this phone) ==")
            known.forEach { appendLine(line(it)); if (it.detail.isNotBlank()) appendLine("      ${it.detail}") }
            appendLine()
        }
        val notSeen = results.filter { it.status == Status.KNOWN_BUG_NOT_SEEN }
        if (notSeen.isNotEmpty()) {
            appendLine("== KNOWN BUGS NOT SEEN on this phone ==")
            notSeen.forEach { appendLine(line(it)); if (it.detail.isNotBlank()) appendLine("      ${it.detail}") }
            appendLine()
        }

        if (timings.isNotEmpty()) {
            appendLine("== TIMINGS (median where repeated) ==")
            val sizes = timings.map { it.notes }.distinct().sorted()
            val metrics = timings.map { it.metric }.distinct()
            val w = metrics.maxOf { it.length }.coerceAtLeast(10)
            appendLine("  " + "".padEnd(w) + sizes.joinToString("") { "%14s".format("$it notes") })
            for (m in metrics) {
                append("  " + m.padEnd(w))
                for (n in sizes) append("%14s".format(timings.firstOrNull { it.metric == m && it.notes == n }?.value ?: "-"))
                appendLine()
            }
            appendLine()
        }

        appendLine("== ALL CHECKS ==")
        for ((group, rs) in results.groupBy { it.group }) {
            appendLine("[$group]")
            rs.forEach { r ->
                appendLine(line(r))
                if (r.detail.isNotBlank()) appendLine("      ${r.detail}")
            }
        }
    }

    private fun line(r: CaseResult): String {
        val t = r.ms?.let { "  (${fmtMs(it)})" } ?: ""
        return "  ${r.status.label.padEnd(12)} ${r.name}$t"
    }

    companion object {
        fun fmtMs(ms: Double): String = when {
            ms < 10 -> "%.1f ms".format(ms)
            ms < 10_000 -> "%.0f ms".format(ms)
            else -> "%.1f s".format(ms / 1000)
        }
        fun fmtDuration(ms: Long): String {
            val s = ms / 1000
            return if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s"
        }
    }
}
