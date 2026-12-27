package com.marsglorious.hashnote.data

/**
 * A note as the list shows it, read from its file: the title is the file name; tags, label, created
 * date (front matter `created:`) and the preview come from the text ([Hashtags], [previewOf]).
 * The modified time is the file's own time, so a file changed elsewhere is always noticed.
 */
fun extractMeta(path: String, parent: String, fileName: String, text: String, modifiedMillis: Long): Note {
    var label: String? = null
    val tags = mutableListOf<String>()
    var bodyStart = 0
    var createdMillis = 0L

    val trimmed = text.trimStart()
    if (trimmed.startsWith("---")) {
        val end = trimmed.substring(3).indexOf("---")
        if (end >= 0) {
            for (rawLine in trimmed.substring(3, 3 + end).lines()) {
                val line = rawLine.trim()
                stripKey(line, "tags")?.let { parseTagArray(it, tags) }
                stripKey(line, "label")?.let { label = it.trim('"') }
                stripKey(line, "created")?.let { v -> parseIsoDate(v)?.let { createdMillis = it } }
                // 'source' is shown as the label when there is no explicit label.
                stripKey(line, "source")?.trim('"')?.takeIf { it.isNotEmpty() && label == null }?.let { label = it }
            }
            bodyStart = text.length - trimmed.length + 3 + end + 3
        }
    }
    val body = text.substring(bodyStart.coerceAtMost(text.length)).trimStart()
    tags += Hashtags.find(body)
    return Note(
        path = path,
        parent = parent,
        title = titleFromFileName(fileName),
        preview = previewOf(body),
        modifiedMillis = modifiedMillis,
        createdMillis = createdMillis,
        tags = tags.toSortedSet().toList(),
        label = label,
    )
}

private fun stripKey(line: String, key: String): String? =
    if (line.startsWith("$key:")) line.substring(key.length + 1).trim() else null

private fun parseTagArray(v: String, out: MutableList<String>) {
    val inner = v.trim().trim('[').trim(']')
    for (raw in inner.split(',')) {
        val t = raw.trim().trim('"').trim('\'')
        if (t.isNotEmpty()) out.add(t)
    }
}

/** Parse a plain `YYYY-MM-DD` date to epoch millis (UTC midnight). Returns null if malformed. */
private fun parseIsoDate(s: String): Long? {
    val v = s.trim().trim('"').trim('\'')
    val parts = v.split('-')
    if (parts.size != 3) return null
    val year = parts[0].toLongOrNull() ?: return null
    val month = parts[1].toLongOrNull() ?: return null
    val day = parts[2].toLongOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || year < 1970 || year > 2999) return null
    var days = 0L
    for (y in 1970 until year) days += if (isLeap(y)) 366 else 365
    val dim = longArrayOf(31, if (isLeap(year)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
    for (m in 0 until (month - 1).toInt()) days += dim[m]
    days += day - 1
    return days * 86_400_000L
}

private fun isLeap(y: Long): Boolean = (y % 4 == 0L && y % 100 != 0L) || (y % 400 == 0L)

/** The one preview rule: the first three lines that are not blank, headings or tag lines, up to 180 characters. */
fun previewOf(body: String): String =
    body.lines()
        .filter { it.isNotBlank() && !Hashtags.isHeading(it) && !Hashtags.isTagLine(it) }
        .take(3)
        .joinToString(" ") { it.trim() }
        .take(180)
