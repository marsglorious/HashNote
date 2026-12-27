package com.marsglorious.hashnote

import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.foldersFromNotes
import com.marsglorious.hashnote.data.stableDisplayDesc
import com.marsglorious.hashnote.data.titleFromFileName
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure JUnit tests for the walk order, folder derivation and title helpers. (Sort modes: NoteOrderingTest.) */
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
