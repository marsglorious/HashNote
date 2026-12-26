package com.marsglorious.hashnote.real

import com.marsglorious.hashnote.viewmodel.AppViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The once-per-version startup pass that adds #sentence/#line/#paragraph + #short/#long.
 * It runs on Dispatchers.IO, so these tests wait in real time (bounded).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReservedTagsStartupTest : RealStackTest() {

    private fun TestScope.waitUntil(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out" }; advanceUntilIdle(); Thread.sleep(10) }
        advanceUntilIdle()
    }

    private fun stamp() = fs.prefsSnapshot()[AppViewModel.PREF_RESERVED_TAGS_VERSION]

    @Test fun firstLaunchOnAnExistingFolder_onlyIndexes_neverWritesANote() = test {
        val a = put("A.md", "Buy milk.", OLD)
        val q = put("Q.md", "\"Stay hungry, stay foolish\" - Steve Jobs", OLD)
        val vm = newVm(); vm.bootstrap(app); advanceUntilIdle()
        Thread.sleep(300); advanceUntilIdle()
        assertEquals(0, fs.writes.get())
        assertEquals("Buy milk.", a.readText()); assertEquals(OLD, a.lastModified())
        assertEquals("\"Stay hungry, stay foolish\" - Steve Jobs", q.readText()); assertEquals(OLD, q.lastModified())
        assertEquals(root.absolutePath, fs.prefsSnapshot()[AppViewModel.PREF_INDEXED_FOLDER])
        assertEquals(null, stamp())
        // The index is built: search finds the note without any file having been written.
        assertTrue(index.allSorted(100u).any { it.path == a.absolutePath })
        // Opening and closing a note in that first session does not write it either.
        open(vm, "Q.md"); close(vm)
        assertEquals(0, fs.writes.get())
    }

    @Test fun secondStart_tagsEveryNoteOnce_thirdStartWritesNothing() = test {
        put("A.md", "Buy milk.", OLD)
        put("B.md", "Line one\nLine two", OLD)
        val vm0 = newVm(); vm0.bootstrap(app); advanceUntilIdle()   // first launch: index only
        kill(vm0); restartStack()
        val vm = newVm(); vm.bootstrap(app); advanceUntilIdle()
        waitUntil { stamp() == AppViewModel.RESERVED_TAGS_VERSION }
        assertEquals("Buy milk.\n\n#sentence #short", file("A.md").readText())
        assertEquals("Line one\nLine two\n\n#paragraph #short", file("B.md").readText())
        kill(vm); restartStack(); fs.resetCounts()
        val vm2 = newVm(); vm2.bootstrap(app); advanceUntilIdle(); Thread.sleep(200); advanceUntilIdle()
        assertEquals("second start must not rewrite any note", 0, fs.writes.get())
    }

    @KnownBug("Removing the shape tags leaves the user's own tags on that line indented with stray spaces ('  #garden')")
    @Test fun turningShapeTagsOff_stripsThemFromEveryNote() = test {
        put("A.md", "Buy milk.\n\n#sentence #short #garden", OLD)
        val vm = newVm(); startApp(vm)
        vm.setReservedLengthTags(false)
        waitUntil { stamp() == "off" }
        assertEquals("Buy milk.\n\n#garden", file("A.md").readText())
    }

    @Test fun startupPass_skipsTheNoteOpenInTheEditor() = test {
        put("Open.md", "being edited", OLD)
        val vm = newVm(); startApp(vm)
        open(vm, "Open.md")
        fs.setPref(AppViewModel.PREF_RESERVED_TAGS_VERSION, "")
        vm.setReservedLengthTags(true)
        waitUntil { stamp() == AppViewModel.RESERVED_TAGS_VERSION }
        assertEquals("being edited", file("Open.md").readText())
    }
}
