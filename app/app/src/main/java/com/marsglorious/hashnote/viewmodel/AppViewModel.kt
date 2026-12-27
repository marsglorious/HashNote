package com.marsglorious.hashnote.viewmodel

import android.content.Context
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.marsglorious.hashnote.App
import com.marsglorious.hashnote.CrashReporter
import com.marsglorious.hashnote.data.AutoTags
import com.marsglorious.hashnote.data.FolderInfo
import com.marsglorious.hashnote.data.FormatKind
import com.marsglorious.hashnote.data.Hashtags
import com.marsglorious.hashnote.data.MarkdownFormat
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.NoteRating
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.SearchHit
import com.marsglorious.hashnote.data.TreeSnapshot
import com.marsglorious.hashnote.data.applyRatingToBody
import com.marsglorious.hashnote.data.extractMeta
import com.marsglorious.hashnote.data.foldersFromNotes
import com.marsglorious.hashnote.data.titleFromFileName
import com.marsglorious.hashnote.update.UpdateInfo
import com.marsglorious.hashnote.update.Updater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

enum class Screen { LIST, EDITOR, TRASH, SETTINGS }
enum class ListViewMode { LIST, COLLAGE }
enum class EditorMode { EDIT, RENDER }

/** How the note list is ordered. Pinned notes always sort first regardless of mode. */
enum class SortMode(val label: String) {
    DATE_DESC("Newest first"),
    DATE_ASC("Oldest first"),
    MODIFIED_DESC("Recently edited"),
    TITLE_ASC("Title A–Z"),
}

/** Pinned first, then the chosen order; the path breaks ties so the order never jumps. */
fun noteComparator(sortMode: SortMode, pinned: Set<String>): Comparator<Note> {
    val pathTie = compareBy<Note> { it.path }
    val base: Comparator<Note> = when (sortMode) {
        SortMode.DATE_DESC     -> compareByDescending<Note> { it.displayMillis }.then(pathTie)
        SortMode.DATE_ASC      -> compareBy<Note>           { it.displayMillis }.then(pathTie)
        SortMode.MODIFIED_DESC -> compareByDescending<Note> { it.modifiedMillis }.then(pathTie)
        SortMode.TITLE_ASC     -> compareBy<Note>           { it.title.lowercase() }.then(pathTie)
    }
    return compareByDescending<Note> { it.path in pinned }.then(base)
}

data class UiState(
    val screen: Screen = Screen.LIST,
    val listMode: ListViewMode = ListViewMode.LIST,
    val editorMode: EditorMode = EditorMode.EDIT,
    val hasFolder: Boolean = false,
    /** True when the app has a folder path but MANAGE_EXTERNAL_STORAGE hasn't been granted
     *  yet, meaning the file walk will return empty results on Android 11+. */
    val needsManagePermission: Boolean = false,
    /** False until bootstrap has resolved whether a folder is configured. Used to avoid
     *  flashing the "Pick a folder" screen during the brief async startup read. */
    val folderKnown: Boolean = false,
    /** False until the first tree load completes. Guards the "No notes yet" placeholder so it
     *  can't flash before notes have actually been loaded. */
    val initialLoadComplete: Boolean = false,
    val query: String = "",
    val tree: TreeSnapshot = TreeSnapshot.EMPTY,
    val expandedFolders: Set<String> = emptySet(),
    val visibleNotes: List<Note> = emptyList(),
    /** Path → (title char positions, preview char positions). Empty when not searching. */
    val searchHighlights: Map<String, Pair<List<Int>, List<Int>>> = emptyMap(),
    /** The query the shown results belong to (lags [query] while a search runs). */
    val searchedQuery: String = "",
    val sortMode: SortMode = SortMode.DATE_DESC,
    /** Whether the folder-path line is shown under each note in the list. */
    val showFileLocation: Boolean = true,
    val pinned: Set<String> = emptySet(),
    val trashNotes: List<Note> = emptyList(),
    val trashViewerNote: Note? = null,
    val trashViewerBody: String? = null,
    val selectedPaths: Set<String> = emptySet(),
    val editingPath: String? = null,
    val editingParent: String = "",
    val editingTitle: TextFieldValue = TextFieldValue(""),
    val editingBody: TextFieldValue = TextFieldValue(""),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val isSaving: Boolean = false,
    val isRefreshing: Boolean = false,
    val noteMenuFor: String? = null,
    val folderMenuFor: String? = null,
    val folderPickerFor: FolderPickerTask? = null,
    val showNewFolderDialog: Boolean = false,
    /** URI of the trash note awaiting "delete forever" confirmation, or null. */
    val confirmDeleteForever: String? = null,
    val confirmEmptyTrash: Boolean = false,
    val listScrollIndex: Int = 0,
    val listScrollOffset: Int = 0,
    /** One-shot: set when a newly-created note lands at the top of the list, so the list
     *  scrolls up to reveal it. Cleared by the UI once consumed. Other edits leave it false
     *  so the list stays where the user scrolled to. */
    val scrollListToTop: Boolean = false,
    val collageScrollIndex: Int = 0,
    val collageScrollOffset: Int = 0,
    /** Non-null when a newer build has been detected server-side and is ready to install. */
    val pendingUpdate: UpdateInfo? = null,
    val isDownloadingUpdate: Boolean = false,
    /** True while the hashtag suggestion picker row is visible above the format toolbar. */
    val hashtagPickerOpen: Boolean = false,
    /** Ranked hashtag suggestions for the current note; populated when [hashtagPickerOpen] = true. */
    val hashtagSuggestions: List<HashtagSuggestion> = emptyList(),
    /** When true, each suggestion chip shows the per-component score breakdown. */
    val showHashtagScoreDetails: Boolean = false,
    /** Tag name (no #) the user pinned as navigation context in render mode; null = folder-based nav. */
    val readerContext: String? = null,
    /** Paths of notes visited via wiki-link clicks, oldest first; back pops this stack. */
    val wikiLinkBackStack: List<String> = emptyList(),
    /** When true, auto-maintain reserved shape tags (#sentence/#line/#paragraph + #short/#long). */
    val reservedLengthTagsEnabled: Boolean = true,
    /** A short message for the user (a failed save, a folder that already exists). Not a crash. */
    val message: String? = null,
)

sealed class FolderPickerTask {
    data class Move(val paths: List<String>) : FolderPickerTask()
    data class Copy(val path: String) : FolderPickerTask()
}

/**
 * Screen state and every user action (docs/PLAN.md §7). The list and the search are in the first
 * half, the editor session and its one save routine in the second.
 */
class AppViewModel(
    private val app: App,
    private val repo: NoteRepository,
    /** Test seam: overrides the storage-permission check (the self-test app has no all-files access). */
    private val storagePermissionOverride: (() -> Boolean)? = null,
    /** Test seam: lets tests and the self-test app start without a network update check. */
    private val checkUpdatesOnStart: Boolean = true,
) : ViewModel() {
    private val _ui = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _ui.asStateFlow()

    /** One-shot (title, body) pairs for the system share sheet. Collected by MainActivity. */
    private val _shareEvents = MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 1)
    val shareEvents: SharedFlow<Pair<String, String>> = _shareEvents

    private val history = EditorHistory()
    private val updater = Updater(app)
    private var refreshJob: Job? = null
    private var readJob: Job? = null
    private var searchJob: Job? = null

    /** Bumped whenever the app adds, moves, renames or removes a note, so a folder walk that overlapped it is redone. */
    private var pathVersion = 0
    private fun pathsChanged() { pathVersion++ }

    init {
        // Any change to the notes while a query is active re-runs the search, so results never
        // go stale and never turn into the full list.
        viewModelScope.launch {
            _ui.map { it.tree }.distinctUntilChanged().collect { if (_ui.value.query.isNotBlank()) runSearch() }
        }
    }

    private fun storagePermissionGranted(): Boolean {
        storagePermissionOverride?.let { return it() }
        // Android 11+: MANAGE_EXTERNAL_STORAGE is needed to list .md files with java.io.File.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
            return android.os.Environment.isExternalStorageManager()
        return androidx.core.content.ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun bootstrap(@Suppress("UNUSED_PARAMETER") ctx: Context) {
        viewModelScope.launch {
            loadPersistedUiPrefs()
            val folderPath = repo.fs.getFolderPath()
            // The folder choice is remembered even while the permission is missing.
            val needsPermission = folderPath != null && !storagePermissionGranted()
            _ui.update { it.copy(hasFolder = folderPath != null, needsManagePermission = needsPermission, folderKnown = true) }
            if (folderPath != null && !needsPermission) loadNotes(folderPath)
        }
        if (checkUpdatesOnStart) checkForUpdate()
    }

    // ── updates ─────────────────────────────────────────────────────────────

    fun checkForUpdate() {
        viewModelScope.launch { updater.check()?.let { u -> _ui.update { it.copy(pendingUpdate = u) } } }
    }

    fun dismissUpdate() { _ui.update { it.copy(pendingUpdate = null) } }

    fun downloadAndInstallUpdate() {
        val update = _ui.value.pendingUpdate ?: return
        _ui.update { it.copy(isDownloadingUpdate = true) }
        viewModelScope.launch {
            val ok = updater.downloadAndInstall(update)
            _ui.update { it.copy(isDownloadingUpdate = false, pendingUpdate = if (ok) it.pendingUpdate else null) }
            if (!ok) failed("The update could not be downloaded.")
        }
    }

    // ── folder, settings ────────────────────────────────────────────────────

    /** Show the index cache at once, then walk the folder. */
    private suspend fun loadNotes(folderPath: String) {
        val cached = repo.cachedNotes()
        if (cached.isNotEmpty()) setTree { TreeSnapshot(cached, foldersFromNotes(cached, folderPath)) }
        refreshTree()
    }

    /** Called after the user grants the storage permission. */
    fun onPermissionGranted() {
        if (!storagePermissionGranted()) return
        _ui.update { it.copy(needsManagePermission = false) }
        viewModelScope.launch { repo.fs.getFolderPath()?.let { loadNotes(it) } }
    }

    private suspend fun loadPersistedUiPrefs() {
        fun lines(v: String?) = v?.split('\n')?.filter { it.isNotBlank() }?.toSet() ?: emptySet()
        val sort = repo.fs.getPref(PREF_SORT_MODE)?.let { v -> SortMode.entries.firstOrNull { it.name == v } } ?: SortMode.DATE_DESC
        val listMode = repo.fs.getPref(PREF_LIST_MODE)?.let { v -> ListViewMode.entries.firstOrNull { it.name == v } } ?: ListViewMode.LIST
        val expanded = lines(repo.fs.getPref(PREF_EXPANDED))
        val pinned = lines(repo.fs.getPref(PREF_PINNED))
        val showLocation = repo.fs.getPref(PREF_SHOW_LOCATION) != "false"
        val showHashtagDetails = repo.fs.getPref(PREF_HASHTAG_SCORE_DETAILS) == "true"
        val shapeTags = repo.fs.getPref(PREF_RESERVED_TAGS) != "false"
        _ui.update {
            it.copy(sortMode = sort, listMode = listMode, expandedFolders = expanded, pinned = pinned,
                showFileLocation = showLocation, showHashtagScoreDetails = showHashtagDetails,
                reservedLengthTagsEnabled = shapeTags)
        }
    }

    private fun savePref(name: String, value: String) { viewModelScope.launch { repo.fs.setPref(name, value) } }

    fun setShowFileLocation(show: Boolean) {
        _ui.update { it.copy(showFileLocation = show) }
        savePref(PREF_SHOW_LOCATION, show.toString())
    }

    /** Shape tags on or off for future edits. No note is rewritten by this switch. */
    fun setReservedLengthTags(enabled: Boolean) {
        _ui.update { it.copy(reservedLengthTagsEnabled = enabled) }
        savePref(PREF_RESERVED_TAGS, enabled.toString())
    }

    fun setShowHashtagScoreDetails(show: Boolean) {
        _ui.update { it.copy(showHashtagScoreDetails = show) }
        savePref(PREF_HASHTAG_SCORE_DETAILS, show.toString())
    }

    fun onFolderPicked(path: String) {
        viewModelScope.launch {
            val previous = runCatching { repo.fs.getFolderPath() }.getOrNull()
            repo.fs.saveFolderPath(path)
            val needsPermission = !storagePermissionGranted()
            if (previous != null && previous != path) {
                // A different folder: nothing of the old one may stay on screen.
                hits = emptyList()
                pathsChanged()
                _ui.update { it.copy(
                    hasFolder = true, needsManagePermission = needsPermission,
                    tree = TreeSnapshot.EMPTY, visibleNotes = emptyList(), expandedFolders = emptySet(),
                    searchHighlights = emptyMap(), query = "", searchedQuery = "",
                    listScrollIndex = 0, listScrollOffset = 0, collageScrollIndex = 0, collageScrollOffset = 0,
                ) }
                repo.fs.setPref(PREF_EXPANDED, "")
            } else {
                _ui.update { it.copy(hasFolder = true, needsManagePermission = needsPermission) }
            }
            if (!needsPermission) refreshTree()
        }
    }

    // ── the list (docs/PLAN.md §5) ──────────────────────────────────────────

    /**
     * Walk the folder and merge it into the list. A walk that overlapped a move or rename made by
     * the app is redone. Notes whose file time changed (or that are new) are re-read afterwards.
     */
    fun refreshTree() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _ui.update { it.copy(isRefreshing = true) }
            try {
                var snap: TreeSnapshot
                var tries = 0
                do { val v = pathVersion; snap = repo.refreshTree() } while (v != pathVersion && ++tries < 5)
                var stale = emptyList<Note>()
                setTree { old -> merge(old, snap).also { stale = it.second }.first }
                _ui.update { it.copy(isRefreshing = false, initialLoadComplete = true) }
                readNotes(stale)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                CrashReporter.report(app, "refreshTree", t)
                _ui.update { it.copy(isRefreshing = false, initialLoadComplete = true) }
            }
        }
    }

    /**
     * The walk is the truth for which notes and folders exist. A note keeps what the list knew
     * about it while its file time is unchanged; otherwise it is queued to be re-read.
     */
    private fun merge(old: TreeSnapshot, walked: TreeSnapshot): Pair<TreeSnapshot, List<Note>> {
        val known = old.notes.associateBy { it.path }
        val stale = ArrayList<Note>()
        val notes = walked.notes.map { w ->
            val k = known[w.path]
            if (k == null || k.modifiedMillis != w.modifiedMillis || k.createdMillis == 0L) stale += w
            // Until re-read, keep showing what was known (with its old time, so it is re-read next time too).
            k?.copy(title = w.title, parent = w.parent) ?: w
        }
        return TreeSnapshot(notes, walked.folders) to stale
    }

    /** Re-read [notes] from disk (and into the index), updating the list in batches. */
    private fun readNotes(notes: List<Note>) {
        readJob?.cancel()
        if (notes.isEmpty()) return
        readJob = viewModelScope.launch {
            for (batch in notes.chunked(25)) {
                val read = batch.mapNotNull { n ->
                    val created = _ui.value.tree.notes.firstOrNull { it.path == n.path }?.createdMillis ?: 0L
                    repo.readNote(n.path, created)
                }.associateBy { it.path }
                setTree { t ->
                    t.copy(notes = t.notes.map { cur -> read[cur.path]?.takeIf { it.modifiedMillis >= cur.modifiedMillis || cur.createdMillis == 0L } ?: cur })
                }
            }
        }
    }

    /** Change the notes/folders and recompute what the list shows. */
    private fun setTree(change: (TreeSnapshot) -> TreeSnapshot) {
        _ui.update { s -> val t = change(s.tree); s.copy(tree = t, visibleNotes = orderedVisible(t.notes, s, t.folders)) }
    }

    /** A note moved or was renamed: its pin goes with it. */
    private fun pathMoved(from: String, to: String) {
        pathsChanged()
        if (from !in _ui.value.pinned) return
        _ui.update { it.copy(pinned = it.pinned - from + to) }
        savePref(PREF_PINNED, _ui.value.pinned.joinToString("\n"))
    }

    fun toggleFolder(path: String) {
        _ui.update { s ->
            val next = if (path in s.expandedFolders) s.expandedFolders - path else s.expandedFolders + path
            val n = s.copy(expandedFolders = next)
            n.copy(visibleNotes = orderedVisible(n.tree.notes, n, n.tree.folders))
        }
        savePref(PREF_EXPANDED, _ui.value.expandedFolders.joinToString("\n"))
    }

    fun setSortMode(mode: SortMode) {
        _ui.update { s -> val n = s.copy(sortMode = mode); n.copy(visibleNotes = orderedVisible(n.tree.notes, n, n.tree.folders)) }
        savePref(PREF_SORT_MODE, mode.name)
    }

    fun togglePin(path: String) {
        _ui.update { s ->
            val n = s.copy(pinned = if (path in s.pinned) s.pinned - path else s.pinned + path, noteMenuFor = null)
            n.copy(visibleNotes = orderedVisible(n.tree.notes, n, n.tree.folders))
        }
        savePref(PREF_PINNED, _ui.value.pinned.joinToString("\n"))
    }

    // ── search (docs/PLAN.md §3) ────────────────────────────────────────────

    /** Test seam: the last search that finished (results applied), so tests can wait for it. */
    data class SearchDone(val seq: Long, val query: String)
    private val _searchDone = MutableStateFlow(SearchDone(0, ""))
    val searchDone: StateFlow<SearchDone> = _searchDone.asStateFlow()
    private fun markSearchDone(q: String) = _searchDone.update { SearchDone(it.seq + 1, q) }

    /** Results for the query in [UiState.searchedQuery], best first. Empty when not searching. */
    private var hits: List<SearchHit> = emptyList()

    fun setQuery(q: String) {
        // Field update must be synchronous — see HANDOVER gotcha 8 (IME desync).
        _ui.update { it.copy(query = q) }
        runSearch()
    }

    /** (Re)run the search for the current query, 90 ms after the last call. */
    private fun runSearch() {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            val q = _ui.value.query
            if (q.isNotBlank()) delay(90.milliseconds)
            val found = if (q.isBlank()) emptyList() else repo.search(q, _ui.value.tree.notes)
            if (_ui.value.query != q) return@launch
            hits = found
            _ui.update { s ->
                s.copy(
                    visibleNotes = orderedVisible(s.tree.notes, s, s.tree.folders),
                    searchHighlights = found.associate { it.path to (it.titleHighlights to it.previewHighlights) },
                    searchedQuery = q,
                )
            }
            markSearchDone(q)
        }
    }

    fun toggleListMode() {
        _ui.update { it.copy(listMode = if (it.listMode == ListViewMode.LIST) ListViewMode.COLLAGE else ListViewMode.LIST) }
        savePref(PREF_LIST_MODE, _ui.value.listMode.name)
    }

    fun saveListScrollPosition(index: Int, offset: Int) {
        _ui.update { it.copy(listScrollIndex = index, listScrollOffset = offset) }
    }

    fun saveCollageScrollPosition(index: Int, offset: Int) {
        _ui.update { it.copy(collageScrollIndex = index, collageScrollOffset = offset) }
    }

    /**
     * What the list shows: while a query is active, the search results (best first, minus notes
     * that are gone); otherwise the notes in expanded folders, pinned first, in the chosen order.
     */
    private fun orderedVisible(notes: List<Note>, s: UiState, folders: List<FolderInfo>): List<Note> {
        if (s.query.isNotBlank()) {
            val byPath = notes.associateBy { it.path }
            return hits.mapNotNull { h -> byPath[h.path]?.copy(preview = h.preview) }
        }
        val byPath = folders.associateBy { it.path }
        fun shown(parent: String): Boolean {
            val f = byPath[parent] ?: return true          // a top-level note
            return f.path in s.expandedFolders && shown(f.parent)
        }
        return notes.filter { shown(it.parent) }.sortedWith(noteComparator(s.sortMode, s.pinned))
    }

    // ── the editor session and its one save routine (docs/PLAN.md §2) ────────────

    /** The note open in the editor. */
    private class Session(
        var path: String,
        var parent: String,
        /** The body when the note was opened. Automatic tags only run when the body moved away from it. */
        var openedBody: String,
        /** The body as it is on disk now (last read or written). Saves compare against this. */
        var diskBody: String,
        /** The title the file name stands for ("" for a default "Untitled" name). */
        var diskTitle: String,
        /** Made with + in this session: deleted again if left empty. */
        val isNew: Boolean,
        /** A reader swipe shows the preview while the real body loads: no edits, no saves. */
        var loading: Boolean = false,
        /** A rating chosen while [loading]; applied once the body is there. */
        var pendingRating: NoteRating? = null,
        var hasPendingRating: Boolean = false,
    )

    private var session: Session? = null
    private var autosave: Job? = null
    private var lastSave: Job? = null
    private val saveLock = Mutex()

    /**
     * The one save routine, used by autosave, close, reader swipe, wiki links and backgrounding.
     * Writes only when the body differs from what is on disk; renames when the title differs from
     * the file name. Returns false (and shows a message) when a write or rename failed.
     */
    private suspend fun persist(s: Session, title: String, body: String, leaving: Boolean): Boolean = saveLock.withLock {
        if (s.loading) return@withLock true
        val text = if (leaving && body != s.openedBody) autoTags(s, body) else body
        if (leaving && s.isNew && text.isBlank() && title.isBlank()) {
            pathsChanged()
            repo.deletePermanently(s.path)
            setTree { it.copy(notes = it.notes.filter { n -> n.path != s.path }) }
            return@withLock true
        }
        val oldPath = s.path
        if (text != s.diskBody) {
            _ui.update { it.copy(isSaving = true) }
            val created = _ui.value.tree.notes.firstOrNull { it.path == s.path }?.createdMillis ?: 0L
            val ok = repo.write(s.path, s.parent, text, created)
            _ui.update { it.copy(isSaving = false) }
            if (!ok) return@withLock failed("Couldn't save “${titleFromFileName(File(s.path).name)}”. Your text is still here.")
            s.diskBody = text
        }
        if (title.isNotBlank() && title != s.diskTitle) {
            val newPath = repo.rename(s.path, title)
                ?: return@withLock failed("Couldn't rename the note to “$title”.")
            s.path = newPath
            s.diskTitle = title
            if (_ui.value.editingPath == oldPath) _ui.update { it.copy(editingPath = newPath) }
        }
        if (s.path != oldPath || s.diskBody != s.openedBody || s.isNew) noteSaved(oldPath, s, leaving)
        true
    }

    /** Automatic tags for a note the user edited, applied when leaving it (tag line only). */
    private fun autoTags(s: Session, body: String): String =
        AutoTags.apply(s.openedBody, body, _ui.value.reservedLengthTagsEnabled, s.isNew)

    private fun failed(message: String): Boolean {
        _ui.update { it.copy(message = message) }
        return false
    }

    /** Put the just-saved note into the list (new path, preview, tags, time) and move its pin. */
    private fun noteSaved(oldPath: String, s: Session, leaving: Boolean) {
        val file = File(s.path)
        val meta = extractMeta(s.path, s.parent, file.name, s.diskBody, file.lastModified())
        setTree { tree ->
            val old = tree.notes.firstOrNull { it.path == oldPath || it.path == s.path }
            val saved = meta.copy(
                createdMillis = old?.createdMillis?.takeIf { it > 0 } ?: meta.createdMillis.takeIf { it > 0 } ?: file.lastModified(),
            )
            tree.copy(notes = tree.notes.filter { it.path != oldPath && it.path != s.path } + saved)
        }
        if (oldPath != s.path) pathMoved(oldPath, s.path)
        if (leaving && s.isNew) _ui.update { st ->
            st.copy(scrollListToTop = st.scrollListToTop ||
                isNoteAtTopOfList(s.path, st.tree.notes, st.tree.folders, st.sortMode, st.pinned))
        }
    }

    /** Snapshot the open note and save it in the background (never cancelled mid-write). */
    private fun saveCurrent(leaving: Boolean): Job? {
        val s = session ?: return null
        val st = _ui.value
        val title = st.editingTitle.text
        val body = st.editingBody.text
        if (leaving) { session = null; autosave?.cancel() }
        val previous = lastSave
        return viewModelScope.launch(NonCancellable) {
            previous?.join()
            val ok = persist(s, title, body, leaving)
            if (!ok && leaving && session == null) reopen(s, title, body)
        }.also { lastSave = it }
    }

    /** A save failed while leaving: bring the note back with the unsaved text. */
    private fun reopen(s: Session, title: String, body: String) {
        session = s
        history.reset(EditorSnapshot(TextFieldValue(title), TextFieldValue(body)))
        _ui.update {
            it.copy(screen = Screen.EDITOR, editorMode = EditorMode.EDIT, editingPath = s.path, editingParent = s.parent,
                editingTitle = TextFieldValue(title, TextRange(title.length)), editingBody = TextFieldValue(body),
                canUndo = false, canRedo = false)
        }
    }

    private fun scheduleSave() {
        autosave?.cancel()
        autosave = viewModelScope.launch { delay(500); saveCurrent(leaving = false) }
    }

    /** Save now (also called when the app goes to the background). */
    fun saveNow() {
        autosave?.cancel()
        saveCurrent(leaving = false)
    }

    fun dismissMessage() { _ui.update { it.copy(message = null) } }

    fun newNote(parentFolder: String? = null) {
        viewModelScope.launch {
            pathsChanged()
            val (path, parent) = repo.create(parentFolder = parentFolder) ?: run {
                failed("Couldn't create a note here."); return@launch
            }
            leaveCurrent()
            _ui.update { it.copy(folderMenuFor = null) }
            startSession(Session(path, parent, "", "", "", isNew = true), "", "")
            setTree { it.copy(notes = it.notes + Note(path, parent, titleFromFileName(File(path).name), "",
                File(path).lastModified(), File(path).lastModified(), emptyList(), null)) }
        }
    }

    private fun fileNameFor(path: String): String = File(path).name

    /** The UI has scrolled the list to the top in response to [scrollListToTop]; clear it. */
    fun consumeScrollToTop() { _ui.update { it.copy(scrollListToTop = false) } }

    /**
     * True when [notePath] is a top-level note that sorts first — i.e. it renders at the very
     * top of the list. Notes nested in a subfolder, or that don't sort first, are not "at the
     * top" and must not trigger a scroll. Mirrors the list's row-building order.
     */
    internal fun isNoteAtTopOfList(
        notePath: String,
        notes: List<Note>,
        folders: List<FolderInfo>,
        sortMode: SortMode,
        pinned: Set<String>,
    ): Boolean {
        val knownFolderPaths = folders.map { it.path }.toSet()
        val note = notes.firstOrNull { it.path == notePath } ?: return false
        if (note.parent in knownFolderPaths) return false
        val first = notes.filter { it.parent !in knownFolderPaths }.sortedWith(noteComparator(sortMode, pinned)).firstOrNull()
        return first?.path == notePath
    }

    /** Leave the open note (saving it) without changing screens. */
    private fun leaveCurrent() { saveCurrent(leaving = true) }

    fun openNote(note: Note) {
        if (_ui.value.editingPath == note.path && _ui.value.screen == Screen.EDITOR) return
        leaveCurrent()
        val pending = lastSave
        viewModelScope.launch {
            pending?.join()   // never read a note while its own save is still landing
            val body = repo.read(note.path)
            if (body == null) {
                failed("Couldn't open “${note.title}”. It may have been moved or deleted.")
                refreshTree()
                return@launch
            }
            val title = readerTitle(note.path)
            startSession(Session(note.path, note.parent, body, body, title, isNew = false), title, body)
        }
    }

    private fun startSession(s: Session, title: String, body: String, mode: EditorMode = EditorMode.EDIT) {
        session = s
        val titleTfv = TextFieldValue(title, TextRange(title.length))
        val bodyTfv = TextFieldValue(body, TextRange(0))
        history.reset(EditorSnapshot(titleTfv, bodyTfv))
        _ui.update {
            it.copy(
                screen = Screen.EDITOR, editorMode = mode,
                editingPath = s.path, editingParent = s.parent,
                editingTitle = titleTfv, editingBody = bodyTfv,
                canUndo = false, canRedo = false,
                readerContext = if (mode == EditorMode.EDIT) null else it.readerContext,
            )
        }
    }

    /** Open the note whose title matches a [[wiki link]] (exact, else contains). No-op when none does. */
    fun openWikiLink(target: String) {
        val t = target.trim()
        if (t.isEmpty()) return
        val notes = _ui.value.tree.notes
        val hit = notes.firstOrNull { it.title.equals(t, ignoreCase = true) }
            ?: notes.firstOrNull { it.title.contains(t, ignoreCase = true) }
            ?: return
        _ui.value.editingPath?.let { cur -> _ui.update { it.copy(wikiLinkBackStack = it.wikiLinkBackStack + cur) } }
        openNote(hit)
    }

    fun navigateBack() {
        val stack = _ui.value.wikiLinkBackStack
        val prev = stack.lastOrNull()?.let { p -> _ui.value.tree.notes.firstOrNull { it.path == p } }
        _ui.update { it.copy(wikiLinkBackStack = stack.dropLast(1)) }
        if (prev == null) closeEditor() else openNote(prev)
    }

    /** True for the auto-generated default names ("Untitled", "Untitled 2", …). */
    private fun isDefaultUntitled(title: String): Boolean = UNTITLED_REGEX.matches(title)

    fun toggleEditorMode() {
        if (!editable) return
        _ui.update { it.copy(editorMode = if (it.editorMode == EditorMode.EDIT) EditorMode.RENDER else EditorMode.EDIT) }
        // Entering reader mode starts a swipe session — freeze the pool from the current tree.
        if (_ui.value.editorMode == EditorMode.RENDER) rebuildReaderPool()
    }

    fun setReaderContext(tag: String?) {
        _ui.update { s ->
            val lc = tag?.lowercase()
            s.copy(readerContext = if (lc != null && lc == s.readerContext) null else lc)
        }
        // Context changed → the set of notes we swipe through changes. Rebuild the frozen pool.
        rebuildReaderPool()
    }

    /**
     * The ordered notes the reader swipes through, FROZEN for the session. Rebuilt only when
     * the session context changes (enter reader mode, tap a hashtag, open a different note) —
     * never on every peek. Without this, the live pool was recomputed from tree.notes on each
     * swipe, and the background enrich pass mutates tree.notes (createdMillis, and the tags
     * matchesContext relies on), so which note was "adjacent"/"first" shifted mid-session and
     * a just-opened note could flip to a different one a moment later.
     */
    private var readerPool: List<Note> = emptyList()

    fun rebuildReaderPool() {
        val s = _ui.value
        val context = s.readerContext
        val comp = noteComparator(s.sortMode, s.pinned)
        readerPool = if (context != null)
            s.tree.notes.filter { n -> n.matchesContext(context) }.sortedWith(comp)
        else
            s.tree.notes.filter { it.parent == s.editingParent }.sortedWith(comp)
    }

    fun peekAdjacentNote(delta: Int): Note? {
        val currentPath = _ui.value.editingPath ?: return null
        // Rebuild only if the current note isn't in the frozen pool (fresh session / stale pool).
        if (readerPool.none { it.path == currentPath }) rebuildReaderPool()
        val idx = readerPool.indexOfFirst { it.path == currentPath }
        if (idx < 0) return null
        return readerPool.getOrNull(idx + delta)
    }

    /** (pageNum, pageTotal) within the frozen reader pool; (0,0) when not in a hashtag context. */
    fun readerPageInfo(): Pair<Int, Int> {
        val currentPath = _ui.value.editingPath ?: return 0 to 0
        if (_ui.value.readerContext == null) return 0 to 0
        if (readerPool.none { it.path == currentPath }) rebuildReaderPool()
        val idx = readerPool.indexOfFirst { it.path == currentPath }
        return if (idx < 0) 0 to 0 else (idx + 1) to readerPool.size
    }

    // Full bodies read while the user is mid-drag, keyed by note path, so the incoming pane
    // shows complete content as it slides in and navigateReaderTo can commit with no async read.
    private val prefetchCache = java.util.concurrent.ConcurrentHashMap<String, String>(4)

    /** Read the full body of the adjacent swipe note, caching it for the imminent commit. */
    suspend fun bodyForSwipe(path: String): String? {
        prefetchCache[path]?.let { return it }
        if (prefetchCache.size >= 4) prefetchCache.clear()
        val body = repo.read(path) ?: return null
        prefetchCache[path] = body
        return body
    }

    /**
     * The title the reader shows for a note: file-name based (blank for the default
     * "Untitled N" names). This is the SINGLE source of truth for the reader title so the
     * sliding-in adjacent pane and the committed note always agree — otherwise the pane shows
     * the content-derived Note.title (first heading/line) and then flips to the file-name
     * title on commit, which reads as the title "switching" a beat after the swipe settles.
     */
    fun readerTitle(path: String): String {
        val raw = com.marsglorious.hashnote.data.titleFromFileName(fileNameFor(path))
        return if (isDefaultUntitled(raw)) "" else raw
    }

    /**
     * Navigate the reader to an EXACT note. The swipe UI captures the adjacent note at drag
     * time and commits to it here, rather than re-deriving pool[idx+delta] at commit.
     * The note being left is saved by the one save routine. Without a prefetched body the
     * preview is shown while the real body loads; nothing can be edited or saved until then.
     */
    fun navigateReaderTo(target: Note) {
        if (target.path == _ui.value.editingPath) return
        leaveCurrent()
        val title = readerTitle(target.path)
        val body = prefetchCache.remove(target.path)
        if (body != null) {
            startSession(Session(target.path, target.parent, body, body, title, isNew = false), title, body, EditorMode.RENDER)
            return
        }
        val s = Session(target.path, target.parent, "", "", title, isNew = false, loading = true)
        startSession(s, title, target.preview, EditorMode.RENDER)
        val pending = lastSave
        viewModelScope.launch {
            pending?.join()
            val read = repo.read(target.path) ?: return@launch
            if (session !== s) return@launch
            s.loading = false
            s.openedBody = read
            s.diskBody = read
            val bodyTfv = TextFieldValue(read, TextRange(0))
            history.reset(EditorSnapshot(_ui.value.editingTitle, bodyTfv))
            _ui.update { it.copy(editingBody = bodyTfv, canUndo = false, canRedo = false) }
            if (s.hasPendingRating) { s.hasPendingRating = false; setRatingInEditor(s.pendingRating) }
        }
    }

    fun closeEditor() {
        saveCurrent(leaving = true)
        _ui.update {
            it.copy(
                screen = Screen.LIST,
                editorMode = EditorMode.EDIT,
                editingPath = null, editingParent = "",
                editingTitle = TextFieldValue(""), editingBody = TextFieldValue(""),
                canUndo = false, canRedo = false,
                readerContext = null,
                wikiLinkBackStack = emptyList(),
            )
        }
    }

    private val editable: Boolean get() = session?.loading != true

    /** Apply an edit to both fields, record it for undo, and autosave if the text changed. */
    private fun edit(title: TextFieldValue, body: TextFieldValue) {
        val cur = _ui.value
        val changed = title.text != cur.editingTitle.text || body.text != cur.editingBody.text
        history.record(EditorSnapshot(title, body))
        _ui.update { it.copy(editingTitle = title, editingBody = body, canUndo = history.canUndo, canRedo = history.canRedo) }
        if (changed) scheduleSave()
    }

    fun onTitleChange(t: TextFieldValue) {
        if (editable) edit(t, _ui.value.editingBody)
    }

    fun onBodyChange(b: TextFieldValue) {
        if (editable) edit(_ui.value.editingTitle, continueListInput(_ui.value.editingBody, b) ?: b)
    }

    fun undo() {
        if (!editable) return
        val prev = history.undo() ?: return
        _ui.update { it.copy(editingTitle = prev.title, editingBody = prev.body, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    fun redo() {
        if (!editable) return
        val next = history.redo() ?: return
        _ui.update { it.copy(editingTitle = next.title, editingBody = next.body, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    fun format(kind: FormatKind) {
        if (!editable) return
        val cur = _ui.value.editingBody
        val range = EditorHistory.safeRange(cur)
        val r = MarkdownFormat.apply(cur.text, range.first, range.last, kind)
        edit(_ui.value.editingTitle, TextFieldValue(r.text, TextRange(r.selStart, r.selEnd)))
    }

    /** Replace the body text (tags, ratings, images): one undo step, cursor at [cursor] (default: end). */
    private fun setBodyText(text: String, cursor: Int = text.length) {
        if (editable) edit(_ui.value.editingTitle, TextFieldValue(text, TextRange(cursor)))
    }

    // ── list actions ─────────────────────────────────────────────────────────

    /** Share a note from the list — reads the body fresh so the share always matches disk. */
    fun shareNote(note: Note) {
        _ui.update { it.copy(noteMenuFor = null) }
        viewModelScope.launch { _shareEvents.tryEmit(note.title to (repo.read(note.path) ?: note.preview)) }
    }

    /** Set the rating of a note from the list. The open note is rated through the editor instead. */
    fun setRating(path: String, rating: NoteRating?) {
        _ui.update { it.copy(noteMenuFor = null) }
        if (path == session?.path) { setRatingInEditor(rating); return }
        val note = _ui.value.tree.notes.firstOrNull { it.path == path } ?: return
        val keys = NoteRating.entries.map { it.key }.toSet()
        setTree { t -> t.copy(notes = t.notes.map { if (it.path == path) it.copy(tags = it.tags.filter { k -> k !in keys } + listOfNotNull(rating?.key)) else it }) }
        viewModelScope.launch {
            if (!repo.setRating(path, rating, note.createdMillis)) { failed("Couldn't save the rating."); refreshTree(); return@launch }
            repo.readNote(path, note.createdMillis)?.let { saved -> setTree { t -> t.copy(notes = t.notes.map { if (it.path == path) saved else it }) } }
        }
    }

    /** Set the rating of the open note: an ordinary edit (undo-able, saved by the one save routine). */
    fun setRatingInEditor(rating: NoteRating?) {
        val s = session
        if (s != null && s.loading) { s.pendingRating = rating; s.hasPendingRating = true; return }
        setBodyText(applyRatingToBody(_ui.value.editingBody.text, rating))
    }

    fun openNoteMenu(path: String) { _ui.update { it.copy(noteMenuFor = path) } }
    fun closeNoteMenu() { _ui.update { it.copy(noteMenuFor = null) } }
    fun openFolderMenu(path: String) { _ui.update { it.copy(folderMenuFor = path) } }
    fun closeFolderMenu() { _ui.update { it.copy(folderMenuFor = null) } }

    fun startMove(path: String) { _ui.update { it.copy(noteMenuFor = null, folderPickerFor = FolderPickerTask.Move(listOf(path))) } }
    fun startCopy(path: String) { _ui.update { it.copy(noteMenuFor = null, folderPickerFor = FolderPickerTask.Copy(path)) } }
    fun startMoveSelection() {
        val paths = _ui.value.selectedPaths.toList()
        if (paths.isNotEmpty()) _ui.update { it.copy(folderPickerFor = FolderPickerTask.Move(paths)) }
    }
    fun cancelFolderPicker() { _ui.update { it.copy(folderPickerFor = null) } }

    /** Move or copy into [targetFolder]. Nothing is overwritten: a taken name becomes "Name (2)". */
    fun completeFolderPicker(targetFolder: String) {
        val task = _ui.value.folderPickerFor ?: return
        _ui.update { it.copy(folderPickerFor = null, selectedPaths = emptySet()) }
        viewModelScope.launch {
            when (task) {
                is FolderPickerTask.Copy ->
                    if (!repo.copyTo(task.path, targetFolder)) failed("Couldn't copy the note.")
                is FolderPickerTask.Move -> {
                    pathsChanged()
                    setTree { t -> t.copy(notes = t.notes.filter { it.path !in task.paths }) }
                    var failures = 0
                    for (path in task.paths) {
                        val moved = repo.moveTo(path, targetFolder)
                        if (moved == null) failures++ else pathMoved(path, moved)
                    }
                    if (failures > 0) failed("Couldn't move $failures note(s).")
                }
            }
            refreshTree()
        }
    }

    fun deleteToTrash(path: String) = trash(listOf(path))

    fun deleteSelectionToTrash() = trash(_ui.value.selectedPaths.toList())

    private fun trash(paths: List<String>) {
        if (paths.isEmpty()) return
        pathsChanged()
        _ui.update { it.copy(noteMenuFor = null, selectedPaths = emptySet()) }
        setTree { t -> t.copy(notes = t.notes.filter { it.path !in paths }) }
        viewModelScope.launch {
            val failures = paths.count { !repo.moveToTrash(it) }
            pathsChanged()
            if (failures > 0) failed("Couldn't move $failures note(s) to Trash.")
            refreshTree()
            _ui.update { it.copy(trashNotes = repo.refreshTrash()) }
        }
    }

    fun toggleNoteSelection(path: String) {
        _ui.update { s -> s.copy(selectedPaths = if (path in s.selectedPaths) s.selectedPaths - path else s.selectedPaths + path) }
    }

    fun clearSelection() { _ui.update { it.copy(selectedPaths = emptySet()) } }

    // ── trash screen ─────────────────────────────────────────────────────────

    fun openTrash() {
        _ui.update { it.copy(screen = Screen.TRASH) }
        viewModelScope.launch { _ui.update { it.copy(trashNotes = repo.refreshTrash()) } }
    }

    fun openTrashViewer(note: Note) {
        viewModelScope.launch {
            val body = repo.read(note.path) ?: note.preview
            _ui.update { it.copy(trashViewerNote = note, trashViewerBody = body) }
        }
    }

    fun closeTrashViewer() { _ui.update { it.copy(trashViewerNote = null, trashViewerBody = null) } }

    /** Back to the notes folder, as "Name (2)" if the name is taken. */
    fun restoreFromTrash(path: String) {
        viewModelScope.launch {
            pathsChanged()
            if (!repo.restoreFromTrash(path)) failed("Couldn't restore the note.")
            _ui.update { it.copy(trashNotes = repo.refreshTrash()) }
            refreshTree()
        }
    }

    /** "Delete forever" asks first — a one-tap permanent delete was too easy to fat-finger. */
    fun requestDeletePermanently(path: String) { _ui.update { it.copy(confirmDeleteForever = path) } }
    fun cancelDeletePermanently() { _ui.update { it.copy(confirmDeleteForever = null) } }
    fun confirmDeletePermanently() {
        val path = _ui.value.confirmDeleteForever ?: return
        _ui.update { it.copy(confirmDeleteForever = null) }
        viewModelScope.launch {
            if (!repo.deletePermanently(path)) failed("Couldn't delete the note.")
            _ui.update { it.copy(trashNotes = repo.refreshTrash()) }
        }
    }

    fun requestEmptyTrash() { _ui.update { it.copy(confirmEmptyTrash = true) } }
    fun cancelEmptyTrash() { _ui.update { it.copy(confirmEmptyTrash = false) } }
    fun confirmEmptyTrash() {
        _ui.update { it.copy(confirmEmptyTrash = false) }
        viewModelScope.launch {
            repo.emptyTrash()
            _ui.update { it.copy(trashNotes = repo.refreshTrash()) }
        }
    }

    fun openSettings() { _ui.update { it.copy(screen = Screen.SETTINGS) } }
    fun backToList() { _ui.update { it.copy(screen = Screen.LIST) } }

    // ── tags in the editor ───────────────────────────────────────────────────

    /** Open the hashtag picker: every known tag ranked for this note, the note's own tags first. */
    fun openHashtagPicker() {
        val s = _ui.value
        val own = Hashtags.find(s.editingBody.text + "\n" + s.editingTitle.text).map { it.lowercase() }.toSet()
        val suggestions = rankHashtagSuggestions(s.tree.notes, s.editingBody.text, s.editingTitle.text, emptySet(), alwaysInclude = own)
        _ui.update { it.copy(hashtagPickerOpen = true, hashtagSuggestions = suggestions) }
    }

    fun closeHashtagPicker() { _ui.update { it.copy(hashtagPickerOpen = false, hashtagSuggestions = emptyList()) } }

    /**
     * Add `#tag` to the note's tag line at the bottom (not at the cursor: tapping a chip takes focus
     * off the editor, leaving a stale caret).
     */
    fun insertHashtag(tag: String) {
        setBodyText(Hashtags.append(_ui.value.editingBody.text, tag) + " ")
        if (_ui.value.hashtagSuggestions.none { it.tag.equals(tag, ignoreCase = true) }) {
            _ui.update { it.copy(hashtagSuggestions = it.hashtagSuggestions + HashtagSuggestion(tag = tag, noteCount = 1, score = 0)) }
        }
    }

    /** Remove the tag when the note has it, else add it (picker stays open). */
    fun toggleHashtag(tag: String) {
        val text = _ui.value.editingBody.text
        val has = Hashtags.find(text).any { it.equals(tag, ignoreCase = true) }
        setBodyText(if (has) Hashtags.remove(text, listOf(tag)) else Hashtags.append(text, tag) + " ")
    }

    fun insertImage(uri: android.net.Uri) {
        val parent = _ui.value.editingParent.takeIf { it.isNotEmpty() } ?: return
        viewModelScope.launch {
            val filename = repo.copyImageToAttachments(uri, parent) ?: run { failed("Couldn't add the image."); return@launch }
            val cur = _ui.value.editingBody
            val cursor = cur.selection.start.coerceIn(0, cur.text.length)
            val snippet = "\n![](attachments/$filename)\n"
            setBodyText(cur.text.substring(0, cursor) + snippet + cur.text.substring(cursor), cursor + snippet.length)
        }
    }

    // ── folders ──────────────────────────────────────────────────────────────

    fun openNewFolderDialog() { _ui.update { it.copy(showNewFolderDialog = true) } }
    fun cancelNewFolder() { _ui.update { it.copy(showNewFolderDialog = false) } }
    fun createFolder(name: String) {
        _ui.update { it.copy(showNewFolderDialog = false) }
        viewModelScope.launch {
            if (repo.createFolder(name) == null) failed("A folder called “${name.trim()}” already exists or can't be made.")
            refreshTree()
        }
    }

    companion object {
        private val UNTITLED_REGEX = Regex("""^Untitled( \d+)?$""")

        const val PREF_SORT_MODE = "ui_sort_mode"
        const val PREF_LIST_MODE = "ui_list_mode"
        const val PREF_EXPANDED = "ui_expanded_folders"
        const val PREF_PINNED = "ui_pinned_paths"
        const val PREF_SHOW_LOCATION = "ui_show_file_location"
        const val PREF_HASHTAG_SCORE_DETAILS = "ui_hashtag_score_details"
        const val PREF_RESERVED_TAGS = "ui_reserved_length_tags"

        fun factory(app: App) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app, app.repository) as T
        }
    }
}
