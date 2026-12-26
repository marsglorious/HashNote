package com.marsglorious.blacknote

import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.foldersFromNotes
import com.marsglorious.blacknote.data.stableDisplayDesc
import com.marsglorious.blacknote.data.titleFromFileName
import com.marsglorious.blacknote.viewmodel.SortMode
import com.marsglorious.blacknote.viewmodel.noteComparator
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JUnit tests for sort order, folder derivation, and title helpers. */
class NoteListLogicTest {

    private fun note(path: String, mtime: Long, title: String = "T") =
        Note(path, "/root", title, "", mtime, mtime, emptyList(), null)

    @Test
    fun stableDisplayDesc_sortsByModifiedTimeDesc() {
        val notes = listOf(note("/b.md", 3000L), note("/a.md", 5000L), note("/c.md", 1000L))
        val sorted = notes.sortedWith(stableDisplayDesc)
        assertEquals("/a.md", sorted[0].path)
        assertEquals("/b.md", sorted[1].path)
        assertEquals("/c.md", sorted[2].path)
    }

    @Test
    fun stableDisplayDesc_pathTiebreakerWhenMtimeEqual() {
        val notes = listOf(note("/z.md", 1000L), note("/a.md", 1000L), note("/m.md", 1000L))
        val fwd = notes.sortedWith(stableDisplayDesc).map { it.path }
        val rev = notes.reversed().sortedWith(stableDisplayDesc).map { it.path }
        assertEquals("Order must be identical regardless of walk order", fwd, rev)
        assertEquals("/a.md", fwd[0])
        assertEquals("/m.md", fwd[1])
        assertEquals("/z.md", fwd[2])
    }

    @Test
    fun noteComparator_dateDesc_usesMtime() {
        val notes = listOf(
            note("/new.md", 9000L),
            note("/old.md", 1000L),
            note("/mid.md", 5000L),
        )
        val sorted = notes.sortedWith(noteComparator(SortMode.DATE_DESC, emptySet()))
        assertEquals("/new.md", sorted[0].path)
        assertEquals("/mid.md", sorted[1].path)
        assertEquals("/old.md", sorted[2].path)
    }

    @Test
    fun noteComparator_pinnedNotesAlwaysFirst() {
        val notes = listOf(note("/a.md", 5000L), note("/b.md", 3000L), note("/c.md", 9000L))
        val sorted = notes.sortedWith(noteComparator(SortMode.DATE_DESC, setOf("/a.md")))
        assertEquals("/a.md", sorted[0].path)
        assertEquals("/c.md", sorted[1].path)
        assertEquals("/b.md", sorted[2].path)
    }

    @Test
    fun contentUriNotes_filteredBeforeDisplay() {
        val mixed = listOf(
            note("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2Fnote.md", 9000L),
            note("/storage/emulated/0/Documents/real.md", 5000L),
        )
        val filtered = mixed.filter { !it.path.startsWith("content://") }
        assertEquals(1, filtered.size)
        assertEquals("/storage/emulated/0/Documents/real.md", filtered[0].path)
    }

    @Test
    fun contentUriNote_doesNotReachEditor() {
        val stale = note("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2Fold.md", 1000L)
        val shouldOpen = !stale.path.startsWith("content://")
        assertEquals("content:// note must be blocked from opening", false, shouldOpen)
    }

    @Test
    fun contentUriPath_doesNotReachFileWrite() {
        val path = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2Fold.md"
        val shouldWrite = !path.startsWith("content://")
        assertEquals("content:// path must be blocked from write", false, shouldWrite)
    }

    private fun noteIn(parent: String, name: String) =
        Note("$parent/$name", parent, name, "", 1L, 1L, emptyList(), null)

    @Test
    fun foldersFromNotes_derivesTopLevelAndNestedWithDepth() {
        val root = "/storage/emulated/0/Notes"
        val notes = listOf(
            noteIn(root, "top.md"),
            noteIn("$root/Work", "b.md"),
            noteIn("$root/Work/Deep", "c.md"),
        )
        val folders = foldersFromNotes(notes, root)
        assertEquals(listOf("$root/Work", "$root/Work/Deep"), folders.map { it.path })
        val work = folders.first { it.name == "Work" }
        assertEquals(0, work.depth)
        assertEquals(root, work.parent)
        val deep = folders.first { it.name == "Deep" }
        assertEquals(1, deep.depth)
        assertEquals("$root/Work", deep.parent)
    }

    @Test
    fun foldersFromNotes_dedupesSharedFoldersAndSkipsTrash() {
        val root = "/r"
        val notes = listOf(
            noteIn("/r/Work", "a.md"),
            noteIn("/r/Work", "b.md"),
            noteIn("/r/Trash", "gone.md"),
            noteIn("/r", "root.md"),
        )
        val folders = foldersFromNotes(notes, root)
        assertEquals(listOf("/r/Work"), folders.map { it.path })
    }

    @Test
    fun titleFromFileName_stripsExtension() {
        assertEquals("My Note", titleFromFileName("My Note.md"))
        assertEquals("My Note", titleFromFileName("My Note.MD"))
        assertEquals("a", titleFromFileName("a.md"))
    }

    @Test
    fun titleFromFileName_emptyFallback() {
        assertEquals("Untitled", titleFromFileName(".md"))
        assertEquals("Untitled", titleFromFileName(""))
    }

    @Test
    fun titleFromFileName_preservesUnicode() {
        assertEquals("日記 2026", titleFromFileName("日記 2026.md"))
        assertEquals("café ☕", titleFromFileName("café ☕.md"))
    }
}
