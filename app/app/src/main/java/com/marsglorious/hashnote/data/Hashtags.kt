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

    /** A Markdown heading: 1–6 '#' then a space. */
    fun isHeading(line: String): Boolean {
        val s = line.trimStart()
        val hashes = s.takeWhile { it == '#' }.length
        return hashes in 1..6 && s.length > hashes && s[hashes] == ' '
    }
}
