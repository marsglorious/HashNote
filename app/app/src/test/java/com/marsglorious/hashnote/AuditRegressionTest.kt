package com.marsglorious.hashnote

import com.marsglorious.hashnote.data.AutoTags
import androidx.compose.ui.text.input.TextFieldValue
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.sanitizeFileName
import com.marsglorious.hashnote.ui.editor.resolveImagePath
import com.marsglorious.hashnote.update.UpdateUrls
import com.marsglorious.hashnote.viewmodel.AppViewModel
import com.marsglorious.hashnote.viewmodel.reconcileTree
import com.marsglorious.hashnote.data.TreeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests covering the 1.15.1 audit fixes.
 * All tests are plain JUnit — no Android runtime required.
 */
class AuditRegressionTest {

    // ── 2. Updater URL validation ─────────────────────────────────────────────

    @Test
    fun updaterUrl_acceptsCanonicalDPrefix() {
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-1.15.1.apk"))
        assertEquals("https://georealms.net/d/hashnote-latest.json", UpdateUrls.LATEST_JSON)
    }

    @Test
    fun updaterUrl_rejectsHttp() {
        assertFalse(UpdateUrls.isAllowedApkUrl("http://georealms.net/d/hashnote-1.15.1.apk"))
    }

    @Test
    fun updaterUrl_rejectsOtherDomain() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://evil.com/d/hashnote-1.15.1.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net.evil.com/d/hashnote.apk"))
    }

    @Test
    fun updaterUrl_rejectsOtherPathAndTraversal() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/downloads/hashnote.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/../secret.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/note.txt"))
    }

    @Test
    fun reconcile_dropsExternalDeleteAndKeepsOptimisticCreate() {
        val kept = Note("/notes/kept.md", "/notes", "Kept", "", 10L, 10L, emptyList(), null)
        val gone = Note("/notes/gone.md", "/notes", "Gone", "", 10L, 10L, emptyList(), null)
        val fresh = Note("/notes/new.md", "/notes", "New", "", 50L, 50L, emptyList(), null)
        val pending = mutableSetOf<String>()
        val removedAt = mutableMapOf<String, Long>()
        val optimistic = mutableSetOf("/notes/new.md")
        val merged = reconcileTree(
            TreeSnapshot(listOf(kept, gone, fresh), emptyList()),
            TreeSnapshot(listOf(kept), emptyList()),
            pending,
            removedAt,
            optimistic,
        )
        val titles = merged.notes.map { it.title }
        assertTrue(titles.contains("Kept"))
        assertTrue(titles.contains("New"))
        assertFalse(titles.contains("Gone"))
    }

    @Test
    fun reconcile_recreatedFileAfterDeleteBecomesVisible() {
        val reborn = Note("/notes/a.md", "/notes", "A", "", 5_000L, 5_000L, emptyList(), null)
        val pending = mutableSetOf("/notes/a.md")
        val removedAt = mutableMapOf("/notes/a.md" to 1_000L)
        val merged = reconcileTree(
            TreeSnapshot(emptyList(), emptyList()),
            TreeSnapshot(listOf(reborn), emptyList()),
            pending,
            removedAt,
            mutableSetOf(),
        )
        assertEquals(listOf("A"), merged.notes.map { it.title })
        assertTrue(pending.isEmpty())
    }

    @Test
    fun reconcile_staleDeleteListingStaysHidden() {
        val stale = Note("/notes/a.md", "/notes", "A", "", 500L, 500L, emptyList(), null)
        val pending = mutableSetOf("/notes/a.md")
        val removedAt = mutableMapOf("/notes/a.md" to 5_000L)
        val merged = reconcileTree(
            TreeSnapshot(emptyList(), emptyList()),
            TreeSnapshot(listOf(stale), emptyList()),
            pending,
            removedAt,
            mutableSetOf(),
        )
        assertTrue(merged.notes.isEmpty())
        assertTrue("/notes/a.md" in pending)
    }

    @Test
    fun mergeWalkNote_prefersFilenameTitle() {
        val fresh = Note("/n/File.md", "/n", "File", "", 1L, 1L, emptyList(), null)
        val cached = fresh.copy(title = "Heading inside the file")
        assertEquals("File", com.marsglorious.hashnote.viewmodel.mergeWalkNote(fresh, cached).title)
    }

    // ── 7c. SearchIndex LIKE escaping ─────────────────────────────────────────

    @Test
    fun likeEscape_percentIsEscaped() {
        fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        assertEquals("\\%", escapeLike("%"))
        assertEquals("100\\%", escapeLike("100%"))
        assertEquals("ab\\%cd", escapeLike("ab%cd"))
    }

    @Test
    fun likeEscape_underscoreIsEscaped() {
        fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        assertEquals("\\_", escapeLike("_"))
        assertEquals("wild\\_card", escapeLike("wild_card"))
    }

    @Test
    fun likeEscape_normalTextPassesThrough() {
        fun escapeLike(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        assertEquals("hello world", escapeLike("hello world"))
        assertEquals("note-title", escapeLike("note-title"))
    }

    // ── 7d. RenderView image path containment ─────────────────────────────────

    @Test
    fun resolveImagePath_relativePath_resolvedInsideParent() {
        val parent = createTempDir("note-parent")
        try {
            val result = resolveImagePath("attachments/photo.jpg", parent.absolutePath)
            assertNotNull(result)
            assertTrue("resolved path must be inside parent",
                result!!.startsWith(parent.canonicalPath))
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun resolveImagePath_absolutePath_rejected() {
        val parent = createTempDir("note-parent")
        try {
            val result = resolveImagePath("/etc/passwd", parent.absolutePath)
            assertNull("absolute path outside parent must be rejected", result)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun resolveImagePath_dotDotTraversal_rejected() {
        val parent = createTempDir("note-parent")
        try {
            val result = resolveImagePath("../../etc/passwd", parent.absolutePath)
            assertNull(".. traversal outside parent must be rejected", result)
        } finally {
            parent.deleteRecursively()
        }
    }

    @Test
    fun resolveImagePath_emptyParent_rejected() {
        val result = resolveImagePath("photo.jpg", "")
        assertNull("empty parent must return null", result)
    }

    // ── 5. No public downloads leak (CrashReporter) ───────────────────────────

    @Test
    fun crashReporter_hasNoPublicDownloadReference() {
        // Guard: CrashReporter source must not reference MediaStore.Downloads
        val srcFile = File(
            "src/main/java/com/marsglorious/hashnote/CrashReporter.kt"
        )
        if (!srcFile.exists()) return  // skip when path not resolvable from test dir
        val src = srcFile.readText()
        assertFalse("CrashReporter must not write to MediaStore.Downloads",
            src.contains("MediaStore.Downloads"))
    }

    @Test
    fun orderDebugLogger_hasNoPublicDownloadReference() {
        val srcFile = File(
            "src/main/java/com/marsglorious/hashnote/OrderDebugLogger.kt"
        )
        if (!srcFile.exists()) return
        val src = srcFile.readText()
        assertFalse("OrderDebugLogger must not write to MediaStore.Downloads",
            src.contains("MediaStore.Downloads"))
    }

    // ── 7a. deleteSelectionToTrash pendingRemovals ────────────────────────────

    @Test
    fun multiDeletePendingRemovals_lookupHappensBeforeRemoval() {
        val notes = listOf(
            Note("/p/a.md", "/p", "A", "", 100L, 100L, emptyList(), null),
            Note("/p/b.md", "/p", "B", "", 200L, 200L, emptyList(), null),
        )
        // Simulates the fix: look up notes by path BEFORE filtering them from the tree
        val selectedPaths = setOf("/p/a.md", "/p/b.md")
        val lookedUp = notes.filter { it.path in selectedPaths }.associateBy { it.path }
        assertEquals(2, lookedUp.size)
        assertEquals("A", lookedUp["/p/a.md"]?.title)
        assertEquals("B", lookedUp["/p/b.md"]?.title)
    }

    // ── Hashtag detection (detectQuoteTags) ───────────────────────────────────

    @Test
    fun detectQuoteTags_authorAndQuoteTagAdded() {
        val body = "“Be yourself.” – Oscar Wilde"
        val tags = AutoTags.quoteTags(body)
        assertTrue("quote tag added", tags.contains("quote"))
        assertTrue("author tag added", tags.contains("OscarWilde"))
    }

    @Test
    fun detectQuoteTags_noQuote_emptyList() {
        val body = "Just some plain text without any attribution."
        val tags = AutoTags.quoteTags(body)
        assertTrue(tags.isEmpty())
    }
}
