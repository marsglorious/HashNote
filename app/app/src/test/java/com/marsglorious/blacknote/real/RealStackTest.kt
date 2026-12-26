package com.marsglorious.blacknote.real

import android.content.Context
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.blacknote.App
import com.marsglorious.blacknote.CrashReporter
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.NoteRepository
import com.marsglorious.blacknote.data.SearchIndex
import com.marsglorious.blacknote.selftest.SandboxFileStore
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Base class for tests that run the REAL stack: real files in a temp folder, the real SQLite
 * [SearchIndex], the real [NoteRepository] and the real [AppViewModel]. Nothing is mocked.
 *
 * The repository's IO work runs on the test dispatcher, so the view model's delays (autosave
 * 500 ms, search debounce 90 ms) run on virtual time and every test is deterministic.
 * The only substitute is [SandboxFileStore], which keeps settings in memory instead of
 * DataStore (DataStore never settles under a virtual clock). Settings persistence through the
 * real DataStore is covered separately in SettingsPersistenceTest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class RealStackTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val knownBugs = KnownBugRule()

    protected val dispatcher = StandardTestDispatcher()
    protected val app: App get() = ApplicationProvider.getApplicationContext<Context>() as App

    protected lateinit var root: File
    protected lateinit var dbFile: File
    protected lateinit var fs: CountingFileStore
    protected lateinit var index: SearchIndex
    protected lateinit var repo: NoteRepository

    private val stores = mutableListOf<ViewModelStore>()

    @Before
    fun setUpRealStack() {
        Dispatchers.setMain(dispatcher)
        root = tmp.newFolder("notes")
        dbFile = File(tmp.root, "index.db")
        fs = CountingFileStore(app, root.absolutePath)
        index = SearchIndex(dbFile.absolutePath)
        repo = NoteRepository(app, index, fs, dispatcher, dispatcher)
        CrashReporter.clear(app)
    }

    @After
    fun tearDownRealStack() {
        stores.forEach { it.clear() }
        Dispatchers.resetMain()
    }

    /** A view model owned by a ViewModelStore, so [kill] can destroy it like process death. */
    protected fun newVm(r: NoteRepository = repo): AppViewModel {
        val store = ViewModelStore().also { stores += it }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                AppViewModel(app, r, storagePermissionOverride = { true }, checkUpdatesOnStart = false) as T
        }
        val vm = ViewModelProvider(store, factory)[AppViewModel::class.java]
        vmStores[vm] = store
        return vm
    }
    private val vmStores = HashMap<AppViewModel, ViewModelStore>()

    /** Simulates the app process being killed: the view model's scope is cancelled mid-flight. */
    protected fun kill(vm: AppViewModel) { vmStores.remove(vm)?.clear() }

    /** "Restart" the app: a fresh index connection and repository over the same files and DB. */
    protected fun restartStack() {
        val prefs = fs.prefsSnapshot()
        fs = CountingFileStore(app, root.absolutePath).also { it.restorePrefs(prefs) }
        index = SearchIndex(dbFile.absolutePath)
        repo = NoteRepository(app, index, fs, dispatcher, dispatcher)
    }

    protected fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    // ── files ────────────────────────────────────────────────────────────────

    protected fun file(rel: String): File = File(root, rel)

    /** Write a note straight to disk (as if it already existed, or was made outside the app). */
    protected fun put(rel: String, body: String, mtime: Long? = null): File {
        val f = file(rel)
        f.parentFile?.mkdirs()
        f.writeText(body)
        if (mtime != null) f.setLastModified(mtime)
        return f
    }

    protected val OLD = 1_600_000_000_000L      // 2020-09-13, a fixed "long ago" mtime
    protected val OLDER = 1_500_000_000_000L

    // ── view model driving ───────────────────────────────────────────────────

    /** First load, as after launch: walk the tree and finish the enrich/index pass. */
    protected suspend fun TestScope.load(vm: AppViewModel) {
        vm.refreshTree(); advanceUntilIdle()
    }

    /**
     * Real app start: bootstrap() loads settings, shows the index cache, then walks the folder.
     * The one-time reserved-tag pass is marked done (as for a returning user) because it runs
     * on Dispatchers.IO outside virtual time; ReservedTagsTest covers that pass on its own.
     */
    protected suspend fun TestScope.startApp(vm: AppViewModel) {
        fs.setPref(AppViewModel.PREF_RESERVED_TAGS_VERSION, AppViewModel.RESERVED_TAGS_VERSION)
        vm.bootstrap(app); advanceUntilIdle()
    }

    protected fun AppViewModel.note(rel: String): Note =
        uiState.value.tree.notes.firstOrNull { it.path == file(rel).absolutePath }
            ?: error("note $rel not in tree: ${uiState.value.tree.notes.map { it.path.removePrefix(root.path) }}")

    protected suspend fun TestScope.open(vm: AppViewModel, rel: String) {
        vm.openNote(vm.note(rel)); advanceUntilIdle()
        check(vm.uiState.value.screen == Screen.EDITOR) { "editor did not open for $rel" }
    }

    /** Type text at the end of the body the way the IME does: one onValueChange per character. */
    protected fun TestScope.typeBody(vm: AppViewModel, text: String, gapMs: Long = 40) {
        for (ch in text) {
            val cur = vm.uiState.value.editingBody.text + ch
            vm.onBodyChange(TextFieldValue(cur, TextRange(cur.length)))
            advanceTimeBy(gapMs); runCurrent()
        }
    }

    protected fun TestScope.setBody(vm: AppViewModel, text: String) {
        vm.onBodyChange(TextFieldValue(text, TextRange(text.length))); runCurrent()
    }

    protected fun TestScope.setTitle(vm: AppViewModel, text: String) {
        vm.onTitleChange(TextFieldValue(text, TextRange(text.length))); runCurrent()
    }

    protected suspend fun TestScope.close(vm: AppViewModel) {
        vm.closeEditor(); advanceUntilIdle()
    }

    protected suspend fun TestScope.search(vm: AppViewModel, q: String): List<String> {
        vm.setQuery(q); advanceUntilIdle()
        return vm.visibleTitles()
    }

    protected fun AppViewModel.visibleTitles(): List<String> = uiState.value.visibleNotes.map { it.title }

    protected fun lastCrash(): String? = CrashReporter.lastReport(app)

    protected fun assertNoCrashReport() {
        val r = lastCrash()
        if (r != null) throw AssertionError("app reported an error:\n$r")
    }
}

/** SandboxFileStore that counts note-file writes, so tests can catch needless rewrites. */
class CountingFileStore(ctx: Context, folder: String) : SandboxFileStore(ctx, folder) {
    val writes = AtomicInteger()
    val writtenPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
    override fun writeText(path: String, text: String): Boolean {
        writes.incrementAndGet(); writtenPaths += path
        return super.writeText(path, text)
    }
    fun resetCounts() { writes.set(0); writtenPaths.clear() }
}

internal fun assertPresent(msg: String, value: Any?) = assertNotNull(msg, value)
