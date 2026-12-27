package com.marsglorious.hashnote.data

/**
 * The one hashtag pattern (docs/PLAN.md §6), used by the list, the index, the editor colouring,
 * the picker and the automatic tags: '#' then letters or digits in any script, '_', '-', '/';
 * not right after a word character or another '#'; not all digits ("#1"); not in a "# Heading".
 */
object Hashtags {
    val REGEX = Regex("""(?<![\p{L}\p{N}_/#-])#([\p{L}\p{N}_][\p{L}\p{N}_/-]*)""")
    private val SPACES = Regex("\\s+")

    /** Tag matches in one line (empty for a Markdown heading line). */
    fun inLine(line: String): Sequence<MatchResult> =
        if (isHeading(line)) emptySequence()
        else REGEX.findAll(line).filterNot { m -> m.groupValues[1].all { it.isDigit() } }

    /** Every tag in [text], without '#', in order of appearance (duplicates kept). */
    fun find(text: String): List<String> = text.lines().flatMap { line -> inLine(line).map { it.groupValues[1] }.toList() }

    /** A line made only of hashtags, like "#garden #home". */
    fun isTagLine(line: String): Boolean {
        val tokens = line.trim().split(SPACES).filter { it.isNotEmpty() }
        return tokens.isNotEmpty() && tokens.all { t -> inLine(t).singleOrNull()?.value == t }
    }

    /** Add "#[tag]" to the last tag line, or as a new tag line at the end. Nothing else changes. */
    fun append(text: String, tag: String): String {
        val lines = text.split("\n")
        val last = lines.indexOfLast { it.isNotBlank() }
        if (last >= 0 && isTagLine(lines[last])) {
            return (lines.take(last) + (lines[last].trimEnd() + " #$tag") + lines.drop(last + 1)).joinToString("\n")
        }
        return when {
            text.isBlank() -> "#$tag"
            text.endsWith("\n\n") -> "$text#$tag"
            text.endsWith("\n") -> "$text\n#$tag"
            else -> "$text\n\n#$tag"
        }
    }

    /**
     * Remove every "#tag" in [tags] (exact, ignoring case). Only lines that held one change; a line
     * left empty is dropped, and so are blank lines left at the end by that.
     */
    fun remove(text: String, tags: Collection<String>): String {
        val wanted = tags.map { it.lowercase() }.toSet()
        val lines = text.split("\n").toMutableList()
        var droppedAtEnd = false
        for (i in lines.indices.reversed()) {
            val line = lines[i]
            val hits = inLine(line).filter { it.groupValues[1].lowercase() in wanted }.toList()
            if (hits.isEmpty()) continue
            val sb = StringBuilder(line)
            for (m in hits.reversed()) sb.delete(m.range.first, m.range.last + 1)
            val cleaned = sb.toString().replace(Regex("(?<=\\S) {2,}(?=\\S)"), " ").trimEnd()
            if (cleaned.isBlank()) { lines.removeAt(i); if (lines.drop(i).all { it.isBlank() }) droppedAtEnd = true }
            else lines[i] = if (line.isBlank()) cleaned else line.takeWhile { it == ' ' || it == '\t' } + cleaned.trimStart()
        }
        if (droppedAtEnd) while (lines.size > 1 && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        return lines.joinToString("\n")
    }

    /** A Markdown heading: 1–6 '#' then a space. */
    fun isHeading(line: String): Boolean {
        val s = line.trimStart()
        val hashes = s.takeWhile { it == '#' }.length
        return hashes in 1..6 && s.length > hashes && s[hashes] == ' '
    }
}
