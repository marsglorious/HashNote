package com.marsglorious.hashnote.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The app never rewrites notes by itself: no launch (first, later, or after an upgrade from a
 * version that ran start-up tag passes) writes, renames or moves a note. Only the index is built.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoAutomaticRewritesTest : RealStackTest() {

    private fun notes() = listOf(
        put("A.md", "Buy milk.", OLD),
        put("Q.md", "\"Stay hungry, stay foolish\" - Steve Jobs", OLD),
        put("Messy.md", "trailing spaces  \n\n\n\nmore\n#sentence #long", OLD),
        put("Work/B.md", "Line one\nLine two", OLD),
    ).associateWith { it.readText() }

    @Test fun firstAndLaterLaunches_neverWriteANote() = test {
        val before = notes()
        repeat(3) {
            val vm = newVm(); vm.bootstrap(app); advanceUntilIdle()
            Thread.sleep(200); advanceUntilIdle()
            assertTrue("the index is built", index.allSorted(100u).any { it.path == file("A.md").absolutePath })
            kill(vm); restartStack()
        }
        assertEquals(0, fs.writes.get())
        for ((f, text) in before) { assertEquals(text, f.readText()); assertEquals(OLD, f.lastModified()) }
        assertEquals(setOf("A.md", "Q.md", "Messy.md", "Work"), root.list()!!.toSet())
    }

    @Test fun upgradeFrom1_16_withOldStartupStamps_writesNothing() = test {
        val before = notes()
        fs.setPref("indexed_notes_folder", root.absolutePath)
        fs.setPref("reserved_length_tags_version", "")
        val vm = newVm(); vm.bootstrap(app); advanceUntilIdle(); Thread.sleep(200); advanceUntilIdle()
        assertEquals(0, fs.writes.get())
        for ((f, text) in before) assertEquals(text, f.readText())
    }

    @Test fun openingAndClosingWithoutEdits_writesNothing() = test {
        notes()
        val vm = newVm(); startApp(vm)
        fs.resetCounts()
        for (rel in listOf("A.md", "Q.md", "Messy.md")) { open(vm, rel); close(vm) }
        assertEquals(0, fs.writes.get())
    }

    @Test fun togglingShapeTags_rewritesNothing() = test {
        notes()
        val vm = newVm(); startApp(vm)
        fs.resetCounts()
        vm.setReservedLengthTags(false); advanceUntilIdle()
        vm.setReservedLengthTags(true); advanceUntilIdle()
        assertEquals(0, fs.writes.get())
    }
}
