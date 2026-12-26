package com.marsglorious.hashnote.viewmodel

import android.content.Context
import androidx.compose.ui.text.TextRange
import java.io.File
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.marsglorious.hashnote.App
import com.marsglorious.hashnote.CrashReporter
import com.marsglorious.hashnote.data.FolderInfo
import com.marsglorious.hashnote.data.MarkdownFormat
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.TreeSnapshot
import com.marsglorious.hashnote.data.extractMeta
import com.marsglorious.hashnote.data.stableDisplayDesc
import com.marsglorious.hashnote.data.FormatKind
import com.marsglorious.hashnote.data.LengthTags
import com.marsglorious.hashnote.data.NoteRating
import com.marsglorious.hashnote.data.applyRatingToBody
import com.marsglorious.hashnote.update.UpdateUrls
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

enum class Screen { LIST, EDITOR, TRASH, SETTINGS }

data class UpdateInfo(val version: String, val url: String)
enum class ListViewMode { LIST, COLLAGE }
enum class EditorMode { EDIT, RENDER }

/**
 * A ranked hashtag suggestion for the picker.
 *
 * @param tag        the hashtag (without the leading '#'), in its most-recently-used casing
 * @param noteCount  how many notes in the tree already carry this tag
 * @param score      importance score for the current note (see [AppViewModel.rankHashtagSuggestions]):
 *                   combines how often the tag's words are mentioned here, how similar this note
 *                   is to the notes already tagged with it (shared vocabulary + comparable length),
 *                   plus the tag's popularity and recency.
 */
data class HashtagSuggestion(
    val tag: String,
    val noteCount: Int,
    val score: Int,
    val scoreMentions: Int = 0,
    val scoreOverlap: Int = 0,
    val scoreLength: Int = 0,
    val scoreGroup: Int = 0,
    val scoreRecency: Int = 0,
)

/** How the note list is ordered. Pinned notes always sort first regardless of mode. */
enum class SortMode(val label: String) {
    DATE_DESC("Newest first"),
    DATE_ASC("Oldest first"),
    MODIFIED_DESC("Recently edited"),
    TITLE_ASC("Title A–Z"),
}

/**
 * Whether a note needs its file content read during the enrich pass.
 * Notes need enrichment when their preview or createdMillis hasn't been populated yet.
 * The `createdMillis == 0L` check catches notes that have a cached preview from an older
 * app version that predates creation-date tracking — without it those notes are never
 * re-enriched and permanently show the wrong date.
 */
internal fun noteNeedsEnrichment(note: Note): Boolean =
    note.preview.isEmpty() || note.createdMillis == 0L

/**
 * Merge one fresh-walk note with its cached counterpart.
 * The walk only provides path/title/mtime; everything else must be restored from cache.
 * A positive cached [Note.createdMillis] always wins over the walk's zero — it carries
 * either the frontmatter date or the file birth time read during a previous enrich pass.
 */
internal fun mergeWalkNote(fresh: Note, cached: Note?): Note {
    if (cached == null) return fresh
    return fresh.copy(
        // Filename is the list title (the editor title field renames the file).
        // The walk just read that name. A cached content-derived title must not override it.
        title = fresh.title.ifEmpty { cached.title },
        preview = if (fresh.preview.isEmpty() && cached.preview.isNotEmpty()) cached.preview else fresh.preview,
        tags = if (fresh.tags.isEmpty() && cached.tags.isNotEmpty()) cached.tags else fresh.tags,
        label = fresh.label ?: cached.label,
        createdMillis = if (cached.createdMillis > 0L) cached.createdMillis else fresh.createdMillis,
    )
}

/**
 * Merge a directory walk with the in-memory tree.
 *
 * [pendingRemovals] hides paths the user just deleted or moved while the directory
 * listing can still be stale. A path is dropped from that set once a walk no longer
 * lists it, or when the file comes back with an mtime later than the removal (recreated).
 * [optimisticPaths] are notes or folders created in this session that the walk may not
 * list yet. Everything else missing from the walk is treated as deleted outside the app.
 */
internal fun reconcileTree(
    existing: TreeSnapshot,
    fresh: TreeSnapshot,
    pendingRemovals: MutableSet<String>,
    pendingRemovalAt: MutableMap<String, Long>,
    optimisticPaths: MutableSet<String>,
): TreeSnapshot {
    val existingNoteByPath = existing.notes.associateBy { it.path }
    val existingFolderPaths = existing.folders.mapTo(HashSet()) { it.path }
    val freshNoteByPath = fresh.notes.associateBy { it.path }
    val freshAllPaths = HashSet<String>(fresh.notes.size + fresh.folders.size)
    fresh.notes.mapTo(freshAllPaths) { it.path }
    fresh.folders.mapTo(freshAllPaths) { it.path }

    val recreated = pendingRemovals.filter { path ->
        val removedAt = pendingRemovalAt[path] ?: return@filter false
        val seen = freshNoteByPath[path] ?: return@filter false
        seen.modifiedMillis > removedAt + 1_000L
    }
    if (recreated.isNotEmpty()) pendingRemovals.removeAll(recreated.toSet())
    optimisticPaths.removeAll { it in freshAllPaths }

    val freshNotes = fresh.notes.filter { it.path !in pendingRemovals }
    val freshFolders = fresh.folders.filter { it.path !in pendingRemovals }
    val confirmedGone = pendingRemovals.filter { path ->
        path !in freshAllPaths && path !in existingNoteByPath && path !in existingFolderPaths
    }
    if (confirmedGone.isNotEmpty()) pendingRemovals.removeAll(confirmedGone.toSet())
    pendingRemovalAt.keys.retainAll(pendingRemovals)

    val freshNotePaths = freshNotes.mapTo(HashSet()) { it.path }
    val freshFolderPaths = freshFolders.mapTo(HashSet()) { it.path }
    val extraNotes = existing.notes.filter {
        it.path !in freshNotePaths &&
            it.path !in pendingRemovals &&
            !it.path.startsWith("content://") &&
            it.path in optimisticPaths
    }
    val extraFolders = existing.folders.filter {
        it.path !in freshFolderPaths && it.path !in pendingRemovals && it.path in optimisticPaths
    }
    return TreeSnapshot(
        notes = (freshNotes.map { mergeWalkNote(it, existingNoteByPath[it.path]) } + extraNotes)
            .sortedWith(stableDisplayDesc),
        folders = freshFolders + extraFolders,
    )
}

/** Pinned-first, then the selected sort. Shared by the list screen's row builder. */
fun noteComparator(sortMode: SortMode, pinned: Set<String>): Comparator<Note> {
    // path is unique and stable across restarts — use it as a final tiebreaker so that
    // notes with equal primary sort keys (same-second timestamps, duplicate titles) always
    // appear in the same order regardless of the SAF walk's non-deterministic enumeration.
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
    val lastSavedAt: Long = 0L,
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
)

sealed class FolderPickerTask {
    data class Move(val noteUri: String, val noteParent: String) : FolderPickerTask()
    data class Copy(val noteUri: String) : FolderPickerTask()
    data class MoveMany(val paths: List<String>) : FolderPickerTask()
}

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
    private val _shareEvents = kotlinx.coroutines.flow.MutableSharedFlow<Pair<String, String>>(extraBufferCapacity = 1)
    val shareEvents: kotlinx.coroutines.flow.SharedFlow<Pair<String, String>> = _shareEvents

    private val history = EditorHistory()

    private var saveJob: Job? = null
    private var refreshJob: Job? = null
    private var enrichJob: Job? = null
    private var searchJob: Job? = null
    private var quoteTagScanDone = false
    private var reservedTagScanDone = false
    private var startedUp = false
    // True until the current notes folder has been indexed once. While it is true the
    // background passes that rewrite note files (quote tags, shape tags) do not run, so the
    // first launch on an existing folder only reads the notes and builds the index.
    private var indexOnlySession = false
    // URIs the user has explicitly removed (deleted or moved) but the SAF walk may
    // still surface for a short while due to provider listing cache. mergeSnapshot
    // suppresses these so the deleted/moved note doesn't get resurrected into the UI.
    private val pendingRemovals = java.util.Collections.synchronizedSet(HashSet<String>())
    private val pendingRemovalAt = java.util.Collections.synchronizedMap(HashMap<String, Long>())
    /** Just-created paths the directory walk may not list yet. */
    private val optimisticPaths = java.util.Collections.synchronizedSet(HashSet<String>())
    /** True while a swipe has shown a preview and the real body is still loading. */
    private var readerBodyPending = false

    // Path of the note just created via newNote(), tracked until its editor closes so we
    // can decide whether returning to the list should scroll to the top (see closeEditor).
    private var pendingNewNotePath: String? = null

    // The body and (displayed) title the current note was opened with. closeEditor compares
    // against these so opening a note and closing it WITHOUT edits never rewrites the file —
    // which would otherwise bump its modified date and reorder the list.
    private var openedNoteBody: String = ""
    private var openedNoteTitle: String = ""

    private fun storagePermissionGranted(): Boolean {
        storagePermissionOverride?.let { return it() }
        // Android 11+ (API 30+): need MANAGE_EXTERNAL_STORAGE to list generic files
        // like .md via java.io.File. Without it, File.listFiles() on external storage
        // silently omits non-media files under scoped storage rules.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)
            return android.os.Environment.isExternalStorageManager()
        // Android 10 and below: WRITE_EXTERNAL_STORAGE with requestLegacyExternalStorage=true
        // gives full storage access.
        return androidx.core.content.ContextCompat.checkSelfPermission(
            app, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun bootstrap(@Suppress("UNUSED_PARAMETER") ctx: Context) {
        com.marsglorious.hashnote.OrderDebugLogger.startRun(app)
        // Gates the once-per-launch reserved-tag pass to real app startup, so unit tests that
        // drive refreshTree() directly don't trigger its DataStore/file I/O.
        startedUp = true
        viewModelScope.launch {
            loadPersistedUiPrefs()
            val folderPath = repo.fs.getFolderPath()
            val hasFolder = folderPath != null
            indexOnlySession = folderPath == null || repo.fs.getPref(PREF_INDEXED_FOLDER) != folderPath
            // Permission is checked separately from hasFolder so the folder choice is
            // remembered across restarts even when MANAGE_EXTERNAL_STORAGE hasn't been
            // granted yet. Without this split, storagePermissionGranted() returning false
            // would reset hasFolder = false every restart, forcing the user to re-pick.
            val needsPermission = hasFolder && !storagePermissionGranted()
            _ui.update { it.copy(hasFolder = hasFolder, needsManagePermission = needsPermission, folderKnown = true) }
            if (!hasFolder || needsPermission) return@launch
            loadNotesFromDiskAndCache(folderPath)
        }
        if (checkUpdatesOnStart) checkForUpdate()
    }

    fun checkForUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val conn = java.net.URL(UpdateUrls.LATEST_JSON)
                    .openConnection() as javax.net.ssl.HttpsURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.instanceFollowRedirects = false
                val code = conn.responseCode
                if (code in 300..399) {
                    android.util.Log.w("HashNote.updater", "checkForUpdate: refused redirect HTTP $code")
                    return@launch
                }
                if (code != 200) {
                    android.util.Log.w("HashNote.updater", "checkForUpdate: HTTP $code")
                    return@launch
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = org.json.JSONObject(text)
                val versionCode = json.getInt("versionCode")
                val version = json.getString("version")
                val url = json.getString("url")
                if (!UpdateUrls.isAllowedApkUrl(url)) {
                    android.util.Log.w("HashNote.updater", "checkForUpdate: rejected url")
                    return@launch
                }
                if (versionCode > com.marsglorious.hashnote.BuildConfig.VERSION_CODE) {
                    _ui.update { it.copy(pendingUpdate = UpdateInfo(version, url)) }
                }
            } catch (e: Exception) {
                android.util.Log.w("HashNote.updater", "checkForUpdate failed: ${e.javaClass.simpleName}")
            }
        }
    }

    fun dismissUpdate() {
        _ui.update { it.copy(pendingUpdate = null) }
    }

    fun downloadAndInstallUpdate() {
        val update = _ui.value.pendingUpdate ?: return
        if (!UpdateUrls.isAllowedApkUrl(update.url)) {
            android.util.Log.w("HashNote.updater", "downloadAndInstallUpdate: rejected url")
            _ui.update { it.copy(pendingUpdate = null) }
            return
        }
        _ui.update { it.copy(isDownloadingUpdate = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dm = app.getSystemService(android.app.DownloadManager::class.java)
                val destFile = java.io.File(
                    app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "hashnote-update.apk",
                )
                if (destFile.exists()) destFile.delete()
                val request = android.app.DownloadManager.Request(android.net.Uri.parse(update.url))
                    .setTitle("HashNote ${update.version}")
                    .setDescription("Downloading update…")
                    .setDestinationInExternalFilesDir(
                        app, android.os.Environment.DIRECTORY_DOWNLOADS, "hashnote-update.apk"
                    )
                    .setNotificationVisibility(
                        android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                val downloadId = dm.enqueue(request)
                val query = android.app.DownloadManager.Query().setFilterById(downloadId)
                while (true) {
                    delay(1_000)
                    val cursor = dm.query(query)
                    if (!cursor.moveToFirst()) { cursor.close(); continue }
                    val status = cursor.getInt(
                        cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS)
                    )
                    cursor.close()
                    when (status) {
                        android.app.DownloadManager.STATUS_SUCCESSFUL -> {
                            _ui.update { it.copy(isDownloadingUpdate = false) }
                            withContext(Dispatchers.Main) { launchInstaller(destFile) }
                            return@launch
                        }
                        android.app.DownloadManager.STATUS_FAILED -> {
                            _ui.update { it.copy(isDownloadingUpdate = false) }
                            return@launch
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("HashNote.updater", "downloadAndInstallUpdate failed: ${e.message}")
                _ui.update { it.copy(isDownloadingUpdate = false) }
            }
        }
    }

    private fun launchInstaller(apkFile: java.io.File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(
            app, "${app.packageName}.fileprovider", apkFile
        )
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
        }
        app.startActivity(intent)
    }

    private suspend fun loadNotesFromDiskAndCache(folderPath: String) {
        // Show database cache instantly. Filter out any legacy content:// URI paths that
        // were stored before the migration to direct file access.
        val cached = repo.cachedNotes().filter { !it.path.startsWith("content://") }
        if (cached.isNotEmpty()) {
            val folders = com.marsglorious.hashnote.data.foldersFromNotes(cached, folderPath)
            _ui.update { s ->
                val ordered = orderedVisible(cached, s, folders)
                com.marsglorious.hashnote.OrderDebugLogger.snapshotCache(ordered, s.sortMode, s.pinned)
                com.marsglorious.hashnote.OrderDebugLogger.snapshotCacheBetweenSession(ordered, app)
                s.copy(
                    tree = TreeSnapshot(notes = cached, folders = folders),
                    visibleNotes = ordered,
                )
            }
        }
        refreshTree()
    }

    /** Called after the user grants MANAGE_EXTERNAL_STORAGE (or WRITE_EXTERNAL_STORAGE on
     *  Android ≤10). Re-checks the permission and loads notes if now granted. */
    fun onPermissionGranted() {
        if (!storagePermissionGranted()) return
        _ui.update { it.copy(needsManagePermission = false) }
        viewModelScope.launch {
            val folderPath = repo.fs.getFolderPath() ?: return@launch
            loadNotesFromDiskAndCache(folderPath)
        }
    }

    private suspend fun loadPersistedUiPrefs() {
        val sort = repo.fs.getPref(PREF_SORT_MODE)?.let { v ->
            SortMode.entries.firstOrNull { it.name == v }
        } ?: SortMode.DATE_DESC
        val listMode = repo.fs.getPref(PREF_LIST_MODE)?.let { v ->
            ListViewMode.entries.firstOrNull { it.name == v }
        } ?: ListViewMode.LIST
        val expanded = repo.fs.getPref(PREF_EXPANDED)?.split('\n')?.filter { it.isNotBlank() }?.toSet()
            ?: emptySet()
        val pinned = repo.fs.getPref(PREF_PINNED)?.split('\n')?.filter { it.isNotBlank() }?.toSet()
            ?: emptySet()
        val showLocation = repo.fs.getPref(PREF_SHOW_LOCATION) != "false"
        val showHashtagDetails = repo.fs.getPref(PREF_HASHTAG_SCORE_DETAILS) == "true"
        val reservedTags = repo.fs.getPref(PREF_RESERVED_TAGS) != "false"  // default on
        _ui.update { it.copy(sortMode = sort, listMode = listMode, expandedFolders = expanded,
            pinned = pinned, showFileLocation = showLocation,
            showHashtagScoreDetails = showHashtagDetails,
            reservedLengthTagsEnabled = reservedTags) }
    }

    fun setShowFileLocation(show: Boolean) {
        _ui.update { it.copy(showFileLocation = show) }
        viewModelScope.launch { repo.fs.setPref(PREF_SHOW_LOCATION, show.toString()) }
    }

    fun setReservedLengthTags(enabled: Boolean) {
        _ui.update { it.copy(reservedLengthTagsEnabled = enabled) }
        viewModelScope.launch {
            repo.fs.setPref(PREF_RESERVED_TAGS, enabled.toString())
            // Re-run the whole-tree pass: add/correct tags when turning on, strip them when off.
            // Clear the version stamp so the pass isn't skipped as "already processed".
            repo.fs.setPref(PREF_RESERVED_TAGS_VERSION, "")
            reservedTagScanDone = false
            processReservedLengthTags(enabled)
        }
    }

    fun setShowHashtagScoreDetails(show: Boolean) {
        _ui.update { it.copy(showHashtagScoreDetails = show) }
        viewModelScope.launch { repo.fs.setPref(PREF_HASHTAG_SCORE_DETAILS, show.toString()) }
    }

    fun onFolderPicked(path: String) {
        viewModelScope.launch {
            val previous = runCatching { repo.fs.getFolderPath() }.getOrNull()
            repo.fs.saveFolderPath(path)
            if (repo.fs.getPref(PREF_INDEXED_FOLDER) != path) indexOnlySession = true
            val needsPermission = !storagePermissionGranted()
            if (previous != null && previous != path) {
                // Different folder — the old tree, expansion state, pins and pending
                // removals all refer to paths under the previous root. Without this
                // reset, mergeSnapshot preserves the old folder's notes as "optimistic
                // entries" and the user sees both folders' notes interleaved.
                synchronized(pendingRemovals) { pendingRemovals.clear() }
                pendingRemovalAt.clear()
                optimisticPaths.clear()
                _ui.update { it.copy(
                    hasFolder = true,
                    needsManagePermission = needsPermission,
                    tree = TreeSnapshot.EMPTY,
                    visibleNotes = emptyList(),
                    expandedFolders = emptySet(),
                    searchHighlights = emptyMap(),
                    query = "",
                    listScrollIndex = 0, listScrollOffset = 0,
                    collageScrollIndex = 0, collageScrollOffset = 0,
                ) }
                repo.fs.setPref(PREF_EXPANDED, "")
            } else {
                _ui.update { it.copy(hasFolder = true, needsManagePermission = needsPermission) }
            }
            if (!needsPermission) refreshTree()
        }
    }

    fun refreshTree() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _ui.update { it.copy(isRefreshing = true) }
            try {
                val snap = repo.refreshTree()
                _ui.update { s ->
                    val merged = mergeSnapshot(s.tree, snap)
                    val ordered = orderedVisible(merged.notes, s, merged.folders)
                    com.marsglorious.hashnote.OrderDebugLogger.snapshotRefresh(ordered, s.sortMode, s.pinned)
                    s.copy(
                        tree = merged,
                        visibleNotes = ordered,
                        isRefreshing = false,
                        initialLoadComplete = true,
                    )
                }
                scheduleEnrich()
                if (indexOnlySession) {
                    repo.fs.getFolderPath()?.let { repo.fs.setPref(PREF_INDEXED_FOLDER, it) }
                } else {
                    scanAndPatchQuoteTags()
                    maybeProcessReservedLengthTags()
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                // Refresh was superseded by a newer one — not an error, don't log it.
                throw t
            } catch (t: Throwable) {
                CrashReporter.report(app, "refreshTree", t)
                _ui.update { it.copy(isRefreshing = false, initialLoadComplete = true) }
            }
        }
    }

    /**
     * Read note bodies in the background to fill in preview / tags / label that the
     * fast walk skipped, and to keep the FTS index in sync. Updates the UI in batches
     * so re-renders don't thrash on a 4000-note tree. Cancellable: any new refreshTree
     * starts a fresh enrichment pass.
     */
    private fun scheduleEnrich() {
        enrichJob?.cancel()
        enrichJob = viewModelScope.launch {
            // Also re-enrich notes whose createdMillis is 0 — this catches notes that have a
            // cached preview (so were enriched before) but whose FTS entry predates the
            // creation-date feature and never stored a createdMillis value.
            val toEnrich = _ui.value.tree.notes.filter { noteNeedsEnrichment(it) }
            if (toEnrich.isEmpty()) {
                // Nothing to enrich — snapshot the current order as the final state.
                val s = _ui.value
                com.marsglorious.hashnote.OrderDebugLogger.snapshotEnrichDone(
                    s.visibleNotes, s.sortMode, s.pinned, app)
                return@launch
            }
            val batchSize = 25
            val enrichedByPath = HashMap<String, Note>(batchSize * 2)
            for ((i, note) in toEnrich.withIndex()) {
                val enriched = repo.enrichOne(note) ?: continue
                enrichedByPath[note.path] = enriched
                val isBatchEnd = (i + 1) % batchSize == 0 || i == toEnrich.lastIndex
                if (isBatchEnd) {
                    val snapshot = enrichedByPath.toMap()
                    enrichedByPath.clear()
                    _ui.update { s ->
                        val newNotes = s.tree.notes.map { n ->
                            snapshot[n.path] ?: return@map n
                        }
                        s.copy(
                            tree = s.tree.copy(notes = newNotes),
                            visibleNotes = orderedVisible(newNotes, s, s.tree.folders),
                        )
                    }
                }
            }
            // All enrichment batches done — record final order.
            val s = _ui.value
            com.marsglorious.hashnote.OrderDebugLogger.snapshotEnrichDone(
                s.visibleNotes, s.sortMode, s.pinned, app)
        }
    }

    private fun scanAndPatchQuoteTags() {
        if (quoteTagScanDone) return
        quoteTagScanDone = true
        viewModelScope.launch {
            val patched = mutableListOf<Note>()
            for (note in _ui.value.tree.notes) {
                // Never rewrite a note that is currently open in the editor — the autosave
                // is the single writer for open notes; a background write would race with it.
                if (_ui.value.editingPath == note.path) continue
                val changed = repo.rewriteIfChanged(note.path, note.parent, note.createdMillis) { body ->
                    val existing = HASHTAG_REGEX.findAll(body).map { it.groupValues[1].lowercase() }.toHashSet()
                    val needed = detectQuoteTags(body).filter { it.lowercase() !in existing }
                    if (needed.isEmpty()) body
                    else {
                        val trimmed = body.trimEnd()
                        val suffix = needed.joinToString(" ") { "#$it" }
                        if (trimmed.substringAfterLast('\n').trimStart().startsWith("#")) "$trimmed $suffix "
                        else "$trimmed\n\n$suffix "
                    }
                }
                if (changed) patched.add(note)
            }
            if (patched.isEmpty()) return@launch
            // Re-enrich each patched note so updated tags appear in the listing immediately.
            // A full refreshTree() won't help because scheduleEnrich() skips notes that
            // already have a non-empty preview from the initial enrich pass.
            val enriched = HashMap<String, Note>()
            for (note in patched) {
                enriched[note.path] = repo.enrichOne(note) ?: continue
            }
            _ui.update { s ->
                val newNotes = s.tree.notes.map { n -> enriched[n.path] ?: n }
                val ordered = orderedVisible(newNotes, s, s.tree.folders)
                com.marsglorious.hashnote.OrderDebugLogger.snapshotScanDone(ordered, s.sortMode, s.pinned, app)
                s.copy(
                    tree = s.tree.copy(notes = newNotes),
                    visibleNotes = ordered,
                )
            }
        }
    }

    /** Run the reserved-tag pass once per session, but only if the version stamp is stale. */
    private fun maybeProcessReservedLengthTags() {
        if (!startedUp || reservedTagScanDone) return
        viewModelScope.launch {
            val enabled = _ui.value.reservedLengthTagsEnabled
            val stamp = repo.fs.getPref(PREF_RESERVED_TAGS_VERSION)
            val target = if (enabled) RESERVED_TAGS_VERSION else "off"
            if (stamp == target) { reservedTagScanDone = true; return@launch }
            processReservedLengthTags(enabled)
        }
    }

    /**
     * Startup pass that brings every note's reserved shape tags in line with [enabled]: adds or
     * corrects #sentence/#line/#paragraph + #short/#long, or strips them when off. Runs once per
     * session, and only when the persisted version stamp is stale — that stamp is the "processed"
     * flag, bumped by [RESERVED_TAGS_VERSION] when the classification changes. Notes that already
     * carry the right tags aren't rewritten (LengthTags.apply is a no-op on them).
     */
    private fun processReservedLengthTags(enabled: Boolean) {
        if (reservedTagScanDone) return
        reservedTagScanDone = true
        viewModelScope.launch(Dispatchers.IO) {
            val patched = mutableListOf<Note>()
            for (note in _ui.value.tree.notes) {
                // Never rewrite a note currently open in the editor.
                if (_ui.value.editingPath == note.path) continue
                val changed = repo.rewriteIfChanged(note.path, note.parent, note.createdMillis) { body ->
                    LengthTags.apply(body, enabled)
                }
                if (changed) patched.add(note)
            }
            repo.fs.setPref(PREF_RESERVED_TAGS_VERSION, if (enabled) RESERVED_TAGS_VERSION else "off")
            if (patched.isEmpty()) return@launch
            val enriched = HashMap<String, Note>()
            for (note in patched) enriched[note.path] = repo.enrichOne(note) ?: continue
            _ui.update { s ->
                val newNotes = s.tree.notes.map { n -> enriched[n.path] ?: n }
                s.copy(
                    tree = s.tree.copy(notes = newNotes),
                    visibleNotes = orderedVisible(newNotes, s, s.tree.folders),
                )
            }
        }
    }

    /**
     * Merge the freshly-walked SAF snapshot with the current in-memory tree, preserving
     * any optimistic entries (just-created notes/folders) that the walk hasn't picked up
     * yet — the underlying ExternalStorageProvider often serves a stale child listing
     * for several seconds after createFile/createDirectory. Without this merge, refresh
     * would wipe the optimistic insert and the user would see their fresh entry vanish.
     */
    private fun suppressPath(path: String) {
        pendingRemovals.add(path)
        pendingRemovalAt[path] = System.currentTimeMillis()
    }

    private fun unsuppressPath(path: String) {
        pendingRemovals.remove(path)
        pendingRemovalAt.remove(path)
    }

    private fun mergeSnapshot(existing: TreeSnapshot, fresh: TreeSnapshot): TreeSnapshot =
        reconcileTree(existing, fresh, pendingRemovals, pendingRemovalAt, optimisticPaths)

    fun toggleFolder(path: String) {
        _ui.update { s ->
            val next = if (path in s.expandedFolders) s.expandedFolders - path else s.expandedFolders + path
            s.copy(
                expandedFolders = next,
                visibleNotes = orderedVisible(s.tree.notes, s.copy(expandedFolders = next), s.tree.folders),
            )
        }
        persistExpanded()
    }

    private fun persistExpanded() {
        val snapshot = _ui.value.expandedFolders.joinToString("\n")
        viewModelScope.launch { repo.fs.setPref(PREF_EXPANDED, snapshot) }
    }

    fun setSortMode(mode: SortMode) {
        _ui.update { s ->
            s.copy(
                sortMode = mode,
                visibleNotes = orderedVisible(s.tree.notes, s.copy(sortMode = mode), s.tree.folders),
            )
        }
        viewModelScope.launch { repo.fs.setPref(PREF_SORT_MODE, mode.name) }
    }

    fun togglePin(path: String) {
        _ui.update { s ->
            val next = if (path in s.pinned) s.pinned - path else s.pinned + path
            s.copy(
                pinned = next,
                noteMenuFor = null,
                visibleNotes = orderedVisible(s.tree.notes, s.copy(pinned = next), s.tree.folders),
            )
        }
        val snapshot = _ui.value.pinned.joinToString("\n")
        viewModelScope.launch { repo.fs.setPref(PREF_PINNED, snapshot) }
    }

    /** Test seam: the last search that finished (results applied), so tests can wait for it. */
    data class SearchDone(val seq: Long, val query: String)
    private val _searchDone = MutableStateFlow(SearchDone(0, ""))
    val searchDone: StateFlow<SearchDone> = _searchDone.asStateFlow()
    private fun markSearchDone(q: String) = _searchDone.update { SearchDone(it.seq + 1, q) }

    fun setQuery(q: String) {
        // Field update must be synchronous — see HANDOVER gotcha 8 (IME desync).
        _ui.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (q.isBlank()) {
                _ui.update { s ->
                    if (s.query.isNotBlank()) return@update s
                    s.copy(
                        visibleNotes = orderedVisible(s.tree.notes, s, s.tree.folders),
                        searchHighlights = emptyMap(),
                    )
                }
                markSearchDone(q)
                return@launch
            }
            // Debounce: coalesce rapid keystrokes so the filter runs once typing settles
            // rather than on every character. Cancellation makes abandoned work cheap.
            delay(90.milliseconds)
            val needle = q.trim()
            val notes = _ui.value.tree.notes
            // Strict case-insensitive substring match on title / preview / label / tags —
            // results the user can recognise as matches.
            val matched = notes.filter { n ->
                n.title.contains(needle, ignoreCase = true) ||
                n.preview.contains(needle, ignoreCase = true) ||
                (n.label?.contains(needle, ignoreCase = true) == true) ||
                n.tags.any { it.contains(needle, ignoreCase = true) }
            }
            val highlights = matched.associate { n ->
                n.path to (indicesOf(n.title, needle) to indicesOf(n.preview, needle))
            }
            // Full-text hits from the FTS index: notes whose *body* matches even though
            // the visible title/preview doesn't. The index existed since v1.0 but search
            // never consulted it — body text was simply unfindable.
            val bodyHits: List<Note> = if (repo.hasNativeIndex) {
                val substringPaths = matched.mapTo(HashSet()) { it.path }
                val byPath = notes.associateBy { it.path }
                runCatching { repo.search(needle, emptyList()) }.getOrDefault(emptyList())
                    .mapNotNull { hit -> byPath[hit.path] }   // only notes that still exist in the tree
                    .filter { it.path !in substringPaths }
            } else emptyList()
            val ordered = (matched + bodyHits)
                .sortedWith(noteComparator(_ui.value.sortMode, _ui.value.pinned))
            _ui.update { s ->
                if (s.query != q) return@update s
                s.copy(visibleNotes = ordered, searchHighlights = highlights)
            }
            markSearchDone(q)
        }
    }

    /** All character offsets where [needle] starts inside [haystack] (case-insensitive). */
    private fun indicesOf(haystack: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        var from = 0
        while (true) {
            val i = haystack.indexOf(needle, from, ignoreCase = true)
            if (i < 0) break
            for (k in needle.indices) out += (i + k)
            from = i + needle.length
        }
        return out
    }

    fun toggleListMode() {
        _ui.update { it.copy(listMode = if (it.listMode == ListViewMode.LIST) ListViewMode.COLLAGE else ListViewMode.LIST) }
        val snapshot = _ui.value.listMode.name
        viewModelScope.launch { repo.fs.setPref(PREF_LIST_MODE, snapshot) }
    }

    fun saveListScrollPosition(index: Int, offset: Int) {
        _ui.update { it.copy(listScrollIndex = index, listScrollOffset = offset) }
    }

    fun saveCollageScrollPosition(index: Int, offset: Int) {
        _ui.update { it.copy(collageScrollIndex = index, collageScrollOffset = offset) }
    }

    /** Visibility filter + pinned-first sort, applied together everywhere the list changes. */
    private fun orderedVisible(notes: List<Note>, s: UiState, folders: List<FolderInfo>): List<Note> =
        filterVisible(notes, s.query, s.expandedFolders, folders)
            .sortedWith(noteComparator(s.sortMode, s.pinned))

    private fun filterVisible(notes: List<Note>, query: String, expanded: Set<String>, folders: List<FolderInfo>): List<Note> {
        if (query.isNotBlank()) return notes
        if (folders.isEmpty()) return notes
        val rootParents = folders.filter { it.depth == 0 }.map { it.parent }.toSet()
        // Index folders by path once so the parent-chain walk below is O(1) per hop
        // rather than a linear scan of all folders — this runs on every list update.
        val foldersByPath = folders.associateBy { it.path }
        return notes.filter { n ->
            if (n.parent in rootParents) return@filter true
            var p = n.parent
            while (true) {
                if (p in expanded) {
                    val f = foldersByPath[p] ?: return@filter true
                    if (f.depth == 0) return@filter true
                    p = f.parent
                } else return@filter false
            }
            @Suppress("UNREACHABLE_CODE") true
        }
    }

    fun newNote(parentFolder: String? = null) {
        viewModelScope.launch {
            val created = repo.create(parentFolder = parentFolder)
            if (created == null) {
                CrashReporter.report(app, "newNote.create",
                    IllegalStateException("repo.create returned null — likely no storage permission " +
                        "or createFile failed (folder=${repo.fs.getFolderPath()})"))
                return@launch
            }
            val (path, parent) = created
            // Remember which note we just created. When its editor closes we decide whether
            // the list should scroll to the top — only if the note actually lands at the top
            // (see closeEditor). Otherwise the list stays wherever the user had scrolled.
            pendingNewNotePath = path
            optimisticPaths.add(path)
            _ui.update { it.copy(folderMenuFor = null) }
            openNoteRaw(path, parent, "", fileNameFor(path))
            refreshTree()
        }
    }

    private fun fileNameFor(path: String): String =
        File(path).name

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
        folders: List<com.marsglorious.hashnote.data.FolderInfo>,
        sortMode: SortMode,
        pinned: Set<String>,
    ): Boolean {
        val knownFolderPaths = folders.map { it.path }.toSet()
        val note = notes.firstOrNull { it.path == notePath } ?: return false
        // Nested note → the folder above it occupies the top, so it isn't at the top.
        if (note.parent in knownFolderPaths) return false
        val topLevelNotes = notes.filter { it.parent !in knownFolderPaths }
        val first = topLevelNotes.sortedWith(noteComparator(sortMode, pinned)).firstOrNull()
        return first?.path == notePath
    }

    fun openNote(note: Note) {
        // Stale database entry from before the file-access migration — these paths are
        // dead and cannot be read or written. Trigger a refresh so the list rebuilds
        // from the real file system and the entry disappears.
        if (note.path.startsWith("content://")) { refreshTree(); return }
        // Already opening this one — ignore re-taps.
        if (_ui.value.editingPath == note.path && _ui.value.screen == Screen.EDITOR) return
        // Read first, switch second. The previous "flip to editor instantly" approach caused
        // a visible flash when the read returned null (stale URI / transient SAF error):
        // editor would open then immediately bounce back to the list, and the next tap on
        // the now-stale cache row repeated the cycle.
        viewModelScope.launch {
            // Single retry — Samsung / cloud SAF providers transiently return null on read
            // even for files that exist. A second attempt usually succeeds.
            var body = repo.read(note.path)
            if (body == null) {
                delay(80.milliseconds)
                body = repo.read(note.path)
            }
            if (body == null) {
                android.util.Log.w("HashNote.AppViewModel", "openNote: read returned null")
                // Stale URI? Refresh and *wait* — earlier behavior fire-and-forgot the
                // refresh, so rapid taps cancelled it before it could land, leaving the
                // user unable to open the note "no matter how many times" they tapped.
                refreshTreeAwait()
                // Try to relocate the same logical note. Title-based lookup is brittle
                // since titles now follow file names (and rename changes the title), so
                // start with URI equality (still works when the URI is just transiently
                // unreadable) and fall back to parent+name proximity.
                val current = _ui.value.tree.notes
                val refreshed = current.firstOrNull { it.path == note.path }
                    ?: current.firstOrNull { it.parent == note.parent && it.title == note.title }
                    ?: current.firstOrNull { it.title == note.title }
                if (refreshed != null) {
                    // One more read attempt against the (possibly fresh) URI.
                    val recoveredBody = repo.read(refreshed.path)
                    if (recoveredBody != null) {
                        openNoteRaw(refreshed.path, refreshed.parent, recoveredBody, fileNameFor(refreshed.path))
                        return@launch
                    }
                    // Read still failing — but the file *exists* (walk found it) and the
                    // user is tapping it. Open the editor anyway with an empty body so
                    // they can at least navigate in. Surface the read failure so they
                    // know not to overwrite content blindly.
                    CrashReporter.report(app, "openNote.unreadable",
                        IllegalStateException("file exists but read kept failing"))
                    openNoteRaw(refreshed.path, refreshed.parent, "", fileNameFor(refreshed.path))
                    return@launch
                }
                // The walk dropped the row (stale cache, or the file vanished between tap
                // and read). Still open an empty editor on the path the user tapped. Closing
                // it without edits does not write, so a missing file is not recreated, and
                // the screen does not bounce back to the list.
                openNoteRaw(note.path, note.parent, "", fileNameFor(note.path))
                return@launch
            }
            openNoteRaw(note.path, note.parent, body, fileNameFor(note.path))
        }
    }

    /**
     * Open the note whose title matches a [[wiki link]] target. Falls back to substring
     * match so "[[groceries]]" finds "Groceries 2026". No-op when nothing matches.
     */
    fun openWikiLink(target: String) {
        val t = target.trim()
        if (t.isEmpty()) return
        val notes = _ui.value.tree.notes
        val hit = notes.firstOrNull { it.title.equals(t, ignoreCase = true) }
            ?: notes.firstOrNull { it.title.contains(t, ignoreCase = true) }
            ?: return
        val currentPath = _ui.value.editingPath
        // Push before closeEditor wipes editingPath from state.
        if (currentPath != null) {
            _ui.update { it.copy(wikiLinkBackStack = it.wikiLinkBackStack + currentPath) }
        }
        if (_ui.value.screen == Screen.EDITOR) closeEditor(navigate = false)
        openNote(hit)
    }

    fun navigateBack() {
        val stack = _ui.value.wikiLinkBackStack
        if (stack.isEmpty()) { closeEditor(); return }
        val prevPath = stack.last()
        val note = _ui.value.tree.notes.firstOrNull { it.path == prevPath }
        _ui.update { it.copy(wikiLinkBackStack = stack.dropLast(1)) }
        if (note == null) { closeEditor(); return }
        if (_ui.value.screen == Screen.EDITOR) closeEditor(navigate = false)
        openNote(note)
    }

    /** Refresh the tree and suspend until it actually completes (or fails). */
    private suspend fun refreshTreeAwait() {
        refreshJob?.cancel()
        val job = viewModelScope.launch {
            _ui.update { it.copy(isRefreshing = true) }
            try {
                val snap = repo.refreshTree()
                _ui.update { s ->
                    val merged = mergeSnapshot(s.tree, snap)
                    s.copy(
                        tree = merged,
                        visibleNotes = orderedVisible(merged.notes, s, merged.folders),
                        isRefreshing = false,
                    )
                }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                CrashReporter.report(app, "refreshTreeAwait", t)
                _ui.update { it.copy(isRefreshing = false) }
            }
        }
        refreshJob = job
        job.join()
    }

    /** True for the auto-generated default names ("Untitled", "Untitled 2", …). */
    private fun isDefaultUntitled(title: String): Boolean =
        UNTITLED_REGEX.matches(title)

    internal fun openNoteRaw(path: String, parent: String, raw: String, fileName: String = "") {
        // Title is the on-disk file name (minus .md). Body is whatever's in the file —
        // no `# Heading` stripping anymore, so the body field always shows exactly what
        // the user typed. Saving the title field renames the file.
        // A note that still carries its default "Untitled" / "Untitled N" name opens with an
        // empty title field (the editor shows a faint "Title" hint) so the user can type
        // straight away instead of backspacing the placeholder out. The listing still shows
        // "Untitled" for these files. On close, an empty title leaves the file name as-is.
        val fileTitle = com.marsglorious.hashnote.data.titleFromFileName(fileName)
        val titleLine = if (isDefaultUntitled(fileTitle)) "" else fileTitle
        val titleTfv = TextFieldValue(titleLine, TextRange(titleLine.length))
        val bodyTfv = TextFieldValue(raw, TextRange(0))
        openedNoteBody = raw
        openedNoteTitle = titleLine
        history.reset(EditorSnapshot(titleTfv, bodyTfv))
        _ui.update {
            it.copy(
                screen = Screen.EDITOR,
                editorMode = EditorMode.EDIT,
                editingPath = path, editingParent = parent,
                editingTitle = titleTfv, editingBody = bodyTfv,
                canUndo = false, canRedo = false,
                readerContext = null,
            )
        }
    }

    fun toggleEditorMode() {
        if (readerBodyPending) return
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
     * time and commits to it here, rather than re-deriving pool[idx+delta] at commit — which
     * could pick a different note (or none) if the background enrich pass re-sorted the pool
     * during the ~220ms slide, making the note flip to something else just after it settled.
     */
    fun navigateReaderTo(target: Note) {
        val s = _ui.value
        val currentPath = s.editingPath ?: return
        if (target.path == currentPath) return

        // Drop any autosave aimed at the note we are leaving. If that note has
        // unsaved edits and we are not still showing a preview, flush them now
        // so the delayed job cannot write the next note's preview over a file.
        saveJob?.cancel()
        if (!readerBodyPending && currentPath.let { s.editingBody.text != openedNoteBody }) {
            val leaving = currentPath
            val parent = s.editingParent
            val text = s.editingBody.text
            val created = s.tree.notes.firstOrNull { it.path == leaving }?.createdMillis ?: 0L
            viewModelScope.launch { repo.write(leaving, parent, text, created) }
        }

        val titleLine = readerTitle(target.path)
        val titleTfv = TextFieldValue(titleLine, TextRange(titleLine.length))
        val cachedBody = prefetchCache.remove(target.path)

        if (cachedBody != null) {
            // Full body available synchronously — open with no pending load.
            readerBodyPending = false
            val bodyTfv = TextFieldValue(cachedBody, TextRange(0))
            openedNoteTitle = titleLine
            openedNoteBody = cachedBody
            history.reset(EditorSnapshot(titleTfv, bodyTfv))
            _ui.update {
                it.copy(
                    editorMode = EditorMode.RENDER,
                    editingPath = target.path,
                    editingParent = target.parent,
                    editingTitle = titleTfv,
                    editingBody = bodyTfv,
                    canUndo = false, canRedo = false,
                )
            }
            return
        }

        // No prefetched body: show preview text display-only while full body loads.
        // readerBodyPending blocks autosave, close-save, and edits so the preview
        // cannot be written back over the real note.
        readerBodyPending = true
        val previewTfv = TextFieldValue(target.preview, TextRange(0))
        openedNoteTitle = titleLine
        openedNoteBody = target.preview
        history.reset(EditorSnapshot(titleTfv, previewTfv))
        _ui.update {
            it.copy(
                editorMode = EditorMode.RENDER,
                editingPath = target.path,
                editingParent = target.parent,
                editingTitle = titleTfv,
                editingBody = previewTfv,
                canUndo = false, canRedo = false,
            )
        }
        viewModelScope.launch {
            var body = repo.read(target.path)
            if (body == null) { delay(80.milliseconds); body = repo.read(target.path) }
            body ?: return@launch
            if (_ui.value.editingPath != target.path) return@launch
            if (!readerBodyPending) return@launch
            val userEdited = history.canUndo
            readerBodyPending = false
            openedNoteBody = body
            if (userEdited) return@launch
            val bodyTfv = TextFieldValue(body, TextRange(0))
            history.reset(EditorSnapshot(_ui.value.editingTitle, bodyTfv))
            _ui.update { it.copy(editingBody = bodyTfv, canUndo = false, canRedo = false) }
        }
    }

    fun closeEditor(navigate: Boolean = true) {
        // A swipe that is still showing the preview must not write that preview to disk.
        if (readerBodyPending) {
            readerBodyPending = false
            saveJob?.cancel()
            _ui.update {
                it.copy(
                    screen = if (navigate) Screen.LIST else it.screen,
                    editorMode = EditorMode.EDIT,
                    editingPath = null, editingParent = "",
                    editingTitle = TextFieldValue(""), editingBody = TextFieldValue(""),
                    canUndo = false, canRedo = false,
                    readerContext = null,
                    wikiLinkBackStack = if (navigate) emptyList() else it.wikiLinkBackStack,
                )
            }
            return
        }
        // Snapshot the editor contents BEFORE we swap to LIST so the background
        // save sees them, but flip the screen immediately so the user sees no delay.
        val s = _ui.value
        val path = s.editingPath
        val parent = s.editingParent
        val titleText = s.editingTitle.text
        val bodyText = s.editingBody.text
        saveJob?.cancel()
        _ui.update {
            it.copy(
                screen = if (navigate) Screen.LIST else it.screen,
                editorMode = EditorMode.EDIT,
                editingPath = null, editingParent = "",
                editingTitle = TextFieldValue(""), editingBody = TextFieldValue(""),
                canUndo = false, canRedo = false,
                readerContext = null,
                wikiLinkBackStack = if (navigate) emptyList() else it.wikiLinkBackStack,
            )
        }
        // Detect real edits up front. Opening a note and closing it unchanged must not write
        // the file (that would bump its modified date and reorder the list) nor rename it.
        // Inject any missing quote hashtags into the body before saving so they land
        // on disk in one write and appear immediately in the list — not during editing.
        // Only when the body was edited: viewing an unchanged note never writes it (this also
        // keeps the first launch on an existing folder read-only, see indexOnlySession).
        val existingTags = HASHTAG_REGEX.findAll(bodyText).map { it.groupValues[1].lowercase() }.toHashSet()
        val missingQuoteTags = if (bodyText == openedNoteBody) emptyList()
            else detectQuoteTags(bodyText).filter { it.lowercase() !in existingTags }
        val withQuoteTags = if (missingQuoteTags.isNotEmpty()) {
            val trimmed = bodyText.trimEnd()
            val suffix = missingQuoteTags.joinToString(" ") { "#$it" }
            if (trimmed.substringAfterLast('\n').trimStart().startsWith("#")) "$trimmed $suffix "
            else "$trimmed\n\n$suffix "
        } else bodyText
        // Refresh the reserved shape tags — but ONLY when the user actually edited the body.
        // The startup pass tags every note, so opening and closing an unchanged note must still
        // be a no-op (writing would bump its mtime and reorder the list just from viewing).
        val userEditedBody = withQuoteTags != openedNoteBody
        val finalBodyText = if (userEditedBody)
            LengthTags.apply(withQuoteTags, _ui.value.reservedLengthTagsEnabled)
        else withQuoteTags

        val bodyChanged = finalBodyText != openedNoteBody
        val titleChanged = titleText != openedNoteTitle
        val isNewNote = path == pendingNewNotePath
        viewModelScope.launch {
            if (path != null && !path.startsWith("content://")) {
                if (!bodyChanged && !titleChanged && !isNewNote) {
                    // Existing note opened without edits — leave the file and its timestamps
                    // completely alone (no write, no reorder). A brand-new note still falls
                    // through so it gets inserted into the list and can scroll into view.
                    return@launch
                }
                val existingCreated = _ui.value.tree.notes.firstOrNull { it.path == path }?.createdMillis ?: 0L
                val wrote = if (bodyChanged) {
                    runCatching { repo.write(path, parent, finalBodyText, existingCreated) }
                        .onFailure { CrashReporter.report(app, "closeEditor.write.throw", it) }
                        .getOrDefault(false)
                } else true
                if (bodyChanged && !wrote) {
                    CrashReporter.report(app, "closeEditor.save",
                        IllegalStateException("write returned false bodyLen=${finalBodyText.length}"))
                }
                val renamedUri: String? = if (wrote && titleChanged && titleText.isNotBlank()) {
                    // Blank title → leave the file name as-is (default "Untitled" notes open
                    // with an empty field; closing without typing must not rename the file).
                    runCatching { repo.renameToMatchTitle(path, parent, titleText, existingCreated) }
                        .onFailure { CrashReporter.report(app, "closeEditor.rename.throw", it) }
                        .getOrNull()
                } else null
                val finalUri = renamedUri ?: path
                // SAF providers (Samsung's ExternalStorageProvider in particular) often
                // serve stale child-listings right after createFile, so refreshTree's
                // listFiles() walk won't see a brand-new note until the provider's cache
                // catches up — which can take until the app is restarted. Splice the just-
                // saved note into the in-memory tree directly so the user sees it
                // immediately. Source the preview from a fresh read of the persisted file
                // (not the editor buffer) so the list can't desync with disk; if the read
                // fails, skip the optimistic insert and let refreshTree do its thing.
                val persisted = runCatching { repo.read(finalUri) }.getOrNull()
                if (persisted != null) {
                    val now = System.currentTimeMillis()
                    val original = _ui.value.tree.notes.firstOrNull { it.path == path || it.path == finalUri }
                    val fileName = fileNameFor(finalUri).ifBlank { "Untitled.md" }
                    // Only a real content write advances the modified date; a rename-only close
                    // keeps the file's existing mtime (renaming doesn't touch it).
                    val mtime = if (bodyChanged) now else (original?.modifiedMillis ?: now)
                    // Re-derive tags/label from the persisted text so hashtags the user just
                    // typed appear in the list row immediately. Reusing original?.tags kept the
                    // stale set until the next restart re-read them from the index cache.
                    val meta = runCatching {
                        com.marsglorious.hashnote.data.extractMeta(finalUri, parent, fileName, persisted, mtime)
                    }.getOrNull()
                    val justSaved = Note(
                        path = finalUri, parent = parent,
                        title = com.marsglorious.hashnote.data.titleFromFileName(fileName),
                        preview = persisted.take(200),
                        modifiedMillis = mtime,
                        createdMillis = original?.createdMillis ?: now,
                        tags = meta?.tags ?: original?.tags ?: emptyList(),
                        label = meta?.label ?: original?.label,
                    )
                    if (finalUri != path) suppressPath(path)
                    optimisticPaths.add(finalUri)
                    if (isNewNote) pendingNewNotePath = null
                    _ui.update { st ->
                        val rest = st.tree.notes.filter { it.path != path && it.path != finalUri }
                        val merged = (listOf(justSaved) + rest).sortedWith(stableDisplayDesc)
                        // Only a brand-new note that actually lands at the top of the list
                        // makes the list scroll up; every other edit leaves scroll untouched.
                        val toTop = isNewNote &&
                            isNoteAtTopOfList(finalUri, merged, st.tree.folders, st.sortMode, st.pinned)
                        st.copy(
                            tree = st.tree.copy(notes = merged),
                            visibleNotes = orderedVisible(merged, st, st.tree.folders),
                            scrollListToTop = st.scrollListToTop || toTop,
                        )
                    }
                }
            }
            refreshTree()
        }
    }

    fun onTitleChange(t: TextFieldValue) {
        if (readerBodyPending) return
        history.record(EditorSnapshot(t, _ui.value.editingBody))
        _ui.update { it.copy(editingTitle = t, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    fun onBodyChange(b: TextFieldValue) {
        if (readerBodyPending) return
        val next = continueListInput(_ui.value.editingBody, b) ?: b
        history.record(EditorSnapshot(_ui.value.editingTitle, next))
        _ui.update { it.copy(editingBody = next, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    fun undo() {
        if (readerBodyPending) return
        val prev = history.undo() ?: return
        _ui.update { it.copy(
            editingTitle = prev.title, editingBody = prev.body,
            canUndo = history.canUndo, canRedo = history.canRedo,
        ) }
        scheduleSave()
    }

    fun redo() {
        if (readerBodyPending) return
        val next = history.redo() ?: return
        _ui.update { it.copy(
            editingTitle = next.title, editingBody = next.body,
            canUndo = history.canUndo, canRedo = history.canRedo,
        ) }
        scheduleSave()
    }

    fun format(kind: FormatKind) {
        if (readerBodyPending) return
        val cur = _ui.value.editingBody
        val range = EditorHistory.safeRange(cur)
        val r = MarkdownFormat.apply(cur.text, range.first, range.last, kind)
        val next = TextFieldValue(r.text, TextRange(r.selStart, r.selEnd))
        history.record(EditorSnapshot(_ui.value.editingTitle, next))
        _ui.update { it.copy(editingBody = next, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch { delay(500); saveNow() }
    }

    fun saveNow() {
        if (readerBodyPending) return
        saveJob?.cancel()
        val s = _ui.value
        val path = s.editingPath ?: return
        saveJob = viewModelScope.launch {
            _ui.update { it.copy(isSaving = true) }
            // Body verbatim — title is the file name and renames separately on close.
            val existingCreated = s.tree.notes.firstOrNull { it.path == path }?.createdMillis ?: 0L
            val bodyText = s.editingBody.text
            val ok = runCatching { repo.write(path, s.editingParent, bodyText, existingCreated) }.getOrDefault(false)
            if (!ok) {
                CrashReporter.report(app, "saveNow",
                    IllegalStateException("autosave write failed"))
                _ui.update { it.copy(isSaving = false, lastSavedAt = System.currentTimeMillis()) }
                return@launch
            }
            // Patch the note's tags and preview in the in-memory tree immediately so the
            // listing reflects removed/added hashtags without waiting for a full refreshTree.
            val meta = extractMeta(path, s.editingParent, File(path).name, bodyText, System.currentTimeMillis())
            _ui.update { state ->
                val updatedNotes = state.tree.notes.map { n ->
                    if (n.path == path) n.copy(tags = meta.tags, preview = meta.preview) else n
                }
                val updatedTree = state.tree.copy(notes = updatedNotes)
                state.copy(
                    isSaving = false,
                    lastSavedAt = System.currentTimeMillis(),
                    tree = updatedTree,
                    visibleNotes = orderedVisible(updatedTree.notes, state, updatedTree.folders),
                )
            }
        }
    }

    /** Share a note from the list — reads the body fresh so the share always matches disk. */
    fun shareNote(note: Note) {
        _ui.update { it.copy(noteMenuFor = null) }
        viewModelScope.launch {
            val body = repo.read(note.path) ?: note.preview
            _shareEvents.tryEmit(note.title to body)
        }
    }

    /** Share the note currently open in the editor, straight from the buffer. */
    fun shareCurrentNote() {
        val s = _ui.value
        if (s.editingPath == null) return
        _shareEvents.tryEmit(s.editingTitle.text to s.editingBody.text)
    }

    /**
     * Set rating on a note from the list dropdown. Writes the hashtag to the note body and
     * updates the in-memory tags optimistically so the chip appears immediately.
     * Also updates editingBody if this note is currently open in the editor.
     */
    fun setRating(path: String, rating: NoteRating?) {
        val note = _ui.value.tree.notes.firstOrNull { it.path == path } ?: return
        val ratingKeys = NoteRating.entries.map { it.key }.toSet()
        // Optimistic: update tags so the chip shows immediately
        val newTags = note.tags.filter { it !in ratingKeys }.let {
            if (rating != null) it + rating.key else it
        }
        _ui.update { state ->
            val updatedNotes = state.tree.notes.map { n ->
                if (n.path == path) n.copy(tags = newTags) else n
            }
            val updatedTree = state.tree.copy(notes = updatedNotes)
            // If this note is open in the editor, patch the body text too
            val editingBody = if (state.editingPath == path)
                state.editingBody.copy(text = applyRatingToBody(state.editingBody.text, rating))
            else state.editingBody
            state.copy(
                tree = updatedTree,
                visibleNotes = orderedVisible(updatedNotes, state, updatedTree.folders),
                editingBody = editingBody,
            )
        }
        viewModelScope.launch {
            repo.setRating(path, note.parent, rating, note.createdMillis)
        }
    }

    /** Set rating from inside the editor — modifies the body text directly. */
    fun setRatingInEditor(rating: NoteRating?) {
        _ui.update { s ->
            val newText = applyRatingToBody(s.editingBody.text, rating)
            s.copy(editingBody = s.editingBody.copy(text = newText, selection = TextRange(newText.length)))
        }
        scheduleSave()
    }

    fun openNoteMenu(path: String) { _ui.update { it.copy(noteMenuFor = path) } }
    fun closeNoteMenu() { _ui.update { it.copy(noteMenuFor = null) } }
    fun openFolderMenu(path: String) { _ui.update { it.copy(folderMenuFor = path) } }
    fun closeFolderMenu() { _ui.update { it.copy(folderMenuFor = null) } }

    fun startMove(noteUri: String, parent: String) {
        _ui.update { it.copy(noteMenuFor = null, folderPickerFor = FolderPickerTask.Move(noteUri, parent)) }
    }
    fun startCopy(noteUri: String) {
        _ui.update { it.copy(noteMenuFor = null, folderPickerFor = FolderPickerTask.Copy(noteUri)) }
    }
    fun startMoveSelection() {
        val paths = _ui.value.selectedPaths.toList()
        if (paths.isEmpty()) return
        _ui.update { it.copy(folderPickerFor = FolderPickerTask.MoveMany(paths)) }
    }
    fun cancelFolderPicker() { _ui.update { it.copy(folderPickerFor = null) } }

    fun completeFolderPicker(targetFolderUri: String) {
        val task = _ui.value.folderPickerFor ?: return
        // Capture parent paths before the optimistic removal erases them from the tree.
        val manyParents: Map<String, String> = if (task is FolderPickerTask.MoveMany) {
            _ui.value.tree.notes.filter { it.path in task.paths }.associate { it.path to it.parent }
        } else emptyMap()
        // Optimistically drop source notes from the list immediately for Move tasks.
        when (task) {
            is FolderPickerTask.Move -> {
                suppressPath(task.noteUri)
                _ui.update { s ->
                    val rest = s.tree.notes.filter { it.path != task.noteUri }
                    s.copy(tree = s.tree.copy(notes = rest), visibleNotes = orderedVisible(rest, s, s.tree.folders))
                }
            }
            is FolderPickerTask.MoveMany -> {
                task.paths.forEach { suppressPath(it) }
                _ui.update { s ->
                    val rest = s.tree.notes.filter { it.path !in task.paths }
                    s.copy(
                        tree = s.tree.copy(notes = rest),
                        visibleNotes = orderedVisible(rest, s, s.tree.folders),
                        selectedPaths = emptySet(),
                    )
                }
            }
            else -> Unit
        }
        viewModelScope.launch {
            val ok = when (task) {
                is FolderPickerTask.Move -> repo.moveTo(task.noteUri, task.noteParent, targetFolderUri)
                is FolderPickerTask.Copy -> repo.copyTo(task.noteUri, targetFolderUri)
                is FolderPickerTask.MoveMany -> {
                    var allOk = true
                    for (path in task.paths) {
                        val parent = manyParents[path] ?: continue
                        if (!repo.moveTo(path, parent, targetFolderUri)) allOk = false
                    }
                    allOk
                }
            }
            if (!ok) {
                if (task is FolderPickerTask.Move) unsuppressPath(task.noteUri)
                if (task is FolderPickerTask.MoveMany) task.paths.forEach { unsuppressPath(it) }
                CrashReporter.report(app, "completeFolderPicker",
                    IllegalStateException("folder move/copy returned false"))
            }
            _ui.update { it.copy(folderPickerFor = null) }
            refreshTree()
        }
    }

    fun deleteToTrash(noteUri: String, parent: String) {
        suppressPath(noteUri)
        _ui.update { current ->
            val filteredNotes = current.tree.notes.filter { it.path != noteUri }
            val filteredVisible = current.visibleNotes.filter { it.path != noteUri }
            current.copy(
                noteMenuFor = null,
                tree = current.tree.copy(notes = filteredNotes),
                visibleNotes = filteredVisible
            )
        }
        viewModelScope.launch {
            val moved = repo.moveToTrash(noteUri, parent)
            if (!moved) {
                // Optimistic remove lied to the user — put the note back so it isn't lost
                // from view, and report so the failure is visible.
                unsuppressPath(noteUri)
                refreshTreeAwait()
                CrashReporter.report(app, "deleteToTrash",
                    IllegalStateException("moveToTrash returned false"))
                return@launch
            }
            // Refresh main tree (off-screen) and trash listing (the one user sees).
            refreshTree()
            val trashNotes = repo.refreshTrash()
            _ui.update { it.copy(trashNotes = trashNotes) }
        }
    }

    fun openTrash() {
        // Navigate immediately so the screen opens without waiting for SAF I/O.
        _ui.update { it.copy(screen = Screen.TRASH) }
        viewModelScope.launch {
            val notes = repo.refreshTrash()
            _ui.update { it.copy(trashNotes = notes) }
        }
    }

    fun openTrashViewer(note: Note) {
        viewModelScope.launch {
            val body = repo.read(note.path) ?: note.preview
            _ui.update { it.copy(trashViewerNote = note, trashViewerBody = body) }
        }
    }

    fun closeTrashViewer() {
        _ui.update { it.copy(trashViewerNote = null, trashViewerBody = null) }
    }

    fun toggleNoteSelection(path: String) {
        _ui.update { s ->
            val sel = s.selectedPaths
            s.copy(selectedPaths = if (path in sel) sel - path else sel + path)
        }
    }

    fun clearSelection() {
        _ui.update { it.copy(selectedPaths = emptySet()) }
    }

    fun deleteSelectionToTrash() {
        val selected = _ui.value.selectedPaths.toList()
        if (selected.isEmpty()) return
        // Look up each note's parent BEFORE the optimistic tree removal wipes them.
        val notesByPath: Map<String, Note> = _ui.value.tree.notes
            .filter { it.path in selected }
            .associateBy { it.path }
        selected.forEach { suppressPath(it) }
        _ui.update { s ->
            val filteredNotes = s.tree.notes.filter { it.path !in selected }
            s.copy(
                selectedPaths = emptySet(),
                tree = s.tree.copy(notes = filteredNotes),
                visibleNotes = s.visibleNotes.filter { it.path !in selected },
            )
        }
        viewModelScope.launch {
            var anyFailed = false
            for (path in selected) {
                val note = notesByPath[path]
                    ?: repo.cachedNotes().firstOrNull { it.path == path }
                if (note == null) { unsuppressPath(path); continue }
                val moved = repo.moveToTrash(path, note.parent)
                if (!moved) {
                    unsuppressPath(path)
                    anyFailed = true
                }
            }
            if (anyFailed) {
                CrashReporter.report(app, "deleteSelectionToTrash",
                    IllegalStateException("moveToTrash failed for ${selected.size} notes"))
            }
            refreshTree()
            _ui.update { it.copy(trashNotes = repo.refreshTrash()) }
        }
    }

    fun restoreFromTrash(noteUri: String) {
        viewModelScope.launch {
            val ok = repo.restoreFromTrash(noteUri)
            if (!ok) {
                CrashReporter.report(app, "restoreFromTrash",
                    IllegalStateException("restoreFromTrash returned false"))
            }
            val notes = repo.refreshTrash()
            _ui.update { it.copy(trashNotes = notes) }
            refreshTree()
        }
    }

    /** "Delete forever" now asks first — a one-tap permanent delete was too easy to fat-finger. */
    fun requestDeletePermanently(noteUri: String) {
        _ui.update { it.copy(confirmDeleteForever = noteUri) }
    }
    fun cancelDeletePermanently() { _ui.update { it.copy(confirmDeleteForever = null) } }
    fun confirmDeletePermanently() {
        val uri = _ui.value.confirmDeleteForever ?: return
        _ui.update { it.copy(confirmDeleteForever = null) }
        viewModelScope.launch {
            val ok = repo.deletePermanently(uri)
            if (!ok) {
                CrashReporter.report(app, "deletePermanently",
                    IllegalStateException("deletePermanently returned false for $uri"))
            }
            val notes = repo.refreshTrash()
            _ui.update { it.copy(trashNotes = notes) }
        }
    }

    fun requestEmptyTrash() { _ui.update { it.copy(confirmEmptyTrash = true) } }
    fun cancelEmptyTrash() { _ui.update { it.copy(confirmEmptyTrash = false) } }
    fun confirmEmptyTrash() {
        _ui.update { it.copy(confirmEmptyTrash = false) }
        viewModelScope.launch {
            runCatching { repo.emptyTrash() }
                .onFailure { CrashReporter.report(app, "emptyTrash", it) }
            val notes = repo.refreshTrash()
            _ui.update { it.copy(trashNotes = notes) }
        }
    }

    fun openSettings() { _ui.update { it.copy(screen = Screen.SETTINGS) } }
    fun backToList() { _ui.update { it.copy(screen = Screen.LIST) } }

    /** Open the hashtag picker: rank all known tags by relevance (including those already in the note). */
    fun openHashtagPicker() {
        val s = _ui.value
        val body = s.editingBody.text
        val title = s.editingTitle.text
        val existingLower = HASHTAG_REGEX.findAll("$body $title")
            .map { it.groupValues[1].lowercase() }
            .toHashSet()
        val suggestions = rankHashtagSuggestions(s.tree.notes, body, title, emptySet(), alwaysInclude = existingLower)
        _ui.update { it.copy(hashtagPickerOpen = true, hashtagSuggestions = suggestions) }
    }

    /**
     * Rank hashtags collected from every note in the tree by relevance to the current note.
     *
     * Algorithm (in order of weight):
     *  1. **Mentions** (×200, cap 1000): stemmed tag words in title (×5 bonus) or body,
     *     plus synonym matches at 40% credit. Primary signal.
     *  2. **TF-IDF overlap** (0–350): IDF-weighted sum of current note stems that appear in the
     *     tag group's combined vocabulary, normalised by note size. Rare shared words score more
     *     than common ones; popular tags no longer win just from having huge vocabularies.
     *  3. **Popularity** (log₁₀ scale, cap 60): minor tie-breaker.
     *  4. **Length similarity** (cap 25) and **recency** (cap 50): weak signals.
     */
    private fun rankHashtagSuggestions(
        notes: List<Note>,
        body: String,
        title: String,
        excludeTags: Set<String>,
        alwaysInclude: Set<String> = emptySet(),
        limit: Int = 20,
    ): List<HashtagSuggestion> {
        // --- Pass 1: build IDF table over all notes (stemmed) ---
        val docFreq = HashMap<String, Int>()
        for (n in notes) {
            for (w in wordsOf(n.title + " " + n.preview).map { stem(it) }.toHashSet()) {
                docFreq[w] = (docFreq[w] ?: 0) + 1
            }
        }
        val totalDocs = notes.size.coerceAtLeast(1).toDouble()
        fun idf(w: String) = kotlin.math.ln((totalDocs + 1.0) / ((docFreq[w] ?: 0).toDouble() + 1.0))

        // --- Pass 2: per-tag aggregation with stemmed vocab ---
        class TagAgg(var display: String) {
            var count = 0
            var lastUsedMillis = 0L
            val vocab = HashSet<String>()   // stemmed words from notes carrying this tag
            var totalLen = 0L
        }
        val agg = HashMap<String, TagAgg>()
        for (n in notes) {
            if (n.tags.isEmpty()) continue
            val noteStems = wordsOf(n.title + " " + n.preview).map { stem(it) }
            val noteLen = (n.title.length + n.preview.length).toLong()
            for (raw in n.tags) {
                if (raw.isBlank()) continue
                val a = agg.getOrPut(raw.lowercase()) { TagAgg(raw) }
                a.count++
                if (n.modifiedMillis > a.lastUsedMillis) {
                    a.lastUsedMillis = n.modifiedMillis
                    a.display = raw
                }
                a.vocab.addAll(noteStems)
                a.totalLen += noteLen
            }
        }
        if (agg.isEmpty()) return emptyList()

        // --- Prepare current-note stems ---
        val titleStems = wordsOf(title).map { stem(it) }
        val bodyStems  = wordsOf(body).map  { stem(it) }
        val currentStemSet = (titleStems + bodyStems).toHashSet()
        val currentLen = (body.length + title.length).toLong()
        val now = System.currentTimeMillis()

        return agg.entries
            .filter { it.key !in excludeTags && it.key !in LengthTags.RESERVED }
            .map { (key, a) ->
                val tagWords = key.split(WORD_SPLIT_REGEX).filter { it.length >= 3 }
                val tagStemSet = (listOf(key) + tagWords).map { stem(it) }.toHashSet()
                val tagSynStemSet = tagStemSet.flatMap { synonymStemsOf(it) }.toHashSet() - tagStemSet

                // Mentions: title words count 5×; synonym hits count 40%.
                val titleExact = titleStems.count { it in tagStemSet }
                val bodyExact  = bodyStems.count  { it in tagStemSet }
                val titleSyn   = titleStems.count { it in tagSynStemSet }
                val bodySyn    = bodyStems.count  { it in tagSynStemSet }
                val rawMentions = titleExact * 5.0 + bodyExact + (titleSyn * 5.0 + bodySyn) * 0.4
                val mentionScore = (rawMentions * 200).toLong().coerceAtMost(1000)

                // TF-IDF overlap: IDF-weighted shared stems, normalised by current note vocab size.
                val tfidfSum = currentStemSet.sumOf { sw ->
                    val hit = sw in a.vocab || synonymStemsOf(sw).any { it in a.vocab }
                    if (hit) idf(sw) else 0.0
                }
                val overlapScore = (tfidfSum / maxOf(currentStemSet.size, 1).toDouble() * 350)
                    .toLong().coerceAtMost(350)

                // Length similarity to the tag group's average note length.
                val avgLen = if (a.count > 0) a.totalLen / a.count else 0L
                val lengthScore = if (avgLen == 0L || currentLen == 0L) 0L else {
                    val diff = kotlin.math.abs(currentLen - avgLen).toDouble() / maxOf(currentLen, avgLen)
                    (25 * (1.0 - diff.coerceIn(0.0, 1.0))).toLong()
                }

                val groupScore = (kotlin.math.log10(a.count.toDouble() + 1) * 20).toLong().coerceAtMost(60)
                val ageDays = (now - a.lastUsedMillis) / 86_400_000L
                val recencyScore = (50 * (1.0 - (ageDays / 30.0).coerceIn(0.0, 1.0))).toLong()

                val total = mentionScore + overlapScore + lengthScore + groupScore + recencyScore
                HashtagSuggestion(
                    tag = a.display, noteCount = a.count, score = total.toInt(),
                    scoreMentions = mentionScore.toInt(),
                    scoreOverlap = overlapScore.toInt(),
                    scoreLength = lengthScore.toInt(),
                    scoreGroup = groupScore.toInt(),
                    scoreRecency = recencyScore.toInt(),
                )
            }
            .sortedByDescending { it.score }
            .let { sorted ->
                if (alwaysInclude.isEmpty()) return@let sorted.take(limit)
                val pinned = sorted.filter { it.tag.lowercase() in alwaysInclude }
                val pinnedKeys = pinned.map { it.tag.lowercase() }.toHashSet()
                pinned + sorted.filter { it.tag.lowercase() !in pinnedKeys }.take(limit)
            }
    }

    /** Split text into lowercase word tokens (≥3 chars) for similarity/mention analysis. */
    private fun wordsOf(text: String): List<String> =
        text.lowercase().split(WORD_SPLIT_REGEX).filter { it.length >= 3 }

    fun closeHashtagPicker() {
        _ui.update { it.copy(hashtagPickerOpen = false, hashtagSuggestions = emptyList()) }
    }

    /**
     * Append [tag] as `#tag ` at the end of the note body. Tags go to the bottom rather than
     * at the cursor because tapping a picker chip pulls focus off the editor, leaving a stale
     * (often position-0) caret — inserting there dropped the tag at the top of the note.
     * Consecutive tags stay grouped on one line; otherwise the tag starts a fresh line.
     */
    fun insertHashtag(tag: String) {
        val cur = _ui.value.editingBody
        val trimmed = cur.text.trimEnd()
        val newText = when {
            trimmed.isEmpty() -> "#$tag "
            trimmed.substringAfterLast('\n').trimStart().startsWith("#") -> "$trimmed #$tag "
            else -> "$trimmed\n\n#$tag "
        }
        val next = androidx.compose.ui.text.input.TextFieldValue(
            newText, androidx.compose.ui.text.TextRange(newText.length)
        )
        history.record(EditorSnapshot(_ui.value.editingTitle, next))
        val tagLower = tag.lowercase()
        val newSuggestions = if (_ui.value.hashtagSuggestions.any { it.tag.lowercase() == tagLower }) {
            _ui.value.hashtagSuggestions
        } else {
            _ui.value.hashtagSuggestions + HashtagSuggestion(tag = tag, noteCount = 1, score = 0)
        }
        _ui.update { it.copy(
            editingBody = next,
            canUndo = history.canUndo, canRedo = history.canRedo,
            hashtagSuggestions = newSuggestions,
        ) }
        scheduleSave()
    }

    fun insertImage(uri: android.net.Uri) {
        val parent = _ui.value.editingParent.takeIf { it.isNotEmpty() } ?: return
        viewModelScope.launch {
            val filename = repo.copyImageToAttachments(uri, parent) ?: return@launch
            val cur = _ui.value.editingBody
            val cursor = cur.selection.start.coerceIn(0, cur.text.length)
            val snippet = "\n![](attachments/$filename)\n"
            val newText = cur.text.substring(0, cursor) + snippet + cur.text.substring(cursor)
            val newCursor = cursor + snippet.length
            val next = TextFieldValue(newText, TextRange(newCursor))
            history.record(EditorSnapshot(_ui.value.editingTitle, next))
            _ui.update { it.copy(editingBody = next, canUndo = history.canUndo, canRedo = history.canRedo) }
            scheduleSave()
        }
    }

    /**
     * Toggle a hashtag in the note body without closing the picker.
     * If the tag is currently in the body it is removed; otherwise it is appended.
     */
    fun toggleHashtag(tag: String) {
        val cur = _ui.value.editingBody
        val tagLower = tag.lowercase()
        val inNote = HASHTAG_REGEX.findAll(cur.text)
            .any { it.groupValues[1].lowercase() == tagLower }

        val newText: String
        if (inNote) {
            newText = Regex(""" ?#${Regex.escape(tagLower)}(?![a-zA-Z0-9_\-/])""", RegexOption.IGNORE_CASE)
                .replace(cur.text, "")
                .replace(Regex("(?m)^[ \t]+(#[a-zA-Z])"), "$1")
                .replace(Regex("(?m)^[ \t]+$"), "")
                .replace(Regex("\n{3,}"), "\n\n")
                .trimEnd()
        } else {
            val trimmed = cur.text.trimEnd()
            newText = when {
                trimmed.isEmpty() -> "#$tag "
                trimmed.substringAfterLast('\n').trimStart().startsWith("#") -> "$trimmed #$tag "
                else -> "$trimmed\n\n#$tag "
            }
        }

        val next = androidx.compose.ui.text.input.TextFieldValue(
            newText, androidx.compose.ui.text.TextRange(newText.length)
        )
        history.record(EditorSnapshot(_ui.value.editingTitle, next))
        _ui.update { it.copy(editingBody = next, canUndo = history.canUndo, canRedo = history.canRedo) }
        scheduleSave()
    }

    fun openNewFolderDialog() { _ui.update { it.copy(showNewFolderDialog = true) } }
    fun cancelNewFolder() { _ui.update { it.copy(showNewFolderDialog = false) } }
    fun createFolder(name: String) {
        viewModelScope.launch {
            val createdUri = repo.createFolderReturningUri(name)
            _ui.update { it.copy(showNewFolderDialog = false) }
            if (createdUri == null) {
                CrashReporter.report(app, "createFolder",
                    IllegalStateException("createFolder('$name') returned null — folder exists or createDirectory failed"))
            } else {
                optimisticPaths.add(createdUri)
                // Same SAF cache problem as new notes: createDirectory often isn't
                // reflected in the parent's listFiles() until the app restarts.
                // Splice the folder into the in-memory tree so it shows up now;
                // refreshTree below reconciles when the cache catches up.
                val safe = com.marsglorious.hashnote.data.sanitizeFileName(name, fallback = "Folder")
                val rootPath = runCatching { repo.fs.getFolderPath() }.getOrNull()
                if (rootPath != null) {
                    _ui.update { s ->
                        val newFolder = FolderInfo(
                            path = createdUri, parent = rootPath, name = safe, depth = 0,
                        )
                        val merged = s.tree.folders.filter { it.path != createdUri } + newFolder
                        s.copy(tree = s.tree.copy(folders = merged))
                    }
                }
            }
            refreshTree()
        }
    }

    companion object {
        internal val HASHTAG_REGEX = Regex("""(?<![a-zA-Z0-9_])#([a-zA-Z][a-zA-Z0-9_\-/]*)""")
        private val UNTITLED_REGEX = Regex("""^Untitled( \d+)?$""")
        private val WORD_SPLIT_REGEX = Regex("[^a-z0-9_/-]+")

        const val PREF_SORT_MODE = "ui_sort_mode"
        const val PREF_LIST_MODE = "ui_list_mode"
        const val PREF_EXPANDED = "ui_expanded_folders"
        const val PREF_PINNED = "ui_pinned_paths"
        const val PREF_SHOW_LOCATION = "ui_show_file_location"
        const val PREF_HASHTAG_SCORE_DETAILS = "ui_hashtag_score_details"
        const val PREF_RESERVED_TAGS = "ui_reserved_length_tags"
        // Bump when the classification changes so the startup pass re-tags every note.
        const val PREF_RESERVED_TAGS_VERSION = "reserved_length_tags_version"
        /** The notes folder that has been indexed at least once (see indexOnlySession). */
        const val PREF_INDEXED_FOLDER = "indexed_notes_folder"
        const val RESERVED_TAGS_VERSION = "1"

        /**
         * Lightweight suffix-stripping stemmer. Not a full Porter stemmer — just the most
         * common English derivational and inflectional suffixes that matter for note topics.
         * Applied consistently to both note words and the tag vocab so morphological variants
         * (work / working / worked / workers) all map to the same root for comparison.
         */
        internal fun stem(word: String): String {
            if (word.length < 5) return word
            return when {
                word.endsWith("izations") && word.length > 10 -> word.dropLast(8)
                word.endsWith("isations") && word.length > 10 -> word.dropLast(8)
                word.endsWith("ization")  && word.length >  9 -> word.dropLast(7)
                word.endsWith("isation")  && word.length >  9 -> word.dropLast(7)
                word.endsWith("nesses")   && word.length >  8 -> word.dropLast(6)
                word.endsWith("ations")   && word.length >  8 -> word.dropLast(6)
                word.endsWith("ments")    && word.length >  7 -> word.dropLast(5)
                word.endsWith("ities")    && word.length >  7 -> word.dropLast(5)
                word.endsWith("tions")    && word.length >  7 -> word.dropLast(5)
                word.endsWith("ation")    && word.length >  7 -> word.dropLast(5)
                word.endsWith("ness")     && word.length >  6 -> word.dropLast(4)
                word.endsWith("ment")     && word.length >  6 -> word.dropLast(4)
                word.endsWith("ings")     && word.length >  6 -> word.dropLast(4)
                word.endsWith("ions")     && word.length >  6 -> word.dropLast(4)
                word.endsWith("ity")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ing")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ion")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ize")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ise")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ful")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("ers")      && word.length >  5 -> word.dropLast(3)
                word.endsWith("er")       && word.length >  4 -> word.dropLast(2)
                word.endsWith("ed")       && word.length >  4 -> word.dropLast(2)
                word.endsWith("es")       && word.length >  4 -> word.dropLast(2)
                word.endsWith("ly")       && word.length >  5 -> word.dropLast(2)
                word.endsWith("s")        && word.length >  4 -> word.dropLast(1)
                else -> word
            }
        }

        /**
         * Curated synonym clusters for common note-taking topics. Entries are unstemmed;
         * [SYNONYM_INDEX] stems them at build time so lookups work on stemmed words.
         */
        private val SYNONYM_GROUPS: List<Set<String>> = listOf(
            // Communication
            setOf("email", "mail", "inbox", "message", "correspondence"),
            setOf("meeting", "call", "sync", "standup", "conference", "discussion", "session", "huddle"),
            setOf("chat", "message", "conversation", "talk", "discuss"),
            setOf("present", "presentation", "demo", "talk", "speech", "lecture"),
            setOf("report", "summary", "update", "status", "progress"),
            setOf("publish", "share", "post", "distribute", "release", "broadcast"),
            // Work / career
            setOf("work", "job", "career", "employment", "profession", "occupation"),
            setOf("task", "todo", "action", "assignment", "chore", "errand"),
            setOf("project", "initiative", "program", "effort", "campaign"),
            setOf("goal", "objective", "target", "aim", "milestone", "outcome", "purpose"),
            setOf("deadline", "due", "timeline", "schedule"),
            setOf("plan", "strategy", "roadmap", "outline", "agenda", "blueprint"),
            setOf("team", "group", "squad", "crew", "colleagues", "staff"),
            setOf("manager", "boss", "lead", "leadership", "supervisor"),
            setOf("client", "customer", "stakeholder", "partner", "account"),
            setOf("feedback", "review", "evaluation", "assessment", "appraisal"),
            setOf("hire", "recruit", "interview", "candidate", "onboard"),
            setOf("salary", "compensation", "pay", "wage", "income", "earnings"),
            setOf("budget", "cost", "expense", "investment", "resource", "funding"),
            setOf("process", "workflow", "procedure", "method", "approach"),
            setOf("decision", "choice", "option", "alternative", "consideration"),
            setOf("problem", "issue", "challenge", "obstacle", "difficulty", "blocker"),
            setOf("solution", "fix", "resolve", "answer", "workaround", "remedy"),
            setOf("idea", "thought", "concept", "notion", "insight", "inspiration", "brainstorm"),
            setOf("note", "memo", "reminder", "annotation", "remark", "observation"),
            setOf("document", "file", "record", "archive", "artifact"),
            setOf("research", "study", "investigate", "explore", "analyze", "examine"),
            setOf("learn", "understand", "master", "acquire", "grasp"),
            setOf("change", "update", "modify", "revise", "improve", "enhance", "refine"),
            // Technology / software
            setOf("code", "coding", "programming", "develop", "software", "implementation"),
            setOf("bug", "defect", "error", "issue", "glitch", "crash", "fault"),
            setOf("feature", "functionality", "capability", "requirement"),
            setOf("test", "testing", "verify", "validate", "check", "spec"),
            setOf("deploy", "deployment", "release", "launch", "publish", "ship"),
            setOf("refactor", "cleanup", "restructure", "improve", "optimize"),
            setOf("design", "architecture", "structure", "pattern", "system"),
            setOf("performance", "speed", "latency", "efficiency", "optimize"),
            setOf("security", "authentication", "authorization", "permission", "access"),
            setOf("data", "database", "storage", "persist", "record"),
            setOf("api", "endpoint", "interface", "service", "integration"),
            setOf("sprint", "iteration", "agile", "scrum", "cycle"),
            setOf("ticket", "task", "card", "story"),
            setOf("monitor", "log", "trace", "observe", "track", "metric"),
            setOf("config", "configuration", "setup", "settings", "preference"),
            setOf("documentation", "docs", "readme", "guide", "manual", "wiki"),
            setOf("library", "dependency", "package", "module", "framework"),
            setOf("mobile", "android", "ios", "phone"),
            setOf("web", "website", "frontend", "browser", "page"),
            setOf("server", "backend", "cloud", "infrastructure", "host"),
            setOf("notification", "alert", "reminder", "event", "trigger"),
            setOf("container", "docker", "kubernetes", "image"),
            setOf("pipeline", "workflow", "automation", "process", "job"),
            // Health / fitness
            setOf("health", "wellness", "wellbeing", "medical", "fitness"),
            setOf("exercise", "workout", "training", "sport", "activity", "gym"),
            setOf("food", "meal", "eat", "diet", "nutrition", "cooking", "recipe"),
            setOf("sleep", "rest", "recovery", "relax", "recharge", "nap"),
            setOf("mental", "mind", "emotion", "feeling", "mood"),
            setOf("stress", "anxiety", "worry", "overwhelm", "burnout"),
            setOf("meditation", "mindfulness", "focus", "calm", "breathe"),
            // Personal / life
            setOf("family", "parent", "child", "home", "household"),
            setOf("friend", "social", "relationship", "connection", "community"),
            setOf("travel", "trip", "vacation", "holiday", "journey", "adventure"),
            setOf("money", "finance", "financial", "budget", "saving", "investment"),
            setOf("shopping", "buy", "purchase", "order", "acquire"),
            setOf("home", "house", "apartment", "room", "space"),
            setOf("hobby", "interest", "passion", "activity", "leisure"),
            setOf("habit", "routine", "practice", "ritual", "discipline"),
            setOf("journal", "diary", "reflection", "personal"),
            setOf("gratitude", "appreciate", "thankful", "positive"),
            setOf("motivation", "inspiration", "energy", "drive", "enthusiasm"),
            setOf("event", "occasion", "celebration", "gathering"),
            // Learning / education
            setOf("study", "learn", "research", "explore", "investigate"),
            setOf("read", "reading", "book", "article", "paper", "publication"),
            setOf("course", "class", "lesson", "tutorial", "training", "workshop"),
            setOf("skill", "ability", "competency", "expertise", "knowledge"),
            setOf("summary", "review", "highlight", "takeaway"),
            // Creative
            setOf("write", "writing", "draft", "compose", "author", "create"),
            setOf("design", "create", "build", "craft", "make"),
            setOf("music", "song", "melody", "sound", "audio", "listen"),
            setOf("art", "visual", "image", "graphic", "illustration"),
            setOf("story", "narrative", "content", "creative"),
            setOf("video", "film", "movie", "clip", "watch"),
            setOf("photo", "image", "picture", "photograph", "shot"),
            // Admin / misc
            setOf("organize", "sort", "categorize", "structure", "arrange", "manage"),
            setOf("search", "find", "look", "discover", "locate"),
            setOf("link", "reference", "resource", "connection"),
            setOf("delete", "remove", "clear", "clean", "archive"),
            setOf("backup", "save", "preserve", "protect", "store"),
        )

        // Reverse index: stemmedWord → set of stemmed synonyms. Built once on first use.
        private val SYNONYM_INDEX: Map<String, Set<String>> by lazy {
            val stemmedGroups = SYNONYM_GROUPS.map { g -> g.map { stem(it) }.toSet() }
            val map = HashMap<String, HashSet<String>>()
            for (group in stemmedGroups) {
                for (word in group) {
                    map.getOrPut(word) { HashSet() }.addAll(group - word)
                }
            }
            map
        }

        internal fun synonymStemsOf(stemmedWord: String): Set<String> =
            SYNONYM_INDEX[stemmedWord] ?: emptySet()

        // Build pattern from char values to avoid source-encoding issues.
        private val QUOTE_AUTHOR_REGEX: Regex by lazy {
            val lq = 0x201c.toChar()
            val rq = 0x201d.toChar()
            val en = 0x2013.toChar()
            val em = 0x2014.toChar()
            val lo = 0x00c0.toChar()
            val hi = 0x024f.toChar()
            val q  = 0x0022.toChar()
            val bs = 0x005c.toChar()
            val p  = StringBuilder()
            p.append('[').append(q).append(lq).append(']')
            p.append('(').append('[').append('^').append(q).append(lq).append(rq).append(']').append("{2,}?)")
            p.append('[').append(q).append(rq).append(']')
            p.append('[').append(' ').append(bs).append('t').append(']').append('*')
            p.append(bs).append('n').append('?')
            p.append('[').append(' ').append(bs).append('t').append(']').append('*')
            p.append('[').append('-').append(en).append(em).append(']')
            p.append('[').append(' ').append(bs).append('t').append(']').append('*')
            val nameChars = "[A-Z][a-zA-Z" + lo + '-' + hi + "'.,"
            val nw = nameChars + bs + "-]*"
            p.append("($nw(?:[ " + bs + "t]+$nw){0,4})")
            Regex(p.toString())
        }

        /**
         * Scan [body] for quoted text attributed to an author (`”...” - Name`) and return
         * the hashtags to suggest: one CamelCase author tag plus `#quote`.
         * Returns an empty list when no attributions are found.
         */
        fun detectQuoteTags(body: String): List<String> {
            val authors = QUOTE_AUTHOR_REGEX.findAll(body)
                .mapNotNull { m ->
                    val name = m.groupValues[2].trim()
                    if (name.length < 2) null else name
                }
                .distinct()
                .toList()
            if (authors.isEmpty()) return emptyList()
            val authorTags = authors.map { name ->
                name.split(Regex("\\s+"))
                    .joinToString("") { word -> word.filter { it.isLetter() || it.isDigit() } }
            }.filter { it.isNotBlank() }
            return (authorTags + "quote").distinct()
        }

        fun factory(app: App) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AppViewModel(app, app.repository) as T
        }
    }
}
