package com.marsglorious.hashnote

import com.marsglorious.hashnote.data.LengthTags
import com.marsglorious.hashnote.data.NoteMeta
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
        assertEquals("My Trip", m.title)
        assertEquals(listOf("japan", "travel"), m.tags)
        assertEquals("Journal", m.label)
        assertEquals(1_773_532_800_000L, m.createdMillis)
        assertTrue(m.preview.startsWith("First body line."))
    }

    @Test
    fun extractMeta_modifiedOverrideWinsOverFileMtime() {
        val text = "---\nmodified: 2020-01-01\n---\nbody"
        val m = extractMeta("/n/a.md", "/n", "a.md", text, 999L)
        assertEquals(1_577_836_800_000L, m.modifiedMillis)
    }

    @Test
    fun extractMeta_titleFallsBackToHeadingThenFirstLineThenFileName() {
        assertEquals("Heading", extractMeta("/p/x.md", "/p", "x.md", "# Heading\nbody", 1).title)
        assertEquals("Just text", extractMeta("/p/x.md", "/p", "x.md", "Just text\nmore", 1).title)
        assertEquals("myfile", extractMeta("/p/myfile.md", "/p", "myfile.md", "", 1).title)
        assertEquals("Untitled", extractMeta("/p/.md", "/p", ".md", "", 1).title)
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

    // ── LengthTags ───────────────────────────────────────────────────────────

    @Test
    fun lengthTags_singleShortSentence_isSentenceShort() {
        assertEquals("sentence" to "short", LengthTags.classify("Buy milk."))
    }

    @Test
    fun lengthTags_oneLineMultipleSentences_isLine() {
        assertEquals("line" to "short", LengthTags.classify("Buy milk. Get eggs. Call mum."))
    }

    @Test
    fun lengthTags_multiLine_isParagraph() {
        val body = "First line here.\nSecond line here.\nThird line here."
        assertEquals("paragraph" to "short", LengthTags.classify(body))
    }

    @Test
    fun lengthTags_userExample_threeLineParagraphFortyWords_isParagraphShort() {
        val body = (1..40).joinToString(" ") { "word$it" } + "."
        val threeLines = body.replaceFirst("word14", "word14\n").replaceFirst("word28", "word28\n")
        assertEquals("paragraph" to "short", LengthTags.classify(threeLines))
    }

    @Test
    fun lengthTags_over200Words_isLong() {
        val body = (1..250).joinToString(" ") { "w$it" } + "."
        assertEquals("long", LengthTags.classify(body)?.second)
    }

    @Test
    fun lengthTags_emptyOrTagOnly_isNull() {
        assertNull(LengthTags.classify(""))
        assertNull(LengthTags.classify("#paragraph #short"))
        assertNull(LengthTags.classify("---\ntitle: X\n---\n"))
    }

    @Test
    fun lengthTags_apply_addsCorrectPairAtBottom() {
        val out = LengthTags.apply("Buy milk.", enabled = true)
        assertEquals("Buy milk.\n\n#sentence #short", out)
    }

    @Test
    fun lengthTags_apply_isIdempotent() {
        val once = LengthTags.apply("Buy milk.", enabled = true)
        val twice = LengthTags.apply(once, enabled = true)
        assertEquals(once, twice)
    }

    @Test
    fun lengthTags_apply_correctsWrongTags() {
        val stale = "Buy milk.\n\n#paragraph #long"
        assertEquals("Buy milk.\n\n#sentence #short", LengthTags.apply(stale, enabled = true))
    }

    @Test
    fun lengthTags_apply_disabledStripsAll() {
        val out = LengthTags.apply("Buy milk.\n\n#sentence #short", enabled = false)
        assertEquals("Buy milk.", out)
    }

    @Test
    fun lengthTags_apply_preservesNonReservedTags() {
        val body = "Note body\n\n#kotlin #good"
        val out = LengthTags.apply(body, enabled = true)
        assertTrue("keeps user tag", out.contains("#kotlin"))
        assertTrue("keeps rating tag", out.contains("#good"))
        assertTrue("adds shape tag", out.contains("#sentence") || out.contains("#line") || out.contains("#paragraph"))
    }
}
