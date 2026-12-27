package com.marsglorious.hashnote.data

data class Note(
    val path: String,
    val parent: String,
    val title: String,
    val preview: String,
    val modifiedMillis: Long,
    val createdMillis: Long,
    val tags: List<String>,
    val label: String?,
) {
    /** Date to show on cards — front-matter `created` or file birth time wins, else file mtime. */
    val displayMillis: Long get() = if (createdMillis > 0) createdMillis else modifiedMillis

    /** Rating derived from hashtags in the note body — whichever rating tag is present. */
    val rating: NoteRating? get() = tags.firstNotNullOfOrNull { NoteRating.fromKey(it) }

    /** True if this note belongs to a hashtag context — either explicit tag or parent folder name. */
    fun matchesContext(context: String): Boolean {
        val lc = context.lowercase()
        return tags.any { it.lowercase() == lc } ||
            parent.substringAfterLast('/').lowercase() == lc
    }
}

const val TRASH_FOLDER_NAME = "Trash"
const val TRASH_FOLDER_LEGACY = ".Trash"
