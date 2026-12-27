package com.marsglorious.hashnote.data

/**
 * Automatic tags (docs/PLAN.md §6). They only run when the user leaves a note they edited, and
 * only change the note's last tag line (a line made only of hashtags). Nothing else in the note
 * changes, and tags the user typed or removed are respected.
 *
 * - Shape tags: one of #sentence / #line / #paragraph plus #short / #long. Kept up to date on
 *   notes that already have them and added to new notes. Deleting them stops them coming back.
 *   They are hidden from the tag chips and the picker.
 * - Quote tags: #quote and #AuthorName, for a quote attribution typed in this edit.
 */
object AutoTags {
    val STRUCTURE = listOf("sentence", "line", "paragraph")
    val SIZE = listOf("short", "long")
    /** All shape tags, lowercase. Hidden from the user's tag list. */
    val RESERVED: Set<String> = (STRUCTURE + SIZE).toSet()

    /** A note with more words than this is #long, otherwise #short. */
    private const val SHORT_MAX_WORDS = 200

    private val FRONTMATTER = Regex("""^\s*---.*?\n---\s*""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val WHITESPACE = Regex("""\s+""")
    private val SENTENCE_END = Regex("""[.!?]+""")

    /** The (structure, size) shape of a note body, or null when there is nothing to classify. */
    fun classify(body: String): Pair<String, String>? {
        val text = body.replace(FRONTMATTER, "").lines()
            .filterNot { it.isBlank() || Hashtags.isTagLine(it) }
            .joinToString("\n").trim()
        if (text.isBlank()) return null
        val words = WHITESPACE.split(text).count { it.isNotBlank() }
        val lines = text.lines().count { it.isNotBlank() }
        val sentences = SENTENCE_END.findAll(text).count().coerceAtLeast(1)
        val structure = when {
            lines >= 2 -> "paragraph"
            sentences <= 1 -> "sentence"
            else -> "line"
        }
        return structure to (if (words <= SHORT_MAX_WORDS) "short" else "long")
    }

    /**
     * The text to save when leaving a note the user edited. [opened] is the text the note had when
     * it was opened, [edited] what the user left it as.
     */
    fun apply(opened: String, edited: String, shapeTags: Boolean, isNew: Boolean): String {
        val lines = edited.split("\n").toMutableList()
        val at = tagLineIndex(lines)
        val tokens = if (at >= 0) lines[at].trim().split(WHITESPACE).toMutableList() else mutableListOf()

        fun isShape(t: String) = t.removePrefix("#").lowercase() in RESERVED
        val hadShape = tagLineIndex(opened.split("\n")).let { i -> i >= 0 && opened.split("\n")[i].trim().split(WHITESPACE).any(::isShape) }
        val hasShape = tokens.any(::isShape)
        val userRemovedShape = hadShape && !hasShape
        if (!shapeTags || hasShape) tokens.removeAll(::isShape)
        if (shapeTags && !userRemovedShape && (hadShape || hasShape || isNew)) {
            classify(edited)?.let { (structure, size) -> tokens += "#$structure"; tokens += "#$size" }
        }

        val present = Hashtags.find(edited).map { it.lowercase() }.toSet()
        val before = quoteTags(opened).map { it.lowercase() }.toSet()
        for (tag in quoteTags(edited)) {
            if (tag.lowercase() !in before && tag.lowercase() !in present) tokens += "#$tag"
        }

        val line = tokens.joinToString(" ")
        if (at >= 0) {
            if (line.trim() == lines[at].trim()) return edited
            if (line.isEmpty()) {   // drop the tag line and the blank lines that separated it
                while (lines.size > at) lines.removeAt(lines.lastIndex)
                while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
                return lines.joinToString("\n")
            }
            lines[at] = lines[at].takeWhile { it == ' ' || it == '\t' } + line
            return lines.joinToString("\n")
        }
        if (line.isEmpty()) return edited
        return when {
            edited.isEmpty() -> line
            edited.endsWith("\n\n") -> edited + line
            edited.endsWith("\n") -> edited + "\n" + line
            else -> edited + "\n\n" + line
        }
    }

    /** Index of the last non-blank line when it is a tag line outside a code block, else -1. */
    private fun tagLineIndex(lines: List<String>): Int {
        val last = lines.indexOfLast { it.isNotBlank() }
        if (last < 0 || !Hashtags.isTagLine(lines[last])) return -1
        val fences = lines.take(last).count { it.trimStart().startsWith("```") }
        return if (fences % 2 == 0) last else -1
    }

    // ── quote attributions: “…” - Author ─────────────────────────────────────

    private val QUOTE_AUTHOR = Regex(
        "[\"\u201c]([^\"\u201c\u201d]{2,}?)[\"\u201d][ \\t]*\\n?[ \\t]*[-\u2013\u2014][ \\t]*" +
            "([A-Z][a-zA-Z\u00c0-\u024f'.,\\-]*(?:[ \\t]+[A-Z][a-zA-Z\u00c0-\u024f'.,\\-]*){0,4})"
    )

    /** "#quote" plus one CamelCase author tag per attribution (`"…" - Name`) in [body], without '#'. */
    fun quoteTags(body: String): List<String> {
        val authors = QUOTE_AUTHOR.findAll(body)
            .map { it.groupValues[2].trim() }
            .filter { it.length >= 2 }
            .map { name -> name.split(WHITESPACE).joinToString("") { w -> w.filter { it.isLetterOrDigit() } } }
            .filter { it.isNotBlank() }
            .distinct().toList()
        return if (authors.isEmpty()) emptyList() else authors + "quote"
    }
}
