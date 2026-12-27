package com.marsglorious.hashnote.selftest

import android.content.Context
import android.os.Build
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.marsglorious.hashnote.App
import com.marsglorious.hashnote.BuildConfig
import com.marsglorious.hashnote.CrashReporter
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.SearchIndex
import com.marsglorious.hashnote.viewmodel.AppViewModel
import com.marsglorious.hashnote.viewmodel.EditorMode
import com.marsglorious.hashnote.viewmodel.Screen
import com.marsglorious.hashnote.viewmodel.SortMode
import com.marsglorious.hashnote.viewmodel.UiState
import com.marsglorious.hashnote.viewmodel.noteNeedsEnrichment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File

/**
 * The on-device test suite behind the "Run tests" button.
 *
 * Everything runs against the REAL app code (repository, SQLite index, view model and, when a
 * [UiDriver] is given, the real Compose screens) on the phone's real storage, inside a fresh
 * sandbox folder with its own database. Only fake notes are made, and the whole sandbox is
 * deleted at the end. The real notes are never opened: see [SelfTestGuard].
 *
 * Cases marked known-bug reproduce bugs found by the JVM tests; the report says whether each
 * one still happens on this phone.
 */
class SelfTestRunner(
    private val ctx: Context,
    private val app: App,
    private val sizes: List<Int> = listOf(100, 1000, 5000),
    private val ui: UiDriver? = null,
    private val onProgress: (Progress) -> Unit = {},
    private val sandboxFactory: () -> SelfTestSandbox = { SelfTestSandbox.forApp(ctx) },
    /** How long to wait for "nothing changes any more" after an action. */
    private val quietMs: Long = 250,
) {
    private val results = mutableListOf<CaseResult>()
    private val timings = mutableListOf<TimingRow>()
    private val stacks = mutableListOf<Stack>()
    private lateinit var sb: SelfTestSandbox
    private var done = 0
    private var total = 1

    private val OLD = 1_600_000_000_000L

    suspend fun run(): SelfTestReport {
        val start = System.currentTimeMillis()
        val header = listOf(
            "App ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${if (BuildConfig.DEBUG) "DEBUG build" else "release-signed, not debuggable"}",
            "Phone ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
        )
        sb = try {
            sandboxFactory()
        } catch (e: SecurityException) {
            val r = CaseResult("Safety", "Sandbox guard", Status.FAIL, null, "REFUSED TO RUN: ${e.message}")
            return SelfTestReport(start, System.currentTimeMillis(), header, listOf(r), emptyList(), "nothing created")
        }
        val steps = plan()
        total = steps.size
        var cleanup: String
        try {
            for ((label, step) in steps) {
                onProgress(Progress(done, total, label))
                step()
                done++
            }
        } finally {
            onProgress(Progress(done, total, "Cleaning up"))
            runCatching { ui?.host(null) }
            runCatching { ui?.unlockOrientation() }
            for (s in stacks) runCatching { s.dispose() }
            val ok = sb.destroy()
            cleanup = if (ok) "sandbox deleted (${sb.dir.name}); the real notes were never opened"
                      else "COULD NOT DELETE sandbox ${sb.dir.absolutePath}"
        }
        return SelfTestReport(start, System.currentTimeMillis(),
            header + "Sandbox: ${sb.dir.absolutePath}", results.toList(), timings.toList(), cleanup)
    }

    // ── plan ─────────────────────────────────────────────────────────────────

    private fun plan(): List<Pair<String, suspend () -> Unit>> = buildList {
        add("Safety checks" to ::safetyCases)
        add("Storage" to ::storageCases)
        add("Saving" to ::savingCases)
        add("Search" to ::searchCases)
        add("App killed / restarted" to ::lifecycleCases)
        for (n in sizes) add("Timing with $n notes" to { timingCases(n) })
        if (ui != null) {
            val uiN = sizes.firstOrNull { it >= 1000 } ?: sizes.last()
            add("Real screens with $uiN notes" to { uiCases(uiN) })
        }
    }

    // ── safety ───────────────────────────────────────────────────────────────

    private suspend fun safetyCases() {
        val bases = SelfTestGuard.allowedBases(ctx)
        val protected = SelfTestGuard.protectedPaths(ctx, null)
        case("Safety", "Sandbox is inside this test app's private storage") {
            sb.recheck()?.let { throw IllegalStateException("guard refused its own sandbox: $it") }
            check(ctx.packageName.endsWith(".selftest") || BuildConfig.DEBUG) { "not running as the separate test app" }
        }
        case("Safety", "Guard refuses the real app's folders and shared storage") {
            @Suppress("DEPRECATION")
            val shared = android.os.Environment.getExternalStorageDirectory()
            val targets = protected.map { File(it, "${SelfTestGuard.SANDBOX_PREFIX}x") } +
                File(shared, "${SelfTestGuard.SANDBOX_PREFIX}x") +
                File(shared, "Documents/${SelfTestGuard.SANDBOX_PREFIX}x")
            for (t in targets) check(SelfTestGuard.refusal(t, bases, protected) != null) { "guard accepted $t" }
        }
        case("Safety", "Test database is separate from the app's own database") {
            val real = File(ctx.filesDir, com.marsglorious.hashnote.App.DB_NAME).canonicalFile
            check(stack("safety").db.canonicalFile != real)
            sb.requireInside(stack("safety").db)
        }
    }

    // ── storage ──────────────────────────────────────────────────────────────

    private suspend fun storageCases() {
        val s = stack("storage")
        case("Storage", "Write and read back (unicode name and body)") {
            val f = s.put("Café 日記 🎉.md", "Grüße 🍕 — 中文\nline 2", OLD)
            expect("Grüße 🍕 — 中文\nline 2", s.repo.read(f.absolutePath))
        }
        case("Storage", "Modified time can be preserved (needed for 'no needless rewrites')") {
            val f = s.put("mtime.md", "x", OLD)
            check(f.lastModified() == OLD) { "phone storage did not keep the set mtime: ${f.lastModified()}" }
        }
        case("Storage", "Rename to an existing name keeps both notes") {
            s.put("Shopping.md", "first", OLD); s.put("Draft.md", "second", OLD)
            s.load(); s.open("Draft.md"); s.title("Shopping"); s.closeNote()
            expect("first", s.f("Shopping.md").readText()); expect("second", s.f("Shopping (2).md").readText())
        }
        case("Storage", "Long Japanese title is applied as the file name") {
            s.put("Untitled.md", "body", OLD); s.load()
            s.open("Untitled.md"); s.title("日本語のとても長いタイトル".repeat(12)); s.closeNote()
            check(s.dir.list()!!.any { it.startsWith("日本語のとても長いタイトル") }) { "still called Untitled" }
        }
        case("Storage", "Case-only rename (shopping -> Shopping) is applied") {
            s.put("lower.md", "x", OLD); s.load()
            s.open("lower.md"); s.title("Lower"); s.closeNote()
            check(s.dir.list()!!.contains("Lower.md")) { "file still named lower.md" }
        }
        case("Storage", "Restore from trash when the name is taken keeps both") {
            s.put("Plan.md", "old plan", OLD); s.load()
            val n = s.note("Plan.md"); main { s.vm.deleteToTrash(n.path, n.parent) }; s.idle()
            s.put("Plan.md", "new plan", OLD + 1000); main { s.vm.refreshTree() }; s.idle()
            main { s.vm.restoreFromTrash(File(s.dir, "Trash/Plan.md").absolutePath) }; s.idle()
            val bodies = s.dir.walk().filter { it.isFile && it.name.startsWith("Plan") && it.parentFile?.name != "Trash" }
                .map { it.readText() }.toList().sorted()
            expect(listOf("new plan", "old plan"), bodies)
        }
        case("Storage", "Move into a folder that has the same name keeps both") {
            s.put("Ideas.md", "root ideas", OLD); s.put("Work/Ideas.md", "work ideas", OLD); s.load()
            val n = s.note("Ideas.md")
            main { s.vm.startMove(n.path, n.parent); s.vm.completeFolderPicker(s.f("Work").absolutePath) }; s.idle()
            val bodies = s.dir.walk().filter { it.isFile && it.name.startsWith("Ideas") }.map { it.readText() }.toList()
            expect(listOf("root ideas", "work ideas"), bodies.sorted())
        }
        case("Storage", "Trashing two notes with the same name keeps both in Trash") {
            s.put("Todo.md", "first todo", OLD); s.put("Errands/Todo.md", "errand todo", OLD); s.load()
            for (rel in listOf("Todo.md", "Errands/Todo.md")) {
                val n = s.note(rel); main { s.vm.deleteToTrash(n.path, n.parent) }; s.idle()
            }
            val trashed = s.f("Trash").listFiles()!!.filter { it.name.startsWith("Todo") }.map { it.readText() }.sorted()
            expect(listOf("errand todo", "first todo"), trashed)
        }
        case("Storage", "Note edited outside the app shows its new text after refresh",
            known = "External edits keep the old preview/tags in the list and the old text in search") {
            s.put("Sync.md", "old words", OLD); s.load()
            s.put("Sync.md", "fresh words", OLD + 60_000); main { s.vm.refreshTree() }; s.idle()
            check(s.note("Sync.md").preview.contains("fresh")) { "preview still: ${s.note("Sync.md").preview}" }
        }
    }

    // ── saving ───────────────────────────────────────────────────────────────

    private suspend fun savingCases() {
        val s = stack("saving")
        case("Saving", "Type, close, reopen: text is on disk") {
            s.put("A.md", "Milk", OLD); s.load()
            s.open("A.md"); s.typeBody("\nEggs"); s.closeNote()
            check(s.f("A.md").readText().startsWith("Milk\nEggs")) { "on disk: ${s.f("A.md").readText()}" }
            s.open("A.md"); check(s.state().editingBody.text.startsWith("Milk\nEggs")); s.closeNote()
        }
        case("Saving", "Autosave writes after a pause, exactly once for fast typing") {
            s.put("B.md", "x", OLD); s.load(); s.open("B.md")
            s.fs.resetCounts()
            s.typeBody("quick brown fox", gapMs = 40)
            delay(900); s.idle()
            expect("xquick brown fox", s.f("B.md").readText())
            check(s.fs.writes.get() == 1) { "${s.fs.writes.get()} writes for one burst of typing" }
            s.closeNote()
        }
        case("Saving", "A restart never rewrites any note") {
            s.put("R1.md", "Buy milk.", OLD); s.put("R2.md", "\"Stay hungry\" - Steve Jobs", OLD)
            s.restart(); s.fs.resetCounts(); s.start(); s.restart(); s.start()
            expect(0, s.fs.writes.get()); expect(OLD, s.f("R1.md").lastModified()); expect(OLD, s.f("R2.md").lastModified())
        }
        case("Saving", "Open and close without edits never touches the file") {
            val f = s.put("C.md", "untouched", OLD); s.load()
            s.fs.resetCounts(); s.open("C.md"); s.closeNote()
            expect(0, s.fs.writes.get()); expect(OLD, f.lastModified())
        }
        case("Saving", "Moving the cursor does not rewrite the note") {
            val f = s.put("D.md", "some text", OLD); s.load(); s.open("D.md")
            val b = s.state().editingBody
            main { s.vm.onBodyChange(b.copy(selection = TextRange(4))) }
            delay(900); s.idle()
            s.closeNote()
            expect(OLD, f.lastModified())
        }
        case("Saving", "Undo after an autosave, then a quick close, is saved") {
            val f = s.put("U.md", "original", OLD); s.load(); s.open("U.md")
            s.typeBody(" typed", 20); delay(900); s.idle()
            expect("original typed", f.readText())
            main { s.vm.undo() }; s.closeNote()
            expect("original", f.readText())
        }
        case("Saving", "A new note left empty leaves no file") {
            val before = s.dir.list()!!.toSet()
            main { s.vm.newNote() }; s.await("editor") { it.screen == Screen.EDITOR }; s.closeNote()
            expect(before, s.dir.list()!!.toSet())
        }
        case("Saving", "Switching notes before autosave keeps each note's text") {
            s.put("E.md", "alpha", OLD); s.put("F.md", "beta", OLD); s.load()
            s.open("E.md"); s.typeBody(" one", 20)
            main { s.vm.closeEditor(); s.vm.openNote(s.note("F.md")) }
            s.await("F open") { it.screen == Screen.EDITOR && it.editingPath == s.f("F.md").absolutePath }
            s.typeBody(" two", 20); delay(900); s.closeNote()
            check(s.f("E.md").readText().startsWith("alpha one")); check(s.f("F.md").readText().startsWith("beta two"))
        }
        case("Saving", "Trash and restore round trip") {
            s.put("G.md", "keep me", OLD); s.load()
            val n = s.note("G.md"); main { s.vm.deleteToTrash(n.path, n.parent) }; s.idle()
            check(!s.f("G.md").exists() && s.f("Trash/G.md").exists())
            main { s.vm.restoreFromTrash(s.f("Trash/G.md").absolutePath) }; s.idle()
            expect("keep me", s.f("G.md").readText())
        }
    }

    // ── search ───────────────────────────────────────────────────────────────

    private val pad = "Filler line that says nothing in particular.\n".repeat(6)

    private suspend fun searchCases() {
        val s = stack("search")
        s.put("Deep.md", pad + "we saw a zebra at CAFÉ Ärger, ate 🍕, #todo\n", OLD)
        s.put("Both.md", pad + "need eggs and also milk\n", OLD + 1)
        s.put("MilkOnly.md", pad + "milk only\n", OLD + 2)
        s.put("Paris.md", "Trip planning: hotels", OLD - 10)
        for (i in 1..3) s.put("Mention $i.md", pad + "passing mention of paris\n", OLD + 10 + i)
        s.load()
        case("Search", "Word deep in the body is found") { expect(listOf("Deep"), s.search("zebra")) }
        case("Search", "Partial word and ASCII case") { expect(listOf("Deep"), s.search("ZEB")) }
        case("Search", "Accented capitals in the body (café finds CAFÉ) — Android SQLite") {
            expect(listOf("Deep"), s.search("café")); expect(listOf("Deep"), s.search("ärger"))
        }
        case("Search", "Emoji and hashtag") { expect(listOf("Deep"), s.search("🍕")); expect(listOf("Deep"), s.search("#todo")) }
        case("Search", "Several words find notes with all of them") { expect(listOf("Both"), s.search("milk eggs")) }
        case("Search", "Best match first") {
            expect("Paris", s.search("paris").first())
        }
        case("Search", "Search stays applied after a background refresh") {
            s.search("zebra"); main { s.vm.refreshTree() }; s.idle()
            expect(listOf("Deep"), s.titles())
        }
        case("Search", "Tag search finds that tag only") {
            s.put("Homework.md", pad + "homework for #school\n", OLD); main { s.vm.refreshTree() }; s.idle()
            expect(listOf("Deep"), s.search("#todo")); expect(listOf("Homework"), s.search("#school"))
        }
        case("Search", "Fast typing shows only the final query's results") {
            for (q in listOf("z", "ze", "zeb", "zebr")) { main { s.vm.setQuery(q) }; delay(25) }
            s.setQueryAndWait("zebra"); s.idle(); expect(listOf("Deep"), s.titles())
        }
        case("Search", "Clearing search restores the list") {
            s.search("zebra"); s.setQueryAndWait(""); s.idle()
            check(s.titles().size >= 6) { "list after clear: ${s.titles()}" }
        }
        case("Search", "Edited text is searchable after closing the note") {
            s.open("MilkOnly.md"); main { s.vm.onBodyChange(TextFieldValue(pad + "oat drink only\n", TextRange(0))) }; s.closeNote()
            expect(listOf("MilkOnly"), s.search("oat drink")); main { s.vm.setQuery("") }; s.idle()
        }
    }

    // ── lifecycle ────────────────────────────────────────────────────────────

    private suspend fun lifecycleCases() {
        val s = stack("lifecycle")
        case("App killed", "Killed after the autosave pause: body survives") {
            s.put("K.md", "before", OLD); s.load(); s.open("K.md"); s.typeBody(" after")
            delay(900); s.kill()
            expect("before after", s.f("K.md").readText())
        }
        case("App killed", "Killed after typing a title: title survives") {
            s.restart(); s.put("Untitled.md", "", OLD); s.load()
            s.open("Untitled.md"); s.title("Holiday plan"); s.typeBody("Pack bags"); delay(1500); s.kill()
            check(s.f("Holiday plan.md").exists()) { "files: ${s.dir.list()!!.toList()}" }
        }
        case("App killed", "Restart shows the same order and settings") {
            s.restart(); s.start()
            main { s.vm.setSortMode(SortMode.TITLE_ASC) }; s.idle()
            val before = s.titles()
            s.restart(); s.start()
            expect(SortMode.TITLE_ASC, s.state().sortMode); expect(before, s.titles())
        }
    }

    // ── timings ──────────────────────────────────────────────────────────────

    private val words = listOf("meeting", "garden", "invoice", "holiday", "recipe", "budget", "train", "doctor",
        "birthday", "project", "kotlin", "piano", "market", "school", "coffee", "letter")

    private fun body(i: Int) = buildString {
        append("Note number $i about ${words[i % words.size]} and ${words[(i * 7) % words.size]}.\n\n")
        repeat(4 + i % 6) { k -> append("Line $k: ${words[(i + k) % words.size]} plans for the week, call back later.\n") }
        if (i % 3 == 0) append("\n#${words[(i * 3) % words.size]}")
    }

    private fun time(metric: String, n: Int, ms: Double) { timings += TimingRow(metric, n, SelfTestReport.fmtMs(ms), ms) }

    private suspend fun timingCases(n: Int) {
        val s = stack("perf-$n")
        case("Timing $n", "Create $n note files on phone storage") {
            val ms = msOf { withContext(Dispatchers.IO) { for (i in 0 until n) {
                val sub = if (i % 10 == 0) "Folder ${i % 7}/" else ""
                s.put("${sub}Note $i.md", body(i), OLD + i * 1000L)
            } } }
            time("create files", n, ms)
        }
        case("Timing $n", "Cold start (first launch: walk folder + index every note)") {
            val ms = msOf {
                main { s.vm.refreshTree() }
                s.await("all $n indexed", timeoutMs = 600_000) { st -> st.tree.notes.size == n && st.tree.notes.none { noteNeedsEnrichment(it) } }
            }
            time("cold start", n, ms)
        }
        case("Timing $n", "Warm start (normal launch: cached list, then folder walk)") {
            s.restart()
            var firstList = 0.0
            val ms = msOf {
                val t0 = System.nanoTime()
                main { s.vm.bootstrap(app) }
                s.await("cached list", timeoutMs = 120_000) { it.tree.notes.size >= n }
                firstList = (System.nanoTime() - t0) / 1e6
                s.await("walk done", timeoutMs = 300_000) { it.initialLoadComplete && !it.isRefreshing }
                s.idle()
            }
            time("first list shown", n, firstList)
            time("warm start", n, ms)
            check(s.state().tree.notes.size == n) { "list has ${s.state().tree.notes.size} notes" }
        }
        case("Timing $n", "Index cache read") { time("cache read", n, median(3) { s.repo.cachedNotes() }) }
        case("Timing $n", "Search in index (raw)") { time("search (index)", n, s.repo.cachedNotes().let { all -> median(5) { s.repo.search("meeting", all) } }) }
        case("Timing $n", "Search per keystroke through the app (incl. 90 ms debounce)") {
            val per = mutableListOf<Double>()
            for (q in listOf("m", "me", "mee", "meet", "meeti", "meetin", "meeting")) {
                per += msOf { s.setQueryAndWait(q) }
            }
            time("search keystroke", n, per.sorted()[per.size / 2])
            check(s.titles().isNotEmpty()) { "no results for meeting" }
            main { s.vm.setQuery("") }; s.idle()
        }
        case("Timing $n", "Open a note") {
            val note = s.state().tree.notes.first { it.parent == s.dir.absolutePath }
            val ms = median(5) {
                main { s.vm.openNote(note) }; s.await("editor") { it.screen == Screen.EDITOR }
                main { s.vm.closeEditor() }; s.await("list") { it.screen == Screen.LIST }
            }
            time("open note", n, ms)
        }
        case("Timing $n", "Save one note (write + index)") {
            val p = s.f("Note 1.md").absolutePath
            var k = 0
            time("save note", n, median(9) { s.repo.write(p, s.dir.absolutePath, body(1) + "edit ${k++}", 0L) })
        }
        case("Timing $n", "Edit and close a note (save, rename check, list update)") {
            val note = s.state().tree.notes.first { it.parent == s.dir.absolutePath }
            s.idle()
            val ms = msOf {
                main { s.vm.openNote(note) }; s.await("editor") { it.screen == Screen.EDITOR }
                main { s.vm.onBodyChange(TextFieldValue(s.state().editingBody.text + " edited", TextRange(0))) }
                main { s.vm.closeEditor() }
                s.await("saved", 30_000) { File(note.path).readText().contains(" edited") }
            }
            time("edit + close", n, ms)
        }
        s.dispose()
    }

    // ── real screens ─────────────────────────────────────────────────────────

    private suspend fun uiCases(n: Int) {
        val ui = ui ?: return
        val s = stack("ui-$n")
        withContext(Dispatchers.IO) { for (i in 0 until n) s.put("Note $i.md", body(i), OLD + i * 1000L) }
        s.start()
        s.await("all indexed", 600_000) { st -> st.tree.notes.size == n && st.tree.notes.none { noteNeedsEnrichment(it) } }
        case("Real screens", "Show the note list with $n notes") {
            val ms = msOf { ui.host(s.vm); ui.frames(2) }
            time("list first frame", n, ms)
        }
        case("Real screens", "Scroll the list (injected finger drags)") {
            val st = ui.scroll(flings = 8)
            time("scroll frame median", n, st.medianMs); time("scroll frame p95", n, st.p95Ms)
            timings += TimingRow("scroll janky frames", n, "%.0f%%".format(st.jankPct), st.jankPct)
            check(st.frames > 10) { "only ${st.frames} frames recorded" }
            caseNote = st.toString()
        }
        case("Real screens", "Open a note to first editor frame") {
            val note = s.state().visibleNotes.first()
            val ms = msOf { main { s.vm.openNote(note) }; s.await("editor") { it.screen == Screen.EDITOR }; ui.frames(2) }
            time("open note (screen)", n, ms)
        }
        case("Real screens", "Tap the body, keyboard opens, typed keys reach the note and are saved") {
            ui.tap(0.5f, 0.45f); ui.frames(10); delay(600)
            val kb = ui.keyboardVisible()
            val before = s.state().editingBody.text
            val lat = ui.type(" Hello phone")
            delay(900); s.idle()
            val after = s.state().editingBody.text
            check(after.length == before.length + " Hello phone".length) { "typed text did not arrive (keyboard ${if (kb) "shown" else "not shown"})" }
            timings += TimingRow("key to frame (median)", n, SelfTestReport.fmtMs(lat.sorted()[lat.size / 2]), lat.sorted()[lat.size / 2])
            timings += TimingRow("key to frame (worst)", n, SelfTestReport.fmtMs(lat.max()), lat.max())
            val path = s.state().editingPath!!
            check(File(path).readText().contains("Hello phone")) { "typed text not autosaved" }
            if (!kb) throw IllegalStateException("text arrived but the on-screen keyboard did not open")
        }
        case("Real screens", "Rotate while editing: text and screen survive") {
            val text = s.state().editingBody.text
            ui.hideKeyboard()
            val ms = ui.rotate(landscape = true)
            time("rotate (recreate)", n, ms)
            expect(Screen.EDITOR, s.state().screen); expect(text, s.state().editingBody.text)
            ui.rotate(landscape = false); ui.unlockOrientation()
            expect(text, s.state().editingBody.text)
        }
        case("Real screens", "Reader view and back to the list") {
            main { s.vm.toggleEditorMode() }; ui.frames(3)
            expect(EditorMode.RENDER, s.state().editorMode)
            main { s.vm.closeEditor() }; s.await("list") { it.screen == Screen.LIST }; ui.frames(3)
        }
        case("Real screens", "Search on screen while scrolling results") {
            s.setQueryAndWait("garden")
            ui.frames(3); ui.scroll(flings = 3)
            main { s.vm.setQuery("") }; s.idle()
        }
        case("Real screens", "Trash and settings screens open") {
            main { s.vm.openTrash() }; s.await("trash") { it.screen == Screen.TRASH }; ui.frames(3)
            main { s.vm.openSettings() }; s.await("settings") { it.screen == Screen.SETTINGS }; ui.frames(3)
            main { s.vm.backToList() }; ui.frames(2)
        }
        ui.host(null)
        s.dispose()
    }

    // ── machinery ────────────────────────────────────────────────────────────

    /** Extra information a passing case wants shown in the report. */
    private var caseNote = ""

    private suspend fun case(group: String, name: String, known: String? = null, block: suspend () -> Unit) {
        onProgress(Progress(done, total, "$group: $name"))
        caseNote = ""
        CrashReporter.clear(ctx)
        val t0 = System.nanoTime()
        val error: Throwable? = try {
            withTimeout(900_000) { block() }; null
        } catch (e: TimeoutCancellationException) {
            IllegalStateException("timed out")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            t
        }
        val ms = (System.nanoTime() - t0) / 1e6
        val crash = CrashReporter.lastReport(ctx)?.lineSequence()?.firstOrNull { it.startsWith("where:") }
        val msg = listOfNotNull(error?.let { it.message ?: it.javaClass.simpleName }, crash?.let { "app reported error ($it)" })
            .joinToString("; ")
        val status = when {
            known == null && error == null -> Status.PASS
            known == null -> Status.FAIL
            error != null -> Status.KNOWN_BUG
            else -> Status.KNOWN_BUG_NOT_SEEN
        }
        val detail = when (status) {
            Status.KNOWN_BUG -> "$known — $msg"
            Status.KNOWN_BUG_NOT_SEEN -> "$known — did not happen here"
            else -> listOf(msg, caseNote).filter { it.isNotBlank() }.joinToString("; ")
        }
        results += CaseResult(group, name, status, ms, detail)
    }

    private fun stack(name: String): Stack =
        stacks.firstOrNull { it.name == name } ?: Stack(name).also { stacks += it }

    private suspend fun <T> main(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private inline fun msOf(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }

    private suspend fun median(times: Int, block: suspend () -> Unit): Double {
        val xs = (1..times).map { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e6 }.sorted()
        return xs[xs.size / 2]
    }

    private fun <T> expect(expected: T, actual: T) {
        if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>")
    }

    /** One isolated note folder + database + repository + view model inside the sandbox. */
    private inner class Stack(val name: String) {
        val dir = File(sb.notesDir, name).apply { sb.requireInside(this); mkdirs() }
        val db = File(sb.dir, "$name.db").also { sb.requireInside(it) }
        val fs = CountingSandboxFileStore(ctx, dir.absolutePath)
        var index = SearchIndex(db.absolutePath)
        var repo = NoteRepository(app, index, fs)
        private var store = ViewModelStore()
        var vm: AppViewModel = makeVm()

        private fun makeVm(): AppViewModel {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    AppViewModel(app, repo, storagePermissionOverride = { true }, checkUpdatesOnStart = false) as T
            }
            return ViewModelProvider(store, factory)[AppViewModel::class.java]
        }

        fun f(rel: String) = File(dir, rel)
        fun put(rel: String, body: String, mtime: Long? = null): File {
            val file = f(rel); sb.requireInside(file)
            file.parentFile?.mkdirs(); file.writeText(body)
            if (mtime != null) file.setLastModified(mtime)
            return file
        }
        fun state(): UiState = vm.uiState.value
        fun titles(): List<String> = state().visibleNotes.map { it.title }
        fun note(rel: String): Note = state().tree.notes.firstOrNull { it.path == f(rel).absolutePath }
            ?: error("$rel not in list")

        suspend fun await(what: String, timeoutMs: Long = 20_000, cond: (UiState) -> Boolean) {
            val end = System.currentTimeMillis() + timeoutMs
            while (!cond(state())) {
                if (System.currentTimeMillis() > end) throw IllegalStateException("timed out waiting for $what")
                delay(5)
            }
        }
        /** Wait until the screen state stops changing (refresh, indexing, saves have settled). */
        suspend fun idle(timeoutMs: Long = 60_000) {
            val end = System.currentTimeMillis() + timeoutMs
            var last = state(); var stableSince = System.currentTimeMillis()
            while (System.currentTimeMillis() < end) {
                delay(20)
                val now = state()
                if (now !== last || now.isRefreshing || now.isSaving) { last = now; stableSince = System.currentTimeMillis() }
                else if (System.currentTimeMillis() - stableSince >= quietMs) return
            }
        }
        suspend fun load() { main { vm.refreshTree() }; await("load") { it.initialLoadComplete && !it.isRefreshing }; idle() }
        suspend fun start() {
            main { vm.bootstrap(app) }
            await("start", 300_000) { it.folderKnown && it.initialLoadComplete && !it.isRefreshing }; idle()
        }
        suspend fun open(rel: String) {
            main { vm.openNote(note(rel)) }
            await("open $rel") { it.screen == Screen.EDITOR && it.editingPath == f(rel).absolutePath }
        }
        suspend fun closeNote() { main { vm.closeEditor() }; await("close") { it.screen == Screen.LIST }; idle() }
        suspend fun title(t: String) { main { vm.onTitleChange(TextFieldValue(t, TextRange(t.length))) } }
        suspend fun typeBody(text: String, gapMs: Long = 40) {
            for (ch in text) {
                main {
                    val cur = vm.uiState.value.editingBody.text + ch
                    vm.onBodyChange(TextFieldValue(cur, TextRange(cur.length)))
                }
                delay(gapMs)
            }
        }
        /** Set the query and wait until the view model says that search finished. */
        suspend fun setQueryAndWait(q: String, timeoutMs: Long = 60_000) {
            val before = vm.searchDone.value.seq
            main { vm.setQuery(q) }
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val d = vm.searchDone.value
                if (d.seq > before && d.query == q) return
                if (System.currentTimeMillis() > end) throw IllegalStateException("timed out waiting for search '$q'")
                delay(2)
            }
        }
        suspend fun search(q: String): List<String> { setQueryAndWait(q); idle(); return titles() }
        suspend fun kill() { main { store.clear() } }
        suspend fun restart() {
            kill()
            val prefs = fs.prefsSnapshot()
            index.close()
            index = SearchIndex(db.absolutePath)
            fs.restorePrefs(prefs)
            repo = NoteRepository(app, index, fs)
            store = ViewModelStore()
            vm = main { makeVm() }
        }
        fun dispose() {
            runCatching { store.clear() }
            runCatching { index.close() }
        }
    }
}
