package com.marsglorious.hashnote.real

import com.marsglorious.hashnote.data.NoteRating
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.TreeSnapshot
import kotlinx.coroutines.CompletableDeferred
import com.marsglorious.hashnote.viewmodel.EditorMode
import com.marsglorious.hashnote.viewmodel.Screen
import com.marsglorious.hashnote.viewmodel.SortMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Saving, closing, reopening, renaming and moving notes — real files, real index, real view model. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavingTest : RealStackTest() {

    // ── save / close / reopen ────────────────────────────────────────────────

    @Test fun typeCloseReopen_bodyIsOnDiskAndShownAgain() = test {
        put("Shopping.md", "Milk", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Shopping.md")
        typeBody(vm, "\nEggs")
        close(vm)
        assertTrue("typed text must be on disk", file("Shopping.md").readText().startsWith("Milk\nEggs"))
        open(vm, "Shopping.md")
        assertTrue(vm.uiState.value.editingBody.text.startsWith("Milk\nEggs"))
        assertNoCrashReport()
    }

    @Test fun reopenAfterRestart_showsSavedText() = test {
        put("Plan.md", "Day one", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Plan.md"); typeBody(vm, " and day two"); close(vm)
        kill(vm)
        restartStack()
        val vm2 = newVm(); startApp(vm2)
        open(vm2, "Plan.md")
        assertTrue(vm2.uiState.value.editingBody.text.startsWith("Day one and day two"))
    }

    @Test fun autosave_writesAfterHalfSecondPause_withoutClosing() = test {
        put("A.md", "start", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        typeBody(vm, " more")
        advanceTimeBy(400); runCurrent()
        assertEquals("not saved before the 500 ms pause", "start", file("A.md").readText())
        advanceTimeBy(200); advanceUntilIdle()
        assertEquals("autosaved body is exactly what was typed", "start more", file("A.md").readText())
        assertEquals(Screen.EDITOR, vm.uiState.value.screen)
    }

    @Test fun autosave_quickTypingIsOneWrite() = test {
        put("A.md", "x", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        fs.resetCounts()
        typeBody(vm, "quick brown fox jumps", gapMs = 60)   // 21 keystrokes, 60 ms apart
        advanceTimeBy(600); advanceUntilIdle()
        assertEquals("fast typing must coalesce into one autosave", 1, fs.writes.get())
        assertEquals("xquick brown fox jumps", file("A.md").readText())
    }

    @Test fun quickEditThenImmediateClose_isSaved() = test {
        put("A.md", "one", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        setBody(vm, "one two")
        close(vm)   // closes before the autosave would fire
        assertTrue(file("A.md").readText().startsWith("one two"))
    }

    @Test fun manualSaveNow_writesImmediately() = test {
        put("A.md", "one", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        setBody(vm, "one two")
        vm.saveNow(); advanceTimeBy(1); runCurrent(); advanceUntilIdle()
        assertEquals("one two", file("A.md").readText())
        assertFalse(vm.uiState.value.isSaving)
    }

    @Test fun openAndCloseWithoutEdits_neverTouchesTheFile() = test {
        val f = put("Keep.md", "untouched body", OLD)
        val vm = newVm(); load(vm)
        fs.resetCounts()
        open(vm, "Keep.md")
        close(vm)
        open(vm, "Keep.md")
        vm.toggleEditorMode(); runCurrent()     // reader view
        close(vm)
        assertEquals(0, fs.writes.get())
        assertEquals(OLD, f.lastModified())
        assertEquals("untouched body", f.readText())
    }

    @Test fun cursorMoveOnly_doesNotRewriteFile() = test {
        val f = put("Keep.md", "some text here", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Keep.md")
        fs.resetCounts()
        val body = vm.uiState.value.editingBody
        vm.onBodyChange(body.copy(selection = androidx.compose.ui.text.TextRange(5))); runCurrent()
        advanceTimeBy(700); advanceUntilIdle()
        assertEquals("a cursor move is not an edit: no write", 0, fs.writes.get())
        assertEquals("modified time must not change", OLD, f.lastModified())
    }

    @Test fun editThenUndoToOriginal_doesNotChangeModifiedTime() = test {
        val f = put("Keep.md", "original", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Keep.md")
        typeBody(vm, "!", gapMs = 10)
        vm.undo(); runCurrent()
        assertEquals("original", vm.uiState.value.editingBody.text)
        advanceTimeBy(700); advanceUntilIdle()
        close(vm)
        assertEquals("original", f.readText())
        assertEquals("content is unchanged, so the modified time must be too", OLD, f.lastModified())
    }

    // ── switching notes mid-save ─────────────────────────────────────────────

    @Test fun switchNotesBeforeAutosave_eachNoteKeepsItsOwnText() = test {
        put("A.md", "alpha", OLD)
        put("B.md", "beta", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        typeBody(vm, " one", gapMs = 20)           // autosave pending for A
        vm.closeEditor(); runCurrent()
        vm.openNote(vm.note("B.md")); runCurrent()  // open B before anything settles
        typeBody(vm, " two", gapMs = 20)
        advanceTimeBy(1_000); advanceUntilIdle()
        close(vm)
        assertTrue("A has A's edit: ${file("A.md").readText()}", file("A.md").readText().startsWith("alpha one"))
        assertTrue("B has B's edit: ${file("B.md").readText()}", file("B.md").readText().startsWith("beta two"))
        assertFalse("A's text never lands in B", file("B.md").readText().contains("one"))
    }

    @Test fun wikiLinkJumpMidEdit_savesTheNoteBeingLeft() = test {
        put("Home.md", "see [[Target]]", OLD)
        put("Target.md", "target body", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "Home.md")
        typeBody(vm, " now", gapMs = 20)
        vm.openWikiLink("Target"); advanceUntilIdle()
        assertEquals(file("Target.md").absolutePath, vm.uiState.value.editingPath)
        assertTrue(file("Home.md").readText().startsWith("see [[Target]] now"))
        assertEquals("target body", file("Target.md").readText())
    }

    @Test fun readerSwipeAfterEdit_savesLeftNote_andDoesNotWritePreviewIntoNext() = test {
        put("A.md", "alpha body", OLD)
        put("B.md", "beta body that is longer than its preview", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        typeBody(vm, " edited", gapMs = 20)
        vm.toggleEditorMode(); runCurrent()
        assertEquals(EditorMode.RENDER, vm.uiState.value.editorMode)
        val next = vm.peekAdjacentNote(+1) ?: vm.peekAdjacentNote(-1)
        assertNotNull("there is a neighbour to swipe to", next)
        vm.navigateReaderTo(next!!); advanceUntilIdle()
        close(vm)
        assertTrue(file("A.md").readText().startsWith("alpha body edited"))
        assertEquals("beta body that is longer than its preview", file("B.md").readText())
    }

    // ── app killed / backgrounded mid-edit ───────────────────────────────────

    @Test fun killedAfterAutosave_bodySurvives() = test {
        put("A.md", "before", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        typeBody(vm, " after")
        advanceTimeBy(600); advanceUntilIdle()     // user paused; autosave ran
        kill(vm)
        assertEquals("before after", file("A.md").readText())
    }

    @Test fun backgroundedMidEdit_autosaveStillRuns() = test {
        // Backgrounding does not stop the view model; the pending autosave must still land.
        put("A.md", "before", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        typeBody(vm, " typed")
        advanceTimeBy(2_000); advanceUntilIdle()
        assertEquals("before typed", file("A.md").readText())
    }

    @Test fun killedAfterTypingTitle_titleSurvives() = test {
        put("Untitled.md", "", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Untitled.md")
        setTitle(vm, "Holiday plan")
        typeBody(vm, "Pack bags")
        advanceTimeBy(2_000); advanceUntilIdle()   // well past any autosave
        kill(vm)
        assertTrue("body autosaved", file("Untitled.md").exists() || file("Holiday plan.md").exists())
        assertTrue("typed title must survive the app being killed", file("Holiday plan.md").exists())
    }

    // ── rename ───────────────────────────────────────────────────────────────

    @Test fun renameOnClose_movesFileAndIndex() = test {
        put("Old name.md", "zanzibar trip", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Old name.md")
        setTitle(vm, "New name")
        close(vm)
        assertFalse(file("Old name.md").exists())
        assertEquals("zanzibar trip", file("New name.md").readText())
        assertEquals("rename alone must not rewrite the body", OLD, file("New name.md").lastModified())
        val idx = index.all().map { it.path }
        assertEquals(listOf(file("New name.md").absolutePath), idx)
        assertEquals(listOf("New name"), vm.uiState.value.tree.notes.map { it.title })
    }

    @Test fun renameToExistingName_keepsBothNotes() = test {
        put("Shopping.md", "first list", OLD)
        put("Draft.md", "second list", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "Draft.md"); setTitle(vm, "Shopping"); close(vm)
        assertEquals("first list", file("Shopping.md").readText())
        assertEquals("second list", file("Shopping (2).md").readText())
    }

    @Test fun renameCaseOnly_isApplied() = test {
        put("shopping.md", "list", OLD)
        val vm = newVm(); load(vm)
        open(vm, "shopping.md"); setTitle(vm, "Shopping"); close(vm)
        assertTrue(root.list()!!.contains("Shopping.md"))
        assertEquals(listOf("Shopping"), vm.uiState.value.tree.notes.map { it.title })
    }

    @Test fun renameLongNonLatinTitle_isAppliedTruncated() = test {
        put("Untitled.md", "body", OLD)
        val vm = newVm(); load(vm)
        val title = "日本語のとても長いタイトル".repeat(12)   // 156 chars, 3 bytes each
        open(vm, "Untitled.md"); setTitle(vm, title); close(vm)
        val names = root.list()!!.toList()
        assertFalse("the note must no longer be called Untitled: $names", names.contains("Untitled.md"))
        assertTrue("file name starts with the title: $names", names.any { it.startsWith("日本語のとても長いタイトル") })
    }

    @Test fun renameStripsCharactersFilesCannotHold() = test {
        put("Untitled.md", "x", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Untitled.md"); setTitle(vm, "Q1/Q2: plan?"); close(vm)
        assertTrue(root.list()!!.toList().toString(), file("Q1Q2 plan.md").exists())
    }

    // ── new notes ────────────────────────────────────────────────────────────

    @Test fun newNote_typeTitleAndBody_createsNamedFile() = test {
        val vm = newVm(); load(vm)
        vm.newNote(); advanceUntilIdle()
        assertEquals(Screen.EDITOR, vm.uiState.value.screen)
        setTitle(vm, "Ideas")
        typeBody(vm, "Build a boat.")
        close(vm)
        assertTrue(file("Ideas.md").readText().startsWith("Build a boat."))
        assertFalse(file("Untitled.md").exists())
        assertEquals("Ideas", vm.uiState.value.visibleNotes.first().title)
    }

    @Test fun twoNewNotes_getDistinctFiles() = test {
        val vm = newVm(); load(vm)
        vm.newNote(); advanceUntilIdle(); typeBody(vm, "first"); close(vm)
        vm.newNote(); advanceUntilIdle(); typeBody(vm, "second"); close(vm)
        val bodies = root.listFiles()!!.filter { it.isFile }.map { it.readText().substringBefore("\n") }.sorted()
        assertEquals(listOf("first", "second"), bodies)
    }

    // ── trash / restore / move ───────────────────────────────────────────────

    @Test fun deleteToTrash_thenRestore_roundTrips() = test {
        put("Keep.md", "keep me", OLD)
        val vm = newVm(); load(vm)
        val n = vm.note("Keep.md")
        vm.deleteToTrash(n.path); advanceUntilIdle()
        assertFalse(file("Keep.md").exists())
        assertEquals("keep me", file("Trash/Keep.md").readText())
        assertTrue(vm.uiState.value.visibleNotes.isEmpty())
        assertEquals(listOf("Keep"), vm.uiState.value.trashNotes.map { it.title })
        vm.restoreFromTrash(file("Trash/Keep.md").absolutePath); advanceUntilIdle()
        assertEquals("keep me", file("Keep.md").readText())
        assertEquals(listOf("Keep"), vm.visibleTitles())
        assertTrue(vm.uiState.value.trashNotes.isEmpty())
    }

    @Test fun restoreWhenNameTaken_keepsBothNotes() = test {
        put("Plan.md", "old plan", OLD)
        val vm = newVm(); load(vm)
        val n = vm.note("Plan.md")
        vm.deleteToTrash(n.path); advanceUntilIdle()
        put("Plan.md", "new plan", OLD + 1000)
        vm.refreshTree(); advanceUntilIdle()
        vm.restoreFromTrash(file("Trash/Plan.md").absolutePath); advanceUntilIdle()
        val bodies = root.listFiles()!!.filter { it.isFile }.map { it.readText() }.sorted()
        assertEquals("both notes must survive", listOf("new plan", "old plan"), bodies)
    }

    @Test fun deleteTwoNotesWithSameName_bothKeptInTrash() = test {
        put("Todo.md", "first todo", OLD)
        put("Work/Todo.md", "work todo", OLDER)
        val vm = newVm(); load(vm)
        for (rel in listOf("Todo.md", "Work/Todo.md")) {
            val n = vm.note(rel); vm.deleteToTrash(n.path); advanceUntilIdle()
        }
        val trashed = file("Trash").listFiles()!!.map { it.readText() }.sorted()
        assertEquals(listOf("first todo", "work todo"), trashed)
    }

    @Test fun moveToFolder_movesFileAndKeepsItSearchable() = test {
        put("Recipe.md", "sourdough starter", OLD)
        file("Kitchen").mkdirs()
        val vm = newVm(); load(vm)
        val n = vm.note("Recipe.md")
        vm.startMove(n.path)
        vm.completeFolderPicker(file("Kitchen").absolutePath); advanceUntilIdle()
        assertFalse(file("Recipe.md").exists())
        assertEquals("sourdough starter", file("Kitchen/Recipe.md").readText())
        assertEquals("move must not change the modified time", OLD, file("Kitchen/Recipe.md").lastModified())
        assertEquals(listOf(file("Kitchen/Recipe.md").absolutePath), vm.uiState.value.tree.notes.map { it.path })
        vm.setQuery("sourdough"); advanceUntilIdle()
        assertEquals(listOf("Recipe"), vm.visibleTitles())
    }

    @Test fun moveWhenNameTakenInTarget_keepsBothNotes() = test {
        put("Ideas.md", "root ideas", OLD)
        put("Work/Ideas.md", "work ideas", OLDER)
        val vm = newVm(); load(vm)
        val n = vm.note("Ideas.md")
        vm.startMove(n.path)
        vm.completeFolderPicker(file("Work").absolutePath); advanceUntilIdle()
        val bodies = (file("Work").listFiles()!! + root.listFiles()!!).filter { it.isFile }.map { it.readText() }.sorted()
        assertEquals(listOf("root ideas", "work ideas"), bodies)
    }

    @Test fun copyToFolder_keepsOriginal() = test {
        put("Recipe.md", "bread", OLD)
        file("Kitchen").mkdirs()
        val vm = newVm(); load(vm)
        vm.startCopy(vm.note("Recipe.md").path)
        vm.completeFolderPicker(file("Kitchen").absolutePath); advanceUntilIdle()
        assertEquals("bread", file("Recipe.md").readText())
        assertEquals("bread", file("Kitchen/Recipe.md").readText())
    }

    @Test fun deletePermanently_andEmptyTrash_removeFilesAndIndex() = test {
        put("A.md", "a", OLD); put("B.md", "b", OLD)
        val vm = newVm(); load(vm)
        for (rel in listOf("A.md", "B.md")) { val n = vm.note(rel); vm.deleteToTrash(n.path); advanceUntilIdle() }
        vm.requestDeletePermanently(file("Trash/A.md").absolutePath)
        vm.confirmDeletePermanently(); advanceUntilIdle()
        assertFalse(file("Trash/A.md").exists())
        vm.requestEmptyTrash(); vm.confirmEmptyTrash(); advanceUntilIdle()
        assertTrue(file("Trash").listFiles()!!.isEmpty())
        assertTrue(index.all().isEmpty())
    }

    // ── files changed outside the app ────────────────────────────────────────

    @Test fun externalEdit_listShowsNewContentAfterRefresh() = test {
        put("Sync.md", "old words #oldtag", OLD)
        val vm = newVm(); load(vm)
        put("Sync.md", "fresh words #newtag", OLD + 60_000)
        vm.refreshTree(); advanceUntilIdle()
        val n = vm.note("Sync.md")
        assertTrue("preview: ${n.preview}", n.preview.contains("fresh words"))
        assertEquals(listOf("newtag"), n.tags)
    }

    @Test fun renameDuringAFolderWalk_doesNotLoseTheNote() = test {
        put("Old.md", "body", OLD)
        val slow = object : NoteRepository(app, index, fs, dispatcher, dispatcher) {
            var gate: CompletableDeferred<Unit>? = null
            override suspend fun refreshTree(): TreeSnapshot = super.refreshTree().also { gate?.await() }
        }
        val vm = newVm(slow); load(vm)
        open(vm, "Old.md")
        slow.gate = CompletableDeferred()
        vm.refreshTree(); runCurrent()              // the walk has listed Old.md and is still running
        setTitle(vm, "New"); advanceTimeBy(600); runCurrent()   // autosave renames the file
        slow.gate!!.complete(Unit); slow.gate = null
        advanceUntilIdle()
        assertEquals(listOf("New"), vm.uiState.value.tree.notes.map { it.title })
        assertEquals(listOf(file("New.md").absolutePath), index.all().map { it.path })
        assertEquals(listOf("New"), search(vm, "body"))
    }

    @Test fun externalNewFile_appearsAfterRefresh() = test {
        val vm = newVm(); load(vm)
        put("Dropped in.md", "from the laptop", OLD)
        vm.refreshTree(); advanceUntilIdle()
        assertEquals(listOf("Dropped in"), vm.visibleTitles())
        assertTrue(vm.note("Dropped in.md").preview.contains("from the laptop"))
    }

    @Test fun externalDelete_disappearsAfterRefresh_andFromIndex() = test {
        put("Gone.md", "temporary", OLD)
        val vm = newVm(); load(vm)
        file("Gone.md").delete()
        vm.refreshTree(); advanceUntilIdle()
        assertTrue(vm.uiState.value.visibleNotes.isEmpty())
        assertTrue(index.all().isEmpty())
    }

    @Test fun noteDeletedOutsideWhileOpen_closingWithoutEdits_doesNotRecreateIt() = test {
        put("Gone.md", "temporary", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Gone.md")
        file("Gone.md").delete()
        close(vm)
        assertFalse(file("Gone.md").exists())
    }

    // ── needless rewrites and modified times ─────────────────────────────────

    @Test fun refreshAndReload_doNotWriteAnyFile() = test {
        repeat(5) { put("N$it.md", "note $it", OLD) }
        val vm = newVm(); load(vm)
        fs.resetCounts()
        repeat(3) { vm.refreshTree(); advanceUntilIdle() }
        vm.setSortMode(SortMode.TITLE_ASC); vm.togglePin(file("N1.md").absolutePath); advanceUntilIdle()
        assertEquals(0, fs.writes.get())
        assertTrue(root.listFiles()!!.filter { it.isFile }.all { it.lastModified() == OLD })
    }

    @Test fun settingSameRatingTwice_writesOnce() = test {
        put("R.md", "rated", OLD)
        val vm = newVm(); load(vm)
        fs.resetCounts()
        vm.setRating(file("R.md").absolutePath, NoteRating.GOOD); advanceUntilIdle()
        vm.setRating(file("R.md").absolutePath, NoteRating.GOOD); advanceUntilIdle()
        assertEquals(1, fs.writes.get())
        assertEquals("rated\n\n#good", file("R.md").readText())
    }

    // ── list ordering after save ─────────────────────────────────────────────

    @Test fun editedNote_goesToTopUnderRecentlyEdited_butKeepsPlaceUnderNewestFirst() = test {
        put("Old.md", "old", OLDER)
        put("New.md", "new", OLD)
        val vm = newVm(); load(vm)
        assertEquals(listOf("New", "Old"), vm.visibleTitles())
        open(vm, "Old.md"); typeBody(vm, " edit"); close(vm)
        assertEquals("Newest first is by creation date: editing must not reorder",
            listOf("New", "Old"), vm.visibleTitles())
        vm.setSortMode(SortMode.MODIFIED_DESC); runCurrent()
        assertEquals(listOf("Old", "New"), vm.visibleTitles())
    }

    @Test fun orderIsTheSameAfterRestart() = test {
        for (i in 0 until 8) put("N$i.md", "note $i", OLD + i * 60_000L)
        val vm = newVm(); load(vm)
        open(vm, "N3.md"); typeBody(vm, " changed"); close(vm)
        val before = vm.visibleTitles()
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        assertEquals(before, vm2.visibleTitles())
    }

    @Test fun saveFailure_isShownToTheUser_andTheTextIsKept() = test {
        val f = put("Locked.md", "locked", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Locked.md")
        f.setWritable(false)
        typeBody(vm, " edit")
        close(vm)
        assertNotNull("a failed save must be shown", vm.uiState.value.message)
        assertEquals("the note stays open", Screen.EDITOR, vm.uiState.value.screen)
        assertEquals("the unsaved text is kept", "locked edit", vm.uiState.value.editingBody.text)
        assertNoCrashReport()
        f.setWritable(true)
        close(vm)
        assertTrue(f.readText().startsWith("locked edit"))
    }

    // ── the one save routine: review bugs ────────────────────────────────────

    @Test fun undoAfterAutosave_thenQuickClose_isSaved() = test {
        val f = put("U.md", "original", OLD)
        val vm = newVm(); load(vm)
        open(vm, "U.md")
        typeBody(vm, " typed")
        advanceTimeBy(700); advanceUntilIdle()
        assertEquals("autosave wrote the typing", "original typed", f.readText())
        vm.undo(); runCurrent()
        close(vm)   // well inside the 500 ms autosave pause
        assertEquals("the undo must reach the disk", "original", f.readText())
    }

    @Test fun newNoteLeftEmpty_leavesNoFileBehind() = test {
        val vm = newVm(); load(vm)
        vm.newNote(); advanceUntilIdle()
        assertEquals(Screen.EDITOR, vm.uiState.value.screen)
        close(vm)
        assertEquals(emptyList<String>(), root.list()!!.toList())
        assertTrue(vm.uiState.value.tree.notes.isEmpty())
    }

    @Test fun newNoteWithOnlyATitle_isKept() = test {
        val vm = newVm(); load(vm)
        vm.newNote(); advanceUntilIdle()
        setTitle(vm, "Just a title")
        close(vm)
        assertTrue(file("Just a title.md").exists())
    }

    @Test fun titleTypedThenReaderSwipe_isApplied() = test {
        put("A.md", "alpha", OLD)
        put("B.md", "beta", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        setTitle(vm, "Alpha renamed")
        vm.toggleEditorMode(); runCurrent()
        val next = vm.peekAdjacentNote(+1) ?: vm.peekAdjacentNote(-1)
        vm.navigateReaderTo(next!!); advanceUntilIdle()
        assertTrue(root.list()!!.toList().toString(), file("Alpha renamed.md").exists())
        assertEquals("alpha", file("Alpha renamed.md").readText())
    }

    @Test fun ratingWhileTheReaderIsStillLoading_isNotLost() = test {
        put("A.md", "alpha", OLD)
        put("B.md", "beta body that is longer than its preview", OLDER)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        vm.toggleEditorMode(); runCurrent()
        val next = vm.peekAdjacentNote(+1) ?: vm.peekAdjacentNote(-1)
        vm.navigateReaderTo(next!!)              // body still loading
        vm.setRatingInEditor(NoteRating.GOOD)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.editingBody.text.endsWith("#good"))
        close(vm)
        assertEquals("beta body that is longer than its preview\n\n#good", file("B.md").readText())
    }

    @Test fun openingANoteWhileItsSaveIsLanding_showsTheSavedText() = test {
        put("A.md", "one", OLD)
        val vm = newVm(); load(vm)
        open(vm, "A.md")
        setBody(vm, "one two")
        vm.closeEditor()
        vm.openNote(vm.note("A.md")); advanceUntilIdle()
        assertEquals("one two", vm.uiState.value.editingBody.text)
    }

    @Test fun defaultUntitledNote_opensWithEmptyTitle_andClosingDoesNotRenameIt() = test {
        put("Untitled 3.md", "body", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Untitled 3.md")
        assertEquals("", vm.uiState.value.editingTitle.text)
        close(vm)
        assertTrue(file("Untitled 3.md").exists())
        assertEquals(OLD, file("Untitled 3.md").lastModified())
    }

    @Test fun pinFollowsMove() = test {
        put("Recipe.md", "bread", OLD)
        file("Kitchen").mkdirs()
        val vm = newVm(); load(vm)
        vm.togglePin(file("Recipe.md").absolutePath); runCurrent()
        vm.startMove(file("Recipe.md").absolutePath)
        vm.completeFolderPicker(file("Kitchen").absolutePath); advanceUntilIdle()
        assertEquals(setOf(file("Kitchen/Recipe.md").absolutePath), vm.uiState.value.pinned)
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        assertEquals("the moved pin is saved", setOf(file("Kitchen/Recipe.md").absolutePath), vm2.uiState.value.pinned)
    }

    @Test fun pinFollowsRename() = test {
        put("Old.md", "x", OLD)
        val vm = newVm(); load(vm)
        vm.togglePin(file("Old.md").absolutePath); runCurrent()
        open(vm, "Old.md"); setTitle(vm, "New"); close(vm)
        assertEquals(setOf(file("New.md").absolutePath), vm.uiState.value.pinned)
    }
}
