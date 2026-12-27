package com.marsglorious.hashnote.data

/** One search result: where it ranks, and what to highlight in the list. */
data class SearchHit(
    val path: String,
    val score: Int,
    val titleHighlights: List<Int>,
    /** The list preview, or a snippet around the match when the preview does not contain it. */
    val preview: String,
    val previewHighlights: List<Int>,
)

/**
 * The one search rule (docs/PLAN.md §3). A note matches when it contains every word of the
 * query, anywhere, ignoring case. A word starting with '#' matches that tag exactly.
 * Score per word: title 100, tag 60, body 20.
 */
object NoteSearch {
    private val SPACES = Regex("\\s+")

    fun words(query: String): List<String> = query.trim().lowercase().split(SPACES).filter { it.isNotEmpty() }

    /** Score of a note for [words] (from [words]), or null when it does not contain every word. */
    fun score(words: List<String>, title: String, tags: List<String>, body: String): Int? {
        val t = title.lowercase()
        val b = body.lowercase()
        val tg = tags.map { it.lowercase() }
        var total = 0
        for (w in words) {
            if (w.length > 1 && w.startsWith("#")) {
                if (w.substring(1) !in tg) return null
                total += 60
                continue
            }
            var s = 0
            if (t.contains(w)) s += 100
            if (tg.any { it.contains(w) }) s += 60
            if (b.contains(w)) s += 20
            if (s == 0) return null
            total += s
        }
        return total
    }

    fun hit(words: List<String>, score: Int, path: String, title: String, preview: String, body: String): SearchHit {
        val texts = words.map { it.removePrefix("#").ifEmpty { it } }
        val inPreview = highlights(preview, texts)
        val (shown, shownHl) = if (inPreview.isNotEmpty() || body.isEmpty()) preview to inPreview
            else snippet(body, texts)
        return SearchHit(path, score, highlights(title, texts), shown, shownHl)
    }

    /** Character positions of every occurrence of every word in [text], ignoring case. */
    fun highlights(text: String, words: List<String>): List<Int> {
        val out = sortedSetOf<Int>()
        for (w in words) {
            if (w.isEmpty()) continue
            var from = 0
            while (true) {
                val i = text.indexOf(w, from, ignoreCase = true)
                if (i < 0) break
                for (k in w.indices) out += i + k
                from = i + w.length
            }
        }
        return out.toList()
    }

    /** About one line of [body] around the first match, on a single line, with its highlights. */
    private fun snippet(body: String, words: List<String>): Pair<String, List<Int>> {
        val first = words.mapNotNull { w -> body.indexOf(w, ignoreCase = true).takeIf { it >= 0 } }.minOrNull()
            ?: return "" to emptyList()
        val start = (first - 40).coerceAtLeast(0)
        val end = (first + 140).coerceAtMost(body.length)
        val text = (if (start > 0) "…" else "") + body.substring(start, end).replace('\n', ' ').replace('\r', ' ')
        return text to highlights(text, words)
    }
}
