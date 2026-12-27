package com.marsglorious.hashnote.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/**
 * Persistent note index + startup cache, backed by Android's bundled SQLite. Kotlin port of
 * the former Rust `index.rs` (which used rusqlite + FTS5). Search is scored in Kotlin over
 * the stored bodies rather than via FTS, so there are no SQLite-version / FTS availability
 * concerns across Android releases — for a personal note corpus this is instant.
 *
 * All access is serialised (`@Synchronized`); SQLiteDatabase is itself thread-safe, but this
 * mirrors the single-connection mutex the Rust version used and keeps [retain] atomic.
 */
class SearchIndex(dbPath: String) {

    private val db: SQLiteDatabase =
        SQLiteDatabase.openOrCreateDatabase(dbPath, null)

    init {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notes (
                path     TEXT PRIMARY KEY,
                parent   TEXT,
                title    TEXT,
                body     TEXT,
                label    TEXT,
                tags     TEXT,
                modified INTEGER,
                created  INTEGER,
                rating   TEXT
            )
            """.trimIndent()
        )
        // Migrate existing databases that predate the rating column.
        runCatching { db.execSQL("ALTER TABLE notes ADD COLUMN rating TEXT") }
    }

    @Synchronized
    fun upsert(
        path: String,
        parent: String,
        title: String,
        body: String,
        label: String?,
        tags: List<String>,
        modifiedMillis: Long,
        createdMillis: Long,
    ) {
        val values = ContentValues().apply {
            put("path", path)
            put("parent", parent)
            put("title", title)
            put("body", body)
            put("label", label)
            put("tags", tags.joinToString(" "))
            put("modified", modifiedMillis)
            put("created", createdMillis)
        }
        db.replace("notes", null, values) // INSERT OR REPLACE keyed on path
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

    /** Cache read for instant startup: newest first (front-matter `created` wins, else mtime). */
    @Synchronized
    fun allSorted(limit: UInt): List<NoteMeta> {
        db.rawQuery(
            "SELECT path, parent, title, substr(body, 1, 180), modified, created, tags, label " +
                "FROM notes ORDER BY COALESCE(NULLIF(created, 0), modified) DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            return buildList { while (c.moveToNext()) add(readMeta(c)) }
        }
    }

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

    /** Drop every note whose path isn't in [alivePaths] — keeps the index in sync with disk. */
    @Synchronized
    fun retain(alivePaths: List<String>) {
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS keep(path TEXT PRIMARY KEY)")
        db.execSQL("DELETE FROM keep")
        db.beginTransaction()
        try {
            val stmt = db.compileStatement("INSERT OR IGNORE INTO keep(path) VALUES (?)")
            for (p in alivePaths) {
                stmt.bindString(1, p)
                stmt.executeInsert()
                stmt.clearBindings()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        db.delete("notes", "path NOT IN (SELECT path FROM keep)", null)
    }

    /** Close the connection (tests and the self-test app open many short-lived indexes). */
    @Synchronized
    fun close() { db.close() }

    // Column order: path, parent, title, preview, modified, created, tags, label
    private fun readMeta(c: Cursor) = NoteMeta(
        path = c.getString(0) ?: "",
        parent = c.getString(1) ?: "",
        title = c.getString(2) ?: "",
        preview = c.getString(3) ?: "",
        modifiedMillis = c.getLong(4),
        createdMillis = c.getLong(5),
        tags = splitTags(c.getString(6)),
        label = c.getString(7),
    )

    private fun splitTags(joined: String?): List<String> =
        joined?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()
}
