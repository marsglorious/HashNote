package com.marsglorious.hashnote

import android.database.sqlite.SQLiteDatabase
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.NoteSearch
import com.marsglorious.hashnote.data.SearchIndex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** SQLite-backed index tests — Robolectric required for Android SQLite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchIndexTest {

    private val dbFile: File by lazy { File.createTempFile("hn-index-${System.nanoTime()}", ".db").also { it.delete() } }

    @After fun cleanup() { dbFile.delete() }

    private fun note(path: String, title: String, preview: String = "", mtime: Long = 100L, tags: List<String> = emptyList()) =
        Note(path, "/n", title, preview, mtime, mtime, tags, null)

    private fun SearchIndex.paths(q: String) = buildList { candidates(NoteSearch.words(q)) { p, _, _ -> add(p) } }

    @Test
    fun upsertAllMoveDelete() {
        val idx = SearchIndex(dbFile.absolutePath)
        idx.upsert(note("/n/old.md", "old", "boring", 100L, listOf("x")), "boring body")
        idx.upsert(note("/n/new.md", "new", "zanzibar", 300L), "zanzibar deep in body")
        assertEquals(setOf("/n/old.md", "/n/new.md"), idx.all().map { it.path }.toSet())
        assertEquals("the stored preview and tags come back", "boring", idx.all().first { it.path == "/n/old.md" }.preview)
        assertEquals(listOf("x"), idx.all().first { it.path == "/n/old.md" }.tags)
        assertEquals(listOf("/n/new.md"), idx.paths("zanzibar"))

        idx.move("/n/new.md", "/n/Box/new.md", "/n/Box", "new")
        assertEquals(listOf("/n/Box/new.md"), idx.paths("zanzibar"))
        assertEquals(300L, idx.all().first { it.path == "/n/Box/new.md" }.modifiedMillis)

        idx.delete("/n/old.md")
        assertEquals(listOf("/n/Box/new.md"), idx.paths().toList())
    }

    @Test
    fun likePreFilter_escapesSpecialCharacters() {
        val idx = SearchIndex(dbFile.absolutePath)
        idx.upsert(note("/n/a.md", "50% done"), "half percent")
        idx.upsert(note("/n/b.md", "wild_card"), "underscore note")
        idx.upsert(note("/n/c.md", "unrelated"), "nothing here")
        assertEquals(listOf("/n/a.md"), idx.paths("%"))
        assertEquals(listOf("/n/b.md"), idx.paths("_"))
    }

    @Test
    fun anOlderIndexIsDroppedAndRebuilt() {
        SQLiteDatabase.openOrCreateDatabase(dbFile.absolutePath, null).use { db ->
            db.execSQL("CREATE TABLE notes (path TEXT PRIMARY KEY, parent TEXT, title TEXT, body TEXT, label TEXT, tags TEXT, modified INTEGER, created INTEGER, rating TEXT)")
            db.execSQL("INSERT INTO notes VALUES ('/n/a.md', '/n', 'a', 'body', NULL, '', 1, 1, NULL)")
        }
        val idx = SearchIndex(dbFile.absolutePath)
        assertTrue(idx.all().isEmpty())
        idx.upsert(note("/n/a.md", "a"), "body")
        assertEquals(1, idx.all().size)
    }
}
