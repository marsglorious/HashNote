package com.marsglorious.blacknote

import com.marsglorious.blacknote.data.SearchIndex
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

    private val dbFile: File by lazy {
        File.createTempFile("bn-index-${System.nanoTime()}", ".db").also { it.delete() }
    }

    @After fun cleanup() { dbFile.delete() }

    @Test
    fun upsertAllSortedQueryDeleteRetain() {
        val idx = SearchIndex(dbFile.absolutePath)
        idx.upsert("/n/old.md", "/n", "Old Note", "boring body", null, listOf("x"), 100L, 0L)
        idx.upsert("/n/new.md", "/n", "New Note", "zanzibar deep in body", "Src", listOf("y"), 300L, 0L)

        val all = idx.allSorted(10u)
        assertEquals(listOf("/n/new.md", "/n/old.md"), all.map { it.path })

        val hits = idx.query("zanzibar", 10u)
        assertEquals(1, hits.size)
        assertEquals("/n/new.md", hits[0].path)

        idx.upsert("/n/old.md", "/n", "Old Note v2", "updated", null, emptyList(), 400L, 0L)
        assertEquals(2, idx.allSorted(10u).size)
        assertEquals("/n/old.md", idx.allSorted(10u)[0].path)

        idx.delete("/n/old.md")
        assertEquals(listOf("/n/new.md"), idx.allSorted(10u).map { it.path })

        idx.upsert("/n/keep.md", "/n", "Keep", "k", null, emptyList(), 500L, 0L)
        idx.retain(listOf("/n/keep.md"))
        assertEquals(listOf("/n/keep.md"), idx.allSorted(10u).map { it.path })

        idx.retain(emptyList())
        assertTrue(idx.allSorted(10u).isEmpty())
    }

    @Test
    fun query_escapesLikeSpecialChars() {
        val idx = SearchIndex(dbFile.absolutePath)
        idx.upsert("/n/a.md", "/n", "50% done", "half percent", null, emptyList(), 100L, 0L)
        idx.upsert("/n/b.md", "/n", "wild_card", "underscore note", null, emptyList(), 200L, 0L)
        idx.upsert("/n/c.md", "/n", "unrelated", "nothing here", null, emptyList(), 300L, 0L)

        // Query for literal "%" should only match the percent note, not everything.
        val pctHits = idx.query("%", 10u)
        assertTrue("% query hits the percent note", pctHits.any { it.title == "50% done" })
        assertTrue("% query does not match unrelated note", pctHits.none { it.title == "unrelated" })

        // Query for literal "_" should only match the underscore note.
        val usHits = idx.query("_", 10u)
        assertTrue("_ query hits the underscore note", usHits.any { it.title == "wild_card" })
        assertTrue("_ query does not match unrelated note", usHits.none { it.title == "unrelated" })
    }
}
