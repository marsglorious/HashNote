package com.marsglorious.hashnote

import com.marsglorious.hashnote.data.AutoTags
import com.marsglorious.hashnote.data.Hashtags
import com.marsglorious.hashnote.data.extractMeta
import com.marsglorious.hashnote.data.NoteSearch
import com.marsglorious.hashnote.ui.editor.swipeCommitDelta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-Kotlin core logic tests: metadata extraction, in-memory search, swipe commit,
 * and reserved-length tag classification/application. No Android runtime needed.
 *
 * SQLite-backed SearchIndex tests are in SearchIndexTest (Robolectric required there).
 */
class CoreLogicTest {

    // ── extractMeta ──────────────────────────────────────────────────────────

    @Test
    fun extractMeta_readsFrontmatterTitleTagsLabelAndCreated() {
        val text = """
            ---
            title: My Trip
            tags: [travel, "japan"]
            label: Journal
            created: 2026-03-15
            ---
            First body line.
            Second line.
        """.trimIndent()
        val m = extractMeta("/n/a.md", "/n", "a.md", text, 999L)
        assertEquals("the list title is the file name", "a", m.title)
        assertEquals(listOf("japan", "travel"), m.tags)
        assertEquals("Journal", m.label)
        assertEquals(1_773_532_800_000L, m.createdMillis)
        assertTrue(m.preview.startsWith("First body line."))
    }

    @Test
    fun extractMeta_modifiedIsAlwaysTheFileTime() {
        val text = "---\nmodified: 2020-01-01\n---\nbody"
        assertEquals(999L, extractMeta("/n/a.md", "/n", "a.md", text, 999L).modifiedMillis)
    }

    @Test
    fun extractMeta_previewSkipsHeadingsAndTagLines_keepsLinesStartingWithATag() {
        val m = extractMeta("/p/x.md", "/p", "x.md", "# Heading\n\n#todo call Bob\nsecond\n\n#tag #line", 1)
        assertEquals("#todo call Bob second", m.preview)
        assertEquals(listOf("line", "tag", "todo"), m.tags)
    }

    @Test
    fun hashtags_oneRuleForAccentsDigitsAndHeadings() {
        assertEquals(listOf("café", "2024trip", "a/b"), Hashtags.find("#café #2024trip #1 #a/b"))
        assertEquals(emptyList<String>(), Hashtags.find("# Heading\nword#notatag ##x http://x.com/#frag"))
        assertTrue(Hashtags.isTagLine("#a  #b "))
        assertFalse(Hashtags.isTagLine("#a and text"))
    }

    @Test
    fun hashtags_appendAndRemoveOnlyTouchTagLines() {
        assertEquals("text  \n\n#a", Hashtags.append("text  ", "a"))
        assertEquals("text\n\n#a #b", Hashtags.append("text\n\n#a", "b"))
        assertEquals("keep  \nPlan #x/y #homework", Hashtags.remove("keep  \nPlan #x #x/y #homework", listOf("x")))
        assertEquals("text", Hashtags.remove("text\n\n#good\n", listOf("good")))
    }

    @Test
    fun extractMeta_pullsHashtagsFromBodyButNotHeadings() {
        val m = extractMeta("/p/x.md", "/p", "x.md", "# Heading not a tag\ntext #alpha and #beta_1", 1)
        assertTrue("has alpha", m.tags.contains("alpha"))
        assertTrue("has beta_1", m.tags.contains("beta_1"))
        assertTrue("heading word not a tag", !m.tags.contains("Heading"))
    }

    // ── NoteSearch: the one search rule ───────────────────────────────────────

    @Test
    fun noteSearch_needsEveryWord_titleBeatsTagBeatsBody() {
        val w = NoteSearch.words("Milk  EGGS")
        assertEquals(null, NoteSearch.score(w, "Shopping", emptyList(), "milk only"))
        assertEquals(40, NoteSearch.score(w, "Shopping", emptyList(), "eggs and milk"))
        val title = NoteSearch.score(listOf("paris"), "Paris", emptyList(), "")!!
        val tag = NoteSearch.score(listOf("paris"), "Trip", listOf("paris"), "")!!
        val body = NoteSearch.score(listOf("paris"), "Trip", emptyList(), "paris")!!
        assertTrue(title > tag && tag > body)
    }

    @Test
    fun noteSearch_hashWordMatchesThatTagOnly() {
        val w = NoteSearch.words("#work")
        assertTrue(NoteSearch.score(w, "a", listOf("Work"), "") != null)
        assertEquals(null, NoteSearch.score(w, "a", listOf("homework"), "#homework"))
        assertEquals(null, NoteSearch.score(w, "work", emptyList(), "work"))
    }

    @Test
    fun noteSearch_bodyOnlyHit_showsHighlightedSnippet() {
        val body = "first line\n" + "filler ".repeat(30) + "the Zebra crossed"
        val hit = NoteSearch.hit(listOf("zebra"), 20, "/p", "Title", "first line", body)
        assertTrue(hit.preview, hit.preview.contains("Zebra"))
        assertEquals("Zebra", hit.previewHighlights.map { hit.preview[it] }.joinToString(""))
    }

    // ── swipeCommitDelta ─────────────────────────────────────────────────────

    @Test
    fun swipeCommitDelta_dragRightPastThreshold_goesToPrevious() {
        assertEquals(-1, swipeCommitDelta(100f, 55f, hasPrev = { true }, hasNext = { true }))
    }

    @Test
    fun swipeCommitDelta_dragLeftPastThreshold_goesToNext() {
        assertEquals(1, swipeCommitDelta(-100f, 55f, hasPrev = { true }, hasNext = { true }))
    }

    @Test
    fun swipeCommitDelta_belowThreshold_snapsBack() {
        assertEquals(0, swipeCommitDelta(30f, 55f, hasPrev = { true }, hasNext = { true }))
        assertEquals(0, swipeCommitDelta(-30f, 55f, hasPrev = { true }, hasNext = { true }))
    }

    @Test
    fun swipeCommitDelta_exactlyAtThreshold_doesNotCommit() {
        assertEquals(0, swipeCommitDelta(55f, 55f, hasPrev = { true }, hasNext = { true }))
        assertEquals(0, swipeCommitDelta(-55f, 55f, hasPrev = { true }, hasNext = { true }))
    }

    @Test
    fun swipeCommitDelta_noNoteInDirection_snapsBackAtBoundary() {
        assertEquals(0, swipeCommitDelta(200f, 55f, hasPrev = { false }, hasNext = { true }))
        assertEquals(0, swipeCommitDelta(-200f, 55f, hasPrev = { true }, hasNext = { false }))
    }

    @Test
    fun swipeCommitDelta_consultsOnlyTheSwipedDirection() {
        var prevChecked = false
        var nextChecked = false
        swipeCommitDelta(200f, 55f,
            hasPrev = { prevChecked = true; true },
            hasNext = { nextChecked = true; true })
        assertTrue("dragging right must check hasPrev", prevChecked)
        assertFalse("dragging right must not check hasNext", nextChecked)
    }

    // ── AutoTags: shape and quote tags, tag line only ─────────────────────────

    @Test
    fun shape_classify() {
        assertEquals("sentence" to "short", AutoTags.classify("Buy milk."))
        assertEquals("line" to "short", AutoTags.classify("Buy milk. Get eggs. Call mum."))
        assertEquals("paragraph" to "short", AutoTags.classify("First line here.\nSecond line here."))
        assertEquals("long", AutoTags.classify((1..250).joinToString(" ") { "w$it" } + ".")?.second)
        assertNull(AutoTags.classify(""))
        assertNull(AutoTags.classify("#paragraph #short"))
        assertNull(AutoTags.classify("---\ntitle: X\n---\n"))
    }

    private fun edit(opened: String, edited: String, on: Boolean = true, new: Boolean = false) =
        AutoTags.apply(opened, edited, shapeTags = on, isNew = new)

    @Test
    fun newNote_getsShapeTagsAtTheBottom() {
        assertEquals("Buy milk.\n\n#sentence #short", edit("", "Buy milk.", new = true))
    }

    @Test
    fun existingShapeTags_areCorrected_andUserTagsKept() {
        assertEquals("Buy milk.\n\n#garden #sentence #short", edit("Buy milk\n\n#paragraph #long #garden", "Buy milk.\n\n#paragraph #long #garden"))
        val once = edit("Buy milk\n\n#sentence #short", "Buy milk.\n\n#sentence #short")
        assertEquals("idempotent", once, edit(once, once))
    }

    @Test
    fun existingNoteWithoutShapeTags_isLeftAlone() {
        assertEquals("Buy milk.", edit("Buy milk", "Buy milk."))
    }

    @Test
    fun shapeTagsTheUserDeleted_stayDeleted() {
        assertEquals("Buy milk.\n\n#garden", edit("Buy milk.\n\n#sentence #short #garden", "Buy milk.\n\n#garden"))
        assertEquals("Buy milk.", edit("Buy milk.\n\n#sentence #short", "Buy milk."))
    }

    @Test
    fun shapeTagsOff_removesThemFromTheTagLineOnly() {
        assertEquals("Buy milk.\n\n#garden", edit("x", "Buy milk.\n\n#sentence #short #garden", on = false))
        assertEquals("Buy milk.", edit("x", "Buy milk.\n\n#sentence #short", on = false))
        assertEquals("a #short story", edit("x", "a #short story", on = false))
    }

    @Test
    fun nothingButTheTagLineChanges() {
        val body = "Line with two trailing spaces  \n\n\n\n```\ncode\n\n\n#short\n```\nend.\n\n#sentence #short"
        val out = edit(body, body.replace("end.", "the end."))
        assertTrue(out, out.startsWith("Line with two trailing spaces  \n\n\n\n```\ncode\n\n\n#short\n```\nthe end.\n\n"))
        assertTrue(out, out.endsWith("#paragraph #short"))
    }

    @Test
    fun quoteTags_onlyForAnAttributionTypedInThisEdit() {
        val q = "\"Stay hungry, stay foolish\" - Steve Jobs"
        assertEquals("$q\n\n#SteveJobs #quote", edit("x", q))
        assertEquals("removed quote tags stay removed", "$q\nmore", edit(q, "$q\nmore"))
        assertEquals("already tagged", "$q\n\n#quote #SteveJobs", edit("x", "$q\n\n#quote #SteveJobs"))
    }
}
