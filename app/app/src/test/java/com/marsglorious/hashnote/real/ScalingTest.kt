package com.marsglorious.hashnote.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * How save, load, index and search scale with 100, 1000 and 5000 notes on the JVM (real files,
 * real SQLite). These assert on SCALING with generous margins, never on exact milliseconds:
 *  - whole-folder work (walk, index build, cache read, search) may grow with the note count,
 *    but its cost per note must not blow up (that would mean quadratic behaviour);
 *  - single-note work (save one note, open one note) must not grow with the folder size.
 * Absolute phone timings come from the in-app self test, not from here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScalingTest : RealStackTest() {

    private data class Row(
        val n: Int, val walkMs: Double, val indexMs: Double, val cacheMs: Double,
        val coldStartMs: Double, val warmStartMs: Double,
        val searchMs: Double, val keystrokeMs: Double, val saveMs: Double, val openMs: Double,
    )

    private val words = listOf("meeting", "garden", "invoice", "holiday", "recipe", "budget", "train", "doctor",
        "birthday", "project", "kotlin", "piano", "market", "school", "coffee", "letter")

    private fun body(i: Int): String {
        val sb = StringBuilder()
        sb.append("Note number $i about ${words[i % words.size]} and ${words[(i * 7) % words.size]}.\n\n")
        repeat(4 + i % 6) { k -> sb.append("Line $k: ${words[(i + k) % words.size]} plans for the week, call back later.\n") }
        if (i % 3 == 0) sb.append("\n#${words[(i * 3) % words.size]}")
        return sb.toString()
    }

    private fun populate(n: Int, dir: File) {
        dir.mkdirs()
        for (i in 0 until n) {
            val sub = if (i % 10 == 0) File(dir, "Folder ${i % 7}").apply { mkdirs() } else dir
            File(sub, "Note $i.md").apply { writeText(body(i)); setLastModified(OLD + i * 1000L) }
        }
    }

    private inline fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }
    private fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]

    private suspend fun TestScope.measure(n: Int): Row {
        // Fresh folder + DB per size so sizes do not share caches.
        root = tmp.newFolder("notes-$n"); dbFile = File(tmp.root, "index-$n.db")
        populate(n, root)
        restartStack()

        val walkMs = ms { repo.refreshTree() }
        // Cold start = first launch / empty index: walk + read and index every note.
        val vmCold = newVm()
        val coldStartMs = ms { vmCold.refreshTree(); advanceUntilIdle() }
        assertEquals(n, vmCold.uiState.value.tree.notes.size)
        // Index build alone (enrich every note again), as a separate number.
        val notes = vmCold.uiState.value.tree.notes
        val indexMs = ms { for (note in notes) repo.readNote(note.path) }
        val cacheMs = median((1..3).map { ms { repo.cachedNotes() } })
        kill(vmCold)

        // Warm start = normal launch: index cache shown, folder walked, nothing to re-index.
        restartStack()
        val vm = newVm()
        val warmStartMs = ms { startApp(vm) }
        assertEquals(n, vm.uiState.value.tree.notes.size)

        val searchMs = repo.cachedNotes().let { all -> median((1..5).map { ms { repo.search("meeting", all) } }) }
        // Per keystroke through the view model (debounce is virtual time, so this is pure work).
        val keystrokes = listOf("m", "me", "mee", "meet", "meeti", "meetin", "meeting").map { q ->
            ms { vm.setQuery(q); advanceUntilIdle() }
        }
        val keystrokeMs = median(keystrokes)
        assertTrue(vm.uiState.value.visibleNotes.isNotEmpty())
        vm.setQuery(""); advanceUntilIdle()

        val target = File(root, "Note 1.md").absolutePath
        val saveMs = median((1..15).map { k -> ms { repo.write(target, root.absolutePath, body(1) + "edit $k", 0L) } })
        val openMs = median((1..15).map { ms { repo.read(target) } })
        kill(vm)
        return Row(n, walkMs, indexMs, cacheMs, coldStartMs, warmStartMs, searchMs, keystrokeMs, saveMs, openMs)
    }

    @Test fun scalingWith100_1000_5000Notes() = test {
        measure(50)   // warm-up: JIT, SQLite, Robolectric class loading
        val rows = listOf(100, 1000, 5000).map { measure(it) }

        val fmt = { d: Double -> "%8.1f".format(d) }
        println("\nJVM scaling (ms)      walk    index    cache  coldStart warmStart  search keystroke   save    open")
        for (r in rows) println("  %5d notes  ".format(r.n) + listOf(r.walkMs, r.indexMs, r.cacheMs, r.coldStartMs,
            r.warmStartMs, r.searchMs, r.keystrokeMs, r.saveMs, r.openMs).joinToString(" ") { fmt(it) })

        val (small, mid, big) = rows
        val floor = 5.0   // ignore noise below a few ms
        fun perNote(t: Double, n: Int) = maxOf(t, floor) / n
        // Whole-folder work: per-note cost at 5000 may be at most 4x the per-note cost at 1000.
        for ((name, pick) in listOf<Pair<String, (Row) -> Double>>(
            "walk" to { it.walkMs }, "index build" to { it.indexMs }, "cache read" to { it.cacheMs },
            "cold start" to { it.coldStartMs }, "warm start" to { it.warmStartMs },
            "search" to { it.searchMs }, "search per keystroke" to { it.keystrokeMs },
        )) {
            val a = perNote(pick(mid), mid.n); val b = perNote(pick(big), big.n)
            assertTrue("$name looks worse than linear: ${pick(mid)} ms @1000 vs ${pick(big)} ms @5000", b <= a * 4)
        }
        // Single-note work must not grow with folder size (generous: 10x or +50 ms).
        for ((name, pick) in listOf<Pair<String, (Row) -> Double>>("save one note" to { it.saveMs }, "open one note" to { it.openMs })) {
            assertTrue("$name grows with folder size: ${pick(small)} ms @100 vs ${pick(big)} ms @5000",
                pick(big) <= maxOf(pick(small) * 10, pick(small) + 50))
        }
    }
}
