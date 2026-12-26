package com.marsglorious.blacknote.viewmodel

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue

/**
 * Pure list-continuation logic, extracted from AppViewModel so it can be unit-tested
 * without an Android context.
 *
 * When the user presses Enter at the end of a list item, automatically start
 * the next item. On an empty item, pressing Enter exits the list instead.
 * Returns a modified TextFieldValue, or null if no list continuation applies.
 *
 * @param old   the body TextFieldValue before the keystroke
 * @param new   the body TextFieldValue after inserting the newline
 */
internal fun continueListInput(old: TextFieldValue, new: TextFieldValue): TextFieldValue? {
    if (!new.selection.collapsed) return null
    val cursor = new.selection.start
    if (cursor == 0 || new.text.getOrNull(cursor - 1) != '\n') return null
    // Only act on single-character insertions (the newline itself).
    if (new.text.length - old.text.length != 1) return null

    val lineEnd = cursor - 1
    val lineStart = (new.text.lastIndexOf('\n', lineEnd - 1) + 1).coerceAtLeast(0)
    val prevLine = new.text.substring(lineStart, lineEnd)

    // Bullet list: "- content"
    if (prevLine.startsWith("- ")) {
        val content = prevLine.removePrefix("- ")
        return if (content.isBlank()) {
            val text = new.text.substring(0, lineStart) + new.text.substring(cursor)
            TextFieldValue(text, TextRange(lineStart))
        } else {
            val text = new.text.substring(0, cursor) + "- " + new.text.substring(cursor)
            TextFieldValue(text, TextRange(cursor + 2))
        }
    }

    // Ordered list: "N. content"
    var k = 0
    while (k < prevLine.length && prevLine[k].isDigit()) k++
    if (k > 0 && prevLine.startsWith(". ", k)) {
        val num = prevLine.substring(0, k).toIntOrNull() ?: return null
        val content = prevLine.substring(k + 2)
        return if (content.isBlank()) {
            val text = new.text.substring(0, lineStart) + new.text.substring(cursor)
            TextFieldValue(text, TextRange(lineStart))
        } else {
            val marker = "${num + 1}. "
            val text = new.text.substring(0, cursor) + marker + new.text.substring(cursor)
            TextFieldValue(text, TextRange(cursor + marker.length))
        }
    }

    return null
}
