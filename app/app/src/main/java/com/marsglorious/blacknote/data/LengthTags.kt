package com.marsglorious.blacknote.data

/**
 * Reserved "shape" hashtags computed automatically from a note's content — never typed by the
 * user. Each note gets exactly two: one STRUCTURE tag (#sentence / #line / #paragraph) and one
 * SIZE tag (#short / #long). They're stored in the note body like ratings, kept in sync on
 * close and by a startup pass, and hidden from the user-facing hashtag list/picker.
 *
 * Thresholds are constants so the classification is trivially tunable in one place.
 */
object LengthTags {
    val STRUCTURE = listOf("sentence", "line", "paragraph")
    val SIZE = listOf("short", "long")
    /** All reserved keys, lowercase. Used to hide these from the user hashtag list. */
    val RESERVED: Set<String> = (STRUCTURE + SIZE).toSet()

    /** A note with more words than this is #long, otherwise #short. */
    private const val SHORT_MAX_WORDS = 200

    private val FRONTMATTER = Regex("""^\s*---.*?\n---\s*""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val HASHTAG_ONLY_LINE = Regex("""^\s*(#[A-Za-z][A-Za-z0-9_/-]*\s*)+$""")
    private val WHITESPACE = Regex("""\s+""")
    private val SENTENCE_END = Regex("""[.!?]+""")
    // Any reserved shape tag as a standalone token (word-boundary guarded, case-insensitive).
    private val RESERVED_TOKEN = Regex(
        """(?<![A-Za-z0-9_/-])#(${(STRUCTURE + SIZE).joinToString("|")})(?![A-Za-z0-9_/-])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The (structure, size) tags for a note body, or null when there's nothing to classify
     * (empty once frontmatter and hashtag-only lines are removed).
     */
    fun classify(body: String): Pair<String, String>? {
        val text = contentOnly(body)
        if (text.isBlank()) return null
        val words = WHITESPACE.split(text).count { it.isNotBlank() }
        val lines = text.lines().count { it.isNotBlank() }
        val sentences = SENTENCE_END.findAll(text).count().coerceAtLeast(1)
        val structure = when {
            lines >= 2     -> "paragraph"  // spans multiple lines
            sentences <= 1 -> "sentence"   // one line, one sentence
            else           -> "line"       // one line, multiple sentences
        }
        val size = if (words <= SHORT_MAX_WORDS) "short" else "long"
        return structure to size
    }

    /**
     * Strip all reserved shape tags from [text], then (when [enabled]) append the freshly
     * computed pair. With [enabled] = false this just removes them — used when the feature is
     * turned off. Removing-then-appending is also how wrong tags get corrected.
     */
    fun apply(text: String, enabled: Boolean): String {
        val withoutTags = text.replace(RESERVED_TOKEN, "")
            .lines().joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trimEnd()
        if (!enabled) return withoutTags
        val cls = classify(withoutTags) ?: return withoutTags
        val line = "#${cls.first} #${cls.second}"
        return if (withoutTags.isEmpty()) line else "$withoutTags\n\n$line"
    }

    private fun contentOnly(body: String): String =
        body.replace(FRONTMATTER, "")
            .lines()
            .filterNot { it.isBlank() || HASHTAG_ONLY_LINE.matches(it) }
            .joinToString("\n")
            .trim()
}
