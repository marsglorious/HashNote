package com.marsglorious.hashnote

import com.marsglorious.hashnote.ui.editor.resolveImagePath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Fixes from the earlier security audit that have no better home: image paths and crash logs. */
class AuditRegressionTest {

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
}
