package com.marsglorious.hashnote.real

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.hashnote.selftest.SelfTestGuard
import com.marsglorious.hashnote.selftest.SelfTestSandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

/**
 * The phone self test must never touch the real notes. These tests pin down the guard that
 * refuses any target that is, contains, or sits inside a protected location, or that is not
 * a freshly made, marked folder inside the test app's own private storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SelfTestGuardTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var base: File        // stands in for the test app's private folder
    private lateinit var notes: File       // stands in for Mars's real notes folder
    private val bases get() = listOf(base)
    private val protected get() = listOf(notes)

    private fun setup() {
        base = tmp.newFolder("Android", "data", "com.marsglorious.hashnote.selftest", "files")
        notes = tmp.newFolder("Documents", "Notes")
        File(notes, "Real note.md").writeText("my real note")
    }

    private fun sandboxPath(name: String = "hashnote-selftest-1") = File(base, name)

    @Test fun acceptsAFreshMarkedFolderInsideThePrivateBase() {
        setup()
        assertNull(SelfTestGuard.refusal(sandboxPath(), bases, protected))
    }

    @Test fun refusesTheRealNotesFolder_itsChildren_andItsParents() {
        setup()
        val notesBase = listOf(notes.parentFile!!)  // even if someone made the notes area a "base"
        assertNotNull(SelfTestGuard.refusal(notes, notesBase, protected))
        assertNotNull(SelfTestGuard.refusal(File(notes, "hashnote-selftest-1"), listOf(notes), protected))
        assertNotNull(SelfTestGuard.refusal(File(notes.parentFile, "hashnote-selftest-1").also { it.mkdirs(); File(it, "x").mkdirs() }.let { notes.parentFile!! }, listOf(tmp.root), protected))
    }

    @Test fun refusesAnythingOutsideThePrivateBase() {
        setup()
        assertNotNull(SelfTestGuard.refusal(File(tmp.root, "hashnote-selftest-x"), bases, protected))
        assertNotNull(SelfTestGuard.refusal(File("/sdcard/hashnote-selftest-x"), bases, protected))
        assertNotNull(SelfTestGuard.refusal(base, bases, protected))   // the base itself
    }

    @Test fun refusesFoldersWithoutTheSandboxPrefix() {
        setup()
        assertNotNull(SelfTestGuard.refusal(File(base, "notes"), bases, protected))
    }

    @Test fun refusesDotDotEscapes() {
        setup()
        val sneaky = File(base, "hashnote-selftest-1/../../../../../Documents/Notes")
        assertNotNull(SelfTestGuard.refusal(sneaky, bases, protected))
    }

    @Test fun refusesASymlinkThatPointsAtTheRealNotes() {
        setup()
        val link = sandboxPath("hashnote-selftest-link")
        Files.createSymbolicLink(link.toPath(), notes.toPath())
        assertNotNull(SelfTestGuard.refusal(link, bases, protected))
    }

    @Test fun samePrefixPackageNamesAreNotConfused() {
        // ".../com.marsglorious.hashnote" (real app) must not count as inside, or as containing,
        // ".../com.marsglorious.hashnote.selftest" just because the strings share a prefix.
        setup()
        val realAppDir = File(base.parentFile!!.parentFile, "com.marsglorious.hashnote").apply { mkdirs() }
        assertNull(SelfTestGuard.refusal(sandboxPath(), bases, listOf(realAppDir)))
        assertNotNull(SelfTestGuard.refusal(File(realAppDir, "hashnote-selftest-1"), listOf(realAppDir.parentFile!!), listOf(realAppDir)))
    }

    @Test fun protectedPaths_forTheTestApp_includeTheRealAppsFolders() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val wrapped = object : android.content.ContextWrapper(ctx) {
            override fun getPackageName() = "com.marsglorious.hashnote.selftest"
        }
        val p = SelfTestGuard.protectedPaths(wrapped, "/storage/emulated/0/Notes").map { it.path }
        assertTrue(p.toString(), p.contains("/storage/emulated/0/Notes"))
        assertTrue(p.toString(), p.contains("/data/data/com.marsglorious.hashnote"))
        assertTrue(p.toString(), p.contains("/data/data/${SelfTestGuard.OLD_REAL_PACKAGE}"))
        assertTrue(p.toString(), p.none { it.endsWith(".selftest") })
        val names = p.map { File(it).name }
        assertTrue(p.toString(), names.count { it == "com.marsglorious.hashnote" } >= 2)
        assertEquals(p.toString(), names.count { it == "com.marsglorious.hashnote" }, names.count { it == SelfTestGuard.OLD_REAL_PACKAGE })
    }

    @Test fun refusesTheOldAndNewRealAppFolders() {
        setup()
        val dataRoot = base.parentFile!!.parentFile!!            // stands in for Android/data
        val newApp = File(dataRoot, "com.marsglorious.hashnote").apply { mkdirs() }
        val oldApp = File(dataRoot, SelfTestGuard.OLD_REAL_PACKAGE).apply { mkdirs() }
        val prot = listOf(newApp, oldApp)
        for (app in prot) {
            assertNotNull(SelfTestGuard.refusal(File(app, "hashnote-selftest-1"), listOf(dataRoot), prot))
            assertNotNull(SelfTestGuard.refusal(File(app, "files/hashnote-selftest-1"), listOf(app), prot))
        }
        assertNull(SelfTestGuard.refusal(sandboxPath(), bases, prot))
    }

    @Test fun sandbox_createUseAndDestroy_neverTouchesRealNotes() {
        setup()
        val sb = SelfTestSandbox.create(base, bases, protected)
        File(sb.notesDir, "fake.md").writeText("fake")
        assertTrue(sb.dbFile.path.startsWith(sb.dir.path))
        assertTrue(sb.destroy())
        assertFalse(sb.dir.exists())
        assertEquals("my real note", File(notes, "Real note.md").readText())
    }

    @Test fun sandbox_create_refusesWhenTheBaseIsTheRealNotesFolder() {
        setup()
        try {
            SelfTestSandbox.create(notes, listOf(notes), protected)
            fail("must refuse")
        } catch (e: SecurityException) {
            assertTrue(e.message!!.contains("refused"))
        }
        assertEquals(listOf("Real note.md"), notes.list()!!.toList())
    }

    @Test fun sandbox_requireInside_rejectsPathsOutside() {
        setup()
        val sb = SelfTestSandbox.create(base, bases, protected)
        sb.requireInside(File(sb.notesDir, "a.md"))
        try { sb.requireInside(File(notes, "Real note.md")); fail("must refuse") } catch (_: SecurityException) {}
        sb.destroy()
    }

    @Test fun sweepStale_removesOnlyMarkedSandboxes() {
        setup()
        val old = SelfTestSandbox.create(base, bases, protected)
        val unmarked = File(base, "hashnote-selftest-unmarked").apply { mkdirs(); File(this, "keep.txt").writeText("k") }
        val other = File(base, "user-stuff").apply { mkdirs() }
        assertEquals(1, SelfTestSandbox.sweepStale(base, bases, protected))
        assertFalse(old.dir.exists())
        assertTrue(unmarked.exists()); assertTrue(other.exists())
    }

    @Test fun destroy_refusesWhenTheMarkerIsMissing() {
        setup()
        val sb = SelfTestSandbox.create(base, bases, protected)
        File(sb.dir, SelfTestGuard.MARKER_NAME).delete()
        assertFalse(sb.destroy())
        assertTrue(sb.dir.exists())
    }
}
