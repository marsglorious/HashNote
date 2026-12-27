package com.marsglorious.hashnote.data

enum class NoteRating(val key: String, val displayName: String) {
    JUNK("junk", "Junk"),
    LOW("low", "Low"),
    MEDIUM("medium", "Medium"),
    GOOD("good", "Good");
    companion object {
        fun fromKey(key: String?): NoteRating? =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() }
    }
}

/** Inline/block formatting actions the editor toolbar can apply. */
enum class FormatKind {
    BOLD,
    ITALIC,
    UNDERLINE,
    STRIKE,
    CODE,
    BULLET_LIST,
    ORDERED_LIST,
}
