package com.marsglorious.hashnote.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase

/**
 * The search index and start-up cache (docs/PLAN.md §1, §5): one row per note, built from the
 * note files and rebuilt whenever its layout changes. It never holds anything that is not in
 * the files. `modified` is the file's own time, so a file changed elsewhere is noticed.
 * All access is serialised.
 */
class SearchIndex(dbPath: String) {

    private val db: SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(dbPath, null)

    init {
        if (db.version != VERSION) {
            db.execSQL("DROP TABLE IF EXISTS notes")
            db.version = VERSION
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notes (
                path     TEXT PRIMARY KEY,
                parent   TEXT,
                title    TEXT,
                body     TEXT,
                preview  TEXT,
                label    TEXT,
                tags     TEXT,
                modified INTEGER,
                created  INTEGER
            )
            """.trimIndent()
        )
    }

    @Synchronized
    fun upsert(note: Note, body: String) {
        val values = ContentValues().apply {
            put("path", note.path)
            put("parent", note.parent)
            put("title", note.title)
            put("body", body)
            put("preview", note.preview)
            put("label", note.label)
            put("tags", note.tags.joinToString(" "))
            put("modified", note.modifiedMillis)
            put("created", note.createdMillis)
        }
        db.replace("notes", null, values)
    }

    /** A note moved or was renamed: keep its row (body, dates) under the new path. */
    @Synchronized
    fun move(from: String, to: String, parent: String, title: String) {
        val values = ContentValues().apply { put("path", to); put("parent", parent); put("title", title) }
        db.delete("notes", "path = ?", arrayOf(to))
        db.update("notes", values, "path = ?", arrayOf(from))
    }

    @Synchronized
    fun delete(path: String) {
        db.delete("notes", "path = ?", arrayOf(path))
    }

    /** Every note, for the instant list at start-up. */
    @Synchronized
    fun all(): List<Note> =
        db.rawQuery("SELECT path, parent, title, preview, modified, created, tags, label FROM notes", null).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    Note(
                        path = c.getString(0) ?: "", parent = c.getString(1) ?: "", title = c.getString(2) ?: "",
                        preview = c.getString(3) ?: "", modifiedMillis = c.getLong(4), createdMillis = c.getLong(5),
                        tags = splitTags(c.getString(6)), label = c.getString(7),
                    )
                )
            }
        }

    @Synchronized
    fun paths(): List<String> =
        db.rawQuery("SELECT path FROM notes", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /**
     * Hand every note that could contain all [words] to [each] (path, tags, body). The SQL LIKE
     * filter is only a cheap pre-filter for plain-ASCII words (SQLite folds only ASCII case);
     * the caller applies the real rule, [NoteSearch.score].
     */
    @Synchronized
    fun candidates(words: List<String>, each: (path: String, tags: List<String>, body: String) -> Unit) {
        fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        val ascii = words.map { it.removePrefix("#") }.filter { w -> w.isNotEmpty() && w.all { it.code < 128 } }
        val where = if (ascii.isEmpty()) "" else "WHERE " + ascii.joinToString(" AND ") {
            "(title LIKE ? ESCAPE '\\' OR tags LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\')"
        }
        val params = ascii.flatMap { w -> List(3) { "%${escapeLike(w)}%" } }.toTypedArray()
        db.rawQuery("SELECT path, tags, body FROM notes $where", params).use { c ->
            while (c.moveToNext()) each(c.getString(0) ?: "", splitTags(c.getString(1)), c.getString(2) ?: "")
        }
    }

    /** Close the connection (tests and the self-test app open many short-lived indexes). */
    @Synchronized
    fun close() { db.close() }

    private fun splitTags(joined: String?): List<String> =
        joined?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()

    private companion object {
        /** Bump when the table changes; the index is then rebuilt from the files. */
        const val VERSION = 2
    }
}
