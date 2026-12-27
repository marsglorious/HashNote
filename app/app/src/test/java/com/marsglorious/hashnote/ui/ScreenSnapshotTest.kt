package com.marsglorious.hashnote.ui

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.android.resources.ScreenOrientation
import com.marsglorious.hashnote.App
import com.marsglorious.hashnote.data.FolderInfo
import com.marsglorious.hashnote.data.Note
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.TreeSnapshot
import com.marsglorious.hashnote.ui.editor.EditorScreen
import com.marsglorious.hashnote.ui.editor.RenderView
import com.marsglorious.hashnote.ui.list.ConfirmDialogContent
import com.marsglorious.hashnote.ui.list.FolderPickerDialog
import com.marsglorious.hashnote.ui.list.NewFolderDialog
import com.marsglorious.hashnote.ui.list.NoteListScreen
import com.marsglorious.hashnote.ui.list.SettingsScreen
import com.marsglorious.hashnote.ui.list.TrashScreen
import com.marsglorious.hashnote.ui.theme.HashNoteTheme
import com.marsglorious.hashnote.ui.theme.MdColors
import com.marsglorious.hashnote.viewmodel.AppViewModel
import com.marsglorious.hashnote.viewmodel.EditorMode
import com.marsglorious.hashnote.viewmodel.HashtagSuggestion
import com.marsglorious.hashnote.viewmodel.ListViewMode
import com.marsglorious.hashnote.viewmodel.Screen
import com.marsglorious.hashnote.viewmodel.UiState
import com.marsglorious.hashnote.update.UpdateInfo
import org.junit.Rule
import org.junit.Test

/**
 * Paparazzi snapshots of every full screen, dialog, banner and toolbar in its meaningful states.
 * Screens take a [UiState]; the view model passed in is only used for callbacks, so each
 * snapshot shows exactly the state built here.
 *
 *   ./gradlew recordPaparazziDebug   (rewrites goldens under src/test/snapshots)
 *   ./gradlew verifyPaparazziDebug
 */
class ScreenSnapshotTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        renderingMode = SessionParams.RenderingMode.NORMAL,
        showSystemUi = false,
        maxPercentDifference = 0.1,
    )

    // ── data ─────────────────────────────────────────────────────────────────

    private val root = "/storage/emulated/0/Notes"
    private val day = 86_400_000L
    private val t0 = 1_766_000_000_000L   // Dec 2025

    private fun note(title: String, preview: String, parent: String = root, ageDays: Int = 0,
                     tags: List<String> = emptyList(), label: String? = null) =
        Note("$parent/$title.md", parent, title, preview, t0 - ageDays * day, t0 - ageDays * day, tags, label)

    private val work = FolderInfo("$root/Work", root, "Work", 0)
    private val recipes = FolderInfo("$root/Recipes", root, "Recipes", 0)

    private val normalNotes = listOf(
        note("Shopping", "Oat milk, eggs, sourdough, coffee beans", tags = listOf("groceries", "sentence", "short")),
        note("Week plan", "Monday market. Tuesday bread. Wednesday call the plumber about the leak.", ageDays = 1, tags = listOf("plan", "good")),
        note("Quote", "\"Stay hungry, stay foolish\" - Steve Jobs", ageDays = 2, tags = listOf("SteveJobs"), label = "google-keep"),
        note("Untitled", "", ageDays = 3),
        note("Standup", "Ship the release, fix search ordering", parent = work.path, ageDays = 1, tags = listOf("work")),
        note("Budget", "Q3 numbers and forecast", parent = work.path, ageDays = 4),
        note("Bread", "500 g flour, 350 g water, 10 g salt", parent = recipes.path, ageDays = 6),
    )

    private val manyNotes = (0 until 80).map { i ->
        note("Note $i", "Line $i about the meeting, the garden and the invoice to send on Friday.", ageDays = i,
            tags = if (i % 4 == 0) listOf("meeting") else emptyList())
    }

    private val longTitle = "This is a very long note title that keeps going well past the width of the screen to see how it wraps or truncates"
    private val longNotes = listOf(
        note(longTitle, "Short preview"),
        note("Lang", "Ein sehr langer Vorschautext mit Umlauten äöü und Emoji 🍕🎂🚀 und Japanisch 日本語のテキストが続きます。 ".repeat(4), ageDays = 1,
            tags = listOf("verylonghashtagthatdoesnotstop", "another_long_tag", "third", "fourth", "fifth")),
        note("日本語のタイトル", "中文预览文本也在这里。", ageDays = 2),
        note("🎉 Party ideas 🎈", "Cake, balloons", ageDays = 3, tags = listOf("party")),
    )

    private fun listState(
        notes: List<Note> = normalNotes,
        folders: List<FolderInfo> = listOf(work, recipes),
        expanded: Set<String> = setOf(work.path),
        visible: List<Note>? = null,
        query: String = "",
        highlights: Map<String, Pair<List<Int>, List<Int>>> = emptyMap(),
        mode: ListViewMode = ListViewMode.LIST,
    ): UiState {
        val vis = visible ?: notes.filter { it.parent == root || it.parent in expanded }
        return UiState(
            screen = Screen.LIST, listMode = mode, hasFolder = true, folderKnown = true,
            initialLoadComplete = true, query = query, searchedQuery = query,
            tree = TreeSnapshot(notes, folders), expandedFolders = expanded,
            visibleNotes = vis, searchHighlights = highlights,
        )
    }

    private fun editorState(title: String, body: String, mode: EditorMode = EditorMode.EDIT, extra: (UiState) -> UiState = { it }) =
        extra(UiState(
            screen = Screen.EDITOR, editorMode = mode, hasFolder = true, folderKnown = true, initialLoadComplete = true,
            tree = TreeSnapshot(normalNotes, listOf(work, recipes)),
            editingPath = "$root/$title.md", editingParent = root,
            editingTitle = TextFieldValue(title, TextRange(title.length)),
            editingBody = TextFieldValue(body, TextRange(0)),
            canUndo = true,
        ))

    private val shoppingBody = """
        Shopping for the weekend

        - Oat milk
        - Eggs
        - **Sourdough** from the *bakery*
        - ~~Coffee~~ already have some

        1. Market first
        2. Then [[Bakery]]

        `code snippet` and <u>underlined</u> text.

        #groceries #weekend
    """.trimIndent()

    // ── host ─────────────────────────────────────────────────────────────────

    private val vm by lazy {
        AppViewModel(object : App() {}, NoteRepository(paparazzi.context, null),
            storagePermissionOverride = { true }, checkUpdatesOnStart = false)
    }

    @Composable
    private fun Host(dynamicColor: Boolean = false, content: @Composable () -> Unit) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val registry = remember {
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {}
                }
            }
        }
        val back = remember {
            object : OnBackPressedDispatcherOwner {
                override val onBackPressedDispatcher = OnBackPressedDispatcher()
                override val lifecycle: Lifecycle = lifecycle
            }
        }
        CompositionLocalProvider(
            LocalActivityResultRegistryOwner provides registry,
            LocalOnBackPressedDispatcherOwner provides back,
        ) {
            HashNoteTheme(dynamicColor = dynamicColor) {
                Box(Modifier.fillMaxSize().background(MdColors.Background)) { content() }
            }
        }
    }

    private fun shot(name: String? = null, dynamicColor: Boolean = false, content: @Composable () -> Unit) =
        paparazzi.snapshot(name) { Host(dynamicColor) { content() } }

    private fun withConfig(config: DeviceConfig, block: () -> Unit) {
        paparazzi.unsafeUpdateConfig(deviceConfig = config)
        block()
    }

    private val bigFont = DeviceConfig.PIXEL_5.copy(fontScale = 1.6f)
    private val landscape = DeviceConfig.PIXEL_5.copy(
        orientation = ScreenOrientation.LANDSCAPE,
        screenWidth = DeviceConfig.PIXEL_5.screenHeight, screenHeight = DeviceConfig.PIXEL_5.screenWidth,
    )
    private val smallPhone = DeviceConfig.NEXUS_5

    // ── list: startup states ─────────────────────────────────────────────────

    @Test fun list_beforeFolderKnown_isBlank() = shot { NoteListScreen(UiState(), vm) }
    @Test fun list_pickFolder() = shot { NoteListScreen(UiState(folderKnown = true, hasFolder = false), vm) }
    @Test fun list_permissionNeeded() = shot { NoteListScreen(UiState(folderKnown = true, hasFolder = true, needsManagePermission = true), vm) }
    @Test fun list_loading() = shot { NoteListScreen(UiState(folderKnown = true, hasFolder = true, isRefreshing = true), vm) }
    @Test fun list_empty() = shot { NoteListScreen(listState(notes = emptyList(), folders = emptyList()), vm) }
    @Test fun list_emptyFolderOnly() = shot { NoteListScreen(listState(notes = emptyList(), folders = listOf(work)), vm) }

    // ── list: content ────────────────────────────────────────────────────────

    @Test fun list_normal() = shot { NoteListScreen(listState(), vm) }
    @Test fun list_normal_dynamicColor() = shot(dynamicColor = true) { NoteListScreen(listState(), vm) }
    @Test fun list_lotsOfNotes() = shot { NoteListScreen(listState(notes = manyNotes, folders = emptyList()), vm) }
    @Test fun list_longTitlesAndText() = shot { NoteListScreen(listState(notes = longNotes, folders = emptyList()), vm) }
    @Test fun list_pinned() = shot {
        val s = listState()
        NoteListScreen(s.copy(pinned = setOf(normalNotes[2].path)), vm)
    }
    @Test fun list_selectionMode() = shot {
        NoteListScreen(listState().copy(selectedPaths = setOf(normalNotes[0].path, normalNotes[1].path)), vm)
    }
    @Test fun list_withUpdateBanner() = shot {
        NoteListScreen(listState().copy(pendingUpdate = UpdateInfo("1.16.0", "https://georealms.net/d/x.apk")), vm)
    }
    @Test fun list_updateDownloading() = shot {
        NoteListScreen(listState().copy(pendingUpdate = UpdateInfo("1.16.0", "https://georealms.net/d/x.apk"), isDownloadingUpdate = true), vm)
    }
    @Test fun list_hideFileLocation() = shot { NoteListScreen(listState().copy(showFileLocation = false), vm) }

    // ── list: search ─────────────────────────────────────────────────────────

    @Test fun search_withResults() = shot {
        val hits = listOf(normalNotes[0], normalNotes[1])
        NoteListScreen(listState(query = "milk", visible = hits,
            highlights = mapOf(hits[0].path to (emptyList<Int>() to listOf(4, 5, 6, 7)))), vm)
    }
    @Test fun search_noResults() = shot { NoteListScreen(listState(query = "zebra", visible = emptyList()), vm) }
    @Test fun search_resultsInsideCollapsedFolder() = shot {
        val hit = normalNotes[4]
        NoteListScreen(listState(query = "release", expanded = emptySet(), visible = listOf(hit)), vm)
    }

    // ── collage ──────────────────────────────────────────────────────────────

    @Test fun collage_normal() = shot { NoteListScreen(listState(mode = ListViewMode.COLLAGE), vm) }
    @Test fun collage_lotsOfNotes() = shot { NoteListScreen(listState(notes = manyNotes, folders = emptyList(), mode = ListViewMode.COLLAGE), vm) }
    @Test fun collage_longText() = shot { NoteListScreen(listState(notes = longNotes, folders = emptyList(), mode = ListViewMode.COLLAGE), vm) }

    // ── editor ───────────────────────────────────────────────────────────────

    @Test fun editor_edit() = shot { EditorScreen(editorState("Shopping", shoppingBody), vm) {} }
    @Test fun editor_newUntitled_showsTitleHint() = shot { EditorScreen(editorState("", ""), vm) {} }
    @Test fun editor_longText() = shot {
        EditorScreen(editorState(longTitle, (1..60).joinToString("\n") { "Line $it of a very long note body that wraps around the screen edge." }), vm) {}
    }
    @Test fun editor_hashtagPickerOpen() = shot {
        EditorScreen(editorState("Shopping", shoppingBody) {
            it.copy(hashtagPickerOpen = true, hashtagSuggestions = listOf(
                HashtagSuggestion("groceries", 4, 900), HashtagSuggestion("weekend", 2, 400),
                HashtagSuggestion("bakery", 1, 120), HashtagSuggestion("plan", 6, 60)))
        }, vm) {}
    }
    @Test fun editor_hashtagPickerWithScoreDetails() = shot {
        EditorScreen(editorState("Shopping", shoppingBody) {
            it.copy(hashtagPickerOpen = true, showHashtagScoreDetails = true, hashtagSuggestions = listOf(
                HashtagSuggestion("groceries", 4, 900, 600, 200, 20, 40, 40)))
        }, vm) {}
    }
    @Test fun reader_view() = shot { EditorScreen(editorState("Shopping", shoppingBody, EditorMode.RENDER), vm) {} }
    @Test fun reader_withHashtagContext() = shot {
        EditorScreen(editorState("Shopping", shoppingBody, EditorMode.RENDER) { it.copy(readerContext = "groceries") }, vm) {}
    }
    @Test fun reader_tableWikiLinkAndMissingImage() = shot {
        RenderView(
            title = "Market",
            body = "See [[Bakery]] and #weekend.\n\n| Item | Qty |\n| --- | --- |\n| Milk | 2 |\n| Very long item name that wraps | 12 |\n\n![loaf](attachments/loaf.png)",
            noteParentPath = "",
        )
    }

    // ── trash ────────────────────────────────────────────────────────────────

    private val trashState = UiState(screen = Screen.TRASH, folderKnown = true, hasFolder = true,
        trashNotes = listOf(note("Old list", "", parent = "$root/Trash", ageDays = 3), note(longTitle, "", parent = "$root/Trash", ageDays = 9)))

    @Test fun trash_empty() = shot { TrashScreen(UiState(screen = Screen.TRASH), vm) }
    @Test fun trash_withNotes() = shot { TrashScreen(trashState, vm) }
    @Test fun trash_viewer() = shot {
        TrashScreen(trashState.copy(trashViewerNote = trashState.trashNotes[0], trashViewerBody = "Milk\nEggs\n\n#groceries"), vm)
    }

    // ── dialogs (content rendered in place: Paparazzi does not draw dialog windows) ──

    @Test fun dialog_confirmDeleteForever() = shot {
        ConfirmDialogContent("Delete forever?", "\"Old list\" will be permanently deleted. This can't be undone.", "Delete", {}, {})
    }
    @Test fun dialog_confirmEmptyTrash() = shot {
        ConfirmDialogContent("Empty trash?", "All 2 notes in the trash will be permanently deleted. This can't be undone.", "Empty trash", {}, {})
    }
    @Test fun dialog_folderPicker() = shot {
        FolderPickerDialog(title = "Move to…", folders = listOf(work, recipes, FolderInfo("$root/Work/2026", work.path, "2026", 1)),
            rootUri = root, onDismiss = {}, onPick = {})
    }
    @Test fun dialog_newFolder() = shot { NewFolderDialog(onDismiss = {}, onConfirm = {}) }

    // ── settings / banners ───────────────────────────────────────────────────

    @Test fun settings() = shot { SettingsScreen(vm, gitHashOverride = "0000000") }
    @Test fun crashBanner() = shot {
        Column {
            CrashBanner(report = "---- HashNote soft @ 2026-12-26 13:54:42 ----\nwhere: closeEditor.save\njava.lang.IllegalStateException: write returned false bodyLen=42\n\tat com.marsglorious.hashnote.viewmodel.AppViewModel\$closeEditor\$1.invokeSuspend(AppViewModel.kt:1286)", onDismiss = {})
            NoteListScreen(listState(), vm)
        }
    }

    // ── large font / small phone / landscape ─────────────────────────────────

    @Test fun largeFont_list() = withConfig(bigFont) { shot { NoteListScreen(listState(), vm) } }
    @Test fun largeFont_editor() = withConfig(bigFont) { shot { EditorScreen(editorState("Shopping", shoppingBody), vm) {} } }
    @Test fun largeFont_reader() = withConfig(bigFont) { shot { EditorScreen(editorState("Shopping", shoppingBody, EditorMode.RENDER), vm) {} } }
    @Test fun largeFont_settings() = withConfig(bigFont) { shot { SettingsScreen(vm, gitHashOverride = "0000000") } }
    @Test fun largeFont_collage() = withConfig(bigFont) { shot { NoteListScreen(listState(mode = ListViewMode.COLLAGE), vm) } }
    @Test fun smallPhone_list() = withConfig(smallPhone) { shot { NoteListScreen(listState(notes = longNotes, folders = emptyList()), vm) } }
    @Test fun smallPhone_editor() = withConfig(smallPhone) { shot { EditorScreen(editorState("Shopping", shoppingBody), vm) {} } }
    @Test fun landscape_list() = withConfig(landscape) { shot { NoteListScreen(listState(), vm) } }
    @Test fun landscape_editor() = withConfig(landscape) { shot { EditorScreen(editorState("Shopping", shoppingBody), vm) {} } }
}
