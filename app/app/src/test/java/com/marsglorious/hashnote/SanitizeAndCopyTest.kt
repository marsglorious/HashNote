package com.marsglorious.hashnote

import androidx.test.core.app.ApplicationProvider
import com.marsglorious.hashnote.data.FileStore
import com.marsglorious.hashnote.data.MAX_BASE_BYTES
import com.marsglorious.hashnote.data.sanitizeFileName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SanitizeAndCopyTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun unicodeTitlesSurvive() {
        assertEquals("日記 2026", sanitizeFileName("日記 2026"))
        assertEquals("café notes", sanitizeFileName("café notes"))
        assertEquals("Überblick", sanitizeFileName("Überblick"))
        assertEquals("🎉 party plan", sanitizeFileName("🎉 party plan"))
    }

    @Test
    fun illegalFilesystemCharsRemoved() {
        assertEquals("ab", sanitizeFileName("a/b"))
        assertEquals("ab", sanitizeFileName("a\\b"))
        assertEquals("time 1230", sanitizeFileName("time 12:30"))
        assertEquals("what", sanitizeFileName("what?"))
        assertEquals("quoted", sanitizeFileName("\"quoted\""))
        assertEquals("pipe", sanitizeFileName("pipe|"))
    }

    @Test
    fun hiddenAndFatUnfriendlyNamesCleaned() {
        assertEquals("hidden", sanitizeFileName(".hidden"))
        assertEquals("trailing", sanitizeFileName("trailing. "))
    }

    @Test
    fun blankFallsBack() {
        assertEquals("Untitled", sanitizeFileName("   "))
        assertEquals("Untitled", sanitizeFileName("///"))
        assertEquals("Folder", sanitizeFileName("?", fallback = "Folder"))
    }

    @Test
    fun longNamesAreCutByBytes_neverMidCharacter() {
        assertTrue(sanitizeFileName("x".repeat(500)).toByteArray().size <= MAX_BASE_BYTES)
        val jp = sanitizeFileName("日本語のとても長いタイトル".repeat(12))
        assertTrue(jp.toByteArray().size <= MAX_BASE_BYTES)
        assertTrue(jp, "日本語のとても長いタイトル".repeat(12).startsWith(jp))
        val emoji = sanitizeFileName("🎉".repeat(100))
        assertEquals("whole emoji only", 0, emoji.length % 2)
        assertTrue(emoji.toByteArray().size <= MAX_BASE_BYTES)
    }

    // ── no-clobber moves: nothing may ever overwrite a file ─────────────────

    private val fs by lazy { FileStore(ApplicationProvider.getApplicationContext()) }

    @Test
    fun moveIntoFolderWithSameName_keepsBoth() {
        val src = File(tmp.newFolder("a"), "Todo.md").apply { writeText("one") }
        val dir = tmp.newFolder("b"); File(dir, "Todo.md").writeText("two")
        val moved = fs.moveNoClobber(src, dir)!!
        assertEquals("Todo (2).md", moved.name)
        assertEquals("one", moved.readText()); assertEquals("two", File(dir, "Todo.md").readText())
        assertFalse(src.exists())
    }

    @Test
    fun renameToTakenName_keepsBoth_andRenamingAgainKeepsItsNumber() {
        val dir = tmp.newFolder("c")
        File(dir, "Shopping.md").writeText("first")
        val draft = File(dir, "Draft.md").apply { writeText("second") }
        val renamed = fs.moveNoClobber(draft, dir, "Shopping")!!
        assertEquals("Shopping (2).md", renamed.name)
        assertEquals(renamed, fs.moveNoClobber(renamed, dir, "Shopping"))
    }

    @Test
    fun caseOnlyRename_isApplied() {
        val dir = tmp.newFolder("d")
        val f = File(dir, "shopping.md").apply { writeText("list") }
        assertEquals("Shopping.md", fs.moveNoClobber(f, dir, "Shopping")!!.name)
        assertEquals(listOf("Shopping.md"), dir.list()!!.toList())
    }

    @Test
    fun copyIntoFolderWithSameName_keepsBoth() {
        val src = File(tmp.newFolder("e"), "Recipe.md").apply { writeText("bread") }
        val dir = tmp.newFolder("f"); File(dir, "Recipe.md").writeText("cake")
        assertEquals("Recipe (2).md", fs.copyNoClobber(src, dir)!!.name)
        assertEquals("cake", File(dir, "Recipe.md").readText())
        assertEquals("bread", src.readText())
    }
}
