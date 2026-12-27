package com.marsglorious.hashnote.real

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.marsglorious.hashnote.data.FormatKind
import com.marsglorious.hashnote.data.AutoTags
import com.marsglorious.hashnote.data.NoteRating
import com.marsglorious.hashnote.viewmodel.ListViewMode
import com.marsglorious.hashnote.viewmodel.Screen
import com.marsglorious.hashnote.viewmodel.SortMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Editor features, tags, folders and settings through the real view model and real files. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeaturesTest : RealStackTest() {

    // ── formatting ───────────────────────────────────────────────────────────

    @Test fun boldOnSelection_isSavedAsMarkdown() = test {
        put("F.md", "make this bold", OLD)
        val vm = newVm(); load(vm)
        open(vm, "F.md")
        vm.onBodyChange(TextFieldValue("make this bold", TextRange(10, 14))); runCurrent()
        vm.format(FormatKind.BOLD); runCurrent()
        assertEquals("make this **bold**", vm.uiState.value.editingBody.text)
        advanceTimeBy(600); advanceUntilIdle()
        assertEquals("make this **bold**", file("F.md").readText())
    }

    @Test fun everyToolbarFormat_appliesAndTogglesOff() = test {
        put("F.md", "word", OLD)
        val vm = newVm(); load(vm)
        open(vm, "F.md")
        for (kind in listOf(FormatKind.BOLD, FormatKind.ITALIC, FormatKind.UNDERLINE, FormatKind.STRIKE, FormatKind.CODE)) {
            vm.onBodyChange(TextFieldValue("word", TextRange(0, 4))); runCurrent()
            vm.format(kind); runCurrent()
            val on = vm.uiState.value.editingBody
            assertTrue("$kind wraps the word: ${on.text}", on.text != "word" && on.text.contains("word"))
            vm.format(kind); runCurrent()
            assertEquals("$kind toggles back off", "word", vm.uiState.value.editingBody.text)
        }
    }

    @Test fun bulletAndNumberedList_fromToolbar() = test {
        put("L.md", "milk", OLD)
        val vm = newVm(); load(vm)
        open(vm, "L.md")
        vm.onBodyChange(TextFieldValue("milk", TextRange(2))); runCurrent()
        vm.format(FormatKind.BULLET_LIST); runCurrent()
        assertEquals("- milk", vm.uiState.value.editingBody.text)
        vm.format(FormatKind.ORDERED_LIST); runCurrent()
        assertEquals("1. milk", vm.uiState.value.editingBody.text)
    }

    // ── list continuation ────────────────────────────────────────────────────

    @Test fun enterInBulletList_continuesList_enterOnEmptyItemEndsIt() = test {
        put("L.md", "- milk", OLD)
        val vm = newVm(); load(vm)
        open(vm, "L.md")
        typeBody(vm, "\n")
        assertEquals("- milk\n- ", vm.uiState.value.editingBody.text)
        typeBody(vm, "eggs\n")
        assertEquals("- milk\n- eggs\n- ", vm.uiState.value.editingBody.text)
        typeBody(vm, "\n")
        assertEquals("- milk\n- eggs\n", vm.uiState.value.editingBody.text)
    }

    @Test fun enterInNumberedList_numbersNextItem() = test {
        put("L.md", "1. one", OLD)
        val vm = newVm(); load(vm)
        open(vm, "L.md")
        typeBody(vm, "\n")
        assertEquals("1. one\n2. ", vm.uiState.value.editingBody.text)
    }

    // ── undo / redo ──────────────────────────────────────────────────────────

    @Test fun undoRedo_restoreTextAndTheSavedFileFollows() = test {
        put("U.md", "base", OLD)
        val vm = newVm(); load(vm)
        open(vm, "U.md")
        assertFalse(vm.uiState.value.canUndo)
        setBody(vm, "base one")
        vm.format(FormatKind.BOLD); runCurrent()    // a second, separate history step
        val afterFormat = vm.uiState.value.editingBody.text
        vm.undo(); runCurrent()
        assertEquals("base one", vm.uiState.value.editingBody.text)
        assertTrue(vm.uiState.value.canRedo)
        vm.redo(); runCurrent()
        assertEquals(afterFormat, vm.uiState.value.editingBody.text)
        vm.undo(); vm.undo(); runCurrent()
        assertEquals("base", vm.uiState.value.editingBody.text)
        assertFalse(vm.uiState.value.canUndo)
        vm.redo(); runCurrent()
        advanceTimeBy(600); advanceUntilIdle()
        assertEquals("autosave writes what is on screen after redo", "base one", file("U.md").readText())
    }

    @Test fun undoAcrossTitleAndBody() = test {
        put("Name.md", "body", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Name.md")
        setTitle(vm, "Renamed")
        advanceTimeBy(2_000); runCurrent()        // separate step
        setBody(vm, "body changed")
        vm.undo(); runCurrent()
        assertEquals("body", vm.uiState.value.editingBody.text)
        assertEquals("Renamed", vm.uiState.value.editingTitle.text)
    }

    // ── tags ─────────────────────────────────────────────────────────────────

    @Test fun insertHashtag_savedAndShownAsTagInList() = test {
        put("T.md", "Fix the fence", OLD)
        val vm = newVm(); load(vm)
        open(vm, "T.md")
        vm.insertHashtag("garden"); runCurrent()
        assertEquals("Fix the fence\n\n#garden ", vm.uiState.value.editingBody.text)
        close(vm)
        assertTrue(file("T.md").readText().contains("#garden"))
        assertTrue(vm.note("T.md").tags.contains("garden"))
    }

    @Test fun toggleHashtag_twiceRemovesIt() = test {
        put("T.md", "Fix the fence", OLD)
        val vm = newVm(); load(vm)
        open(vm, "T.md")
        vm.toggleHashtag("garden"); runCurrent()
        vm.toggleHashtag("garden"); runCurrent()
        assertEquals("Fix the fence", vm.uiState.value.editingBody.text)
    }

    @Test fun toggleHashtag_removesOnlyThatTag() = test {
        put("T.md", "Plan #work #work/project #homework", OLD)
        val vm = newVm(); load(vm)
        open(vm, "T.md")
        vm.toggleHashtag("work"); runCurrent()
        assertEquals("Plan #work/project #homework", vm.uiState.value.editingBody.text)
    }

    @Test fun ratingFromList_writesTagAndShowsRating() = test {
        put("R.md", "rate me", OLD)
        val vm = newVm(); load(vm)
        vm.setRating(file("R.md").absolutePath, NoteRating.GOOD); advanceUntilIdle()
        assertEquals("rate me\n\n#good", file("R.md").readText())
        assertEquals(NoteRating.GOOD, vm.note("R.md").rating)
        vm.setRating(file("R.md").absolutePath, NoteRating.JUNK); advanceUntilIdle()
        assertEquals("rate me\n\n#junk", file("R.md").readText())
        vm.setRating(file("R.md").absolutePath, null); advanceUntilIdle()
        assertEquals("rate me", file("R.md").readText())
        assertNull(vm.note("R.md").rating)
    }

    @Test fun ratingWhileNoteIsOpen_updatesEditorAndSurvivesClose() = test {
        put("R.md", "rate me", OLD)
        val vm = newVm(); load(vm)
        open(vm, "R.md")
        vm.setRatingInEditor(NoteRating.MEDIUM); advanceUntilIdle()
        close(vm)
        assertTrue(file("R.md").readText().contains("#medium"))
    }

    @Test fun hashtagPicker_suggestsRelatedTags_andHidesReservedShapeTags() = test {
        put("Garden log.md", "Planted tomatoes in the garden bed.\n\n#garden #sentence #short", OLD)
        put("Work.md", "Quarterly budget review.\n\n#work", OLD - 1)
        put("New.md", "The garden needs water and tomatoes need stakes.", OLD - 2)
        val vm = newVm(); load(vm)
        open(vm, "New.md")
        vm.openHashtagPicker(); runCurrent()
        val tags = vm.uiState.value.hashtagSuggestions.map { it.tag.lowercase() }
        assertTrue("garden suggested: $tags", tags.contains("garden"))
        assertEquals("garden ranks first: $tags", "garden", tags.first())
        assertTrue("reserved tags hidden: $tags", tags.none { it in AutoTags.RESERVED })
        vm.closeHashtagPicker(); runCurrent()
        assertFalse(vm.uiState.value.hashtagPickerOpen)
    }

    @Test fun shapeTagsAddedToANewNoteOnClose() = test {
        val vm = newVm(); load(vm)
        vm.newNote(); advanceUntilIdle()
        setTitle(vm, "S"); typeBody(vm, "Buy milk.")
        close(vm)
        assertEquals("Buy milk.\n\n#sentence #short", file("S.md").readText())
    }

    @Test fun shapeTagsKeptUpToDate_onlyOnTheTagLine() = test {
        put("S.md", "Buy milk.  \n\n\n\n#sentence #short", OLD)
        val vm = newVm(); load(vm)
        open(vm, "S.md"); setBody(vm, "Buy milk.  \nGet eggs.\n\n\n\n#sentence #short"); close(vm)
        assertEquals("Buy milk.  \nGet eggs.\n\n\n\n#paragraph #short", file("S.md").readText())
    }

    @Test fun editingANoteWithoutShapeTags_doesNotAddThem() = test {
        put("S.md", "Buy milk", OLD)
        val vm = newVm(); load(vm)
        open(vm, "S.md"); typeBody(vm, "."); close(vm)
        assertEquals("Buy milk.", file("S.md").readText())
    }

    @Test fun addingTagsOverSeveralEdits_keepsTagLinesClean() = test {
        put("S.md", "Buy milk.\n\n#sentence #short", OLD)
        val vm = newVm(); load(vm)
        open(vm, "S.md"); vm.insertHashtag("garden"); runCurrent(); close(vm)
        open(vm, "S.md"); vm.insertHashtag("home"); runCurrent(); close(vm)
        val text = file("S.md").readText()
        assertTrue("both tags kept: $text", text.contains("#garden") && text.contains("#home"))
        assertTrue("shape tags kept: $text", text.contains("#sentence #short"))
        assertTrue("no indented lines:\n$text", text.lines().none { it.isNotEmpty() && it.first().isWhitespace() })
        assertEquals("one tag line:\n$text", 1, text.lines().count { it.startsWith("#") })
    }

    @Test fun shapeTagsOff_noTagsAdded_andNoNoteIsRewritten() = test {
        put("Tagged.md", "Old note.\n\n#sentence #short", OLD)
        val vm = newVm(); load(vm)
        fs.resetCounts()
        vm.setReservedLengthTags(false); advanceUntilIdle()
        assertEquals("the switch itself rewrites nothing", 0, fs.writes.get())
        vm.newNote(); advanceUntilIdle()
        setTitle(vm, "S"); typeBody(vm, "Buy milk."); close(vm)
        assertEquals("Buy milk.", file("S.md").readText())
        open(vm, "Tagged.md"); setBody(vm, "Old note, edited.\n\n#sentence #short #garden"); close(vm)
        assertEquals("Old note, edited.\n\n#garden", file("Tagged.md").readText())
    }

    @Test fun quoteTagTheUserRemoved_staysRemoved() = test {
        put("Q.md", "\"Stay hungry, stay foolish\" - Steve Jobs\n\n#quote #SteveJobs", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Q.md"); setBody(vm, "\"Stay hungry, stay foolish\" - Steve Jobs"); close(vm)
        open(vm, "Q.md"); typeBody(vm, "!"); close(vm)
        assertEquals("\"Stay hungry, stay foolish\" - Steve Jobs!", file("Q.md").readText())
    }

    @Test fun quoteAttribution_addsAuthorTagOnClose() = test {
        put("Q.md", "x", OLD)
        val vm = newVm(); load(vm)
        open(vm, "Q.md")
        setBody(vm, "\"Stay hungry, stay foolish\" - Steve Jobs")
        close(vm)
        assertTrue(file("Q.md").readText(), file("Q.md").readText().contains("#SteveJobs"))
    }

    // ── folders ──────────────────────────────────────────────────────────────

    @Test fun createFolder_makesDirectoryAndShowsIt() = test {
        val vm = newVm(); load(vm)
        vm.openNewFolderDialog(); assertTrue(vm.uiState.value.showNewFolderDialog)
        vm.createFolder("Recipes"); advanceUntilIdle()
        assertTrue(file("Recipes").isDirectory)
        assertEquals(listOf("Recipes"), vm.uiState.value.tree.folders.map { it.name })
        assertFalse(vm.uiState.value.showNewFolderDialog)
    }

    @Test fun createFolder_unsafeNameIsCleaned() = test {
        val vm = newVm(); load(vm)
        vm.createFolder("a/b:c"); advanceUntilIdle()
        assertTrue(root.list()!!.toList().toString(), file("abc").isDirectory)
    }

    @Test fun createExistingFolder_isNotReportedAsACrash() = test {
        file("Recipes").mkdirs()
        val vm = newVm(); load(vm)
        vm.createFolder("Recipes"); advanceUntilIdle()
        assertNoCrashReport()
        assertTrue(vm.uiState.value.message!!.contains("Recipes"))
    }

    @Test fun imageFolderWithoutNotes_isNotShownAsAFolder() = test {
        put("attachments/photo.jpg", "jpg", OLD)
        put("Trip/attachments/map.png", "png", OLD)
        put("Trip/Plan.md", "plan", OLD)
        val vm = newVm(); load(vm)
        assertEquals(listOf("Trip"), vm.uiState.value.tree.folders.map { it.name })
    }

    @Test fun newNoteInFolder_landsInThatFolder_andFolderExpandsToShowIt() = test {
        file("Work").mkdirs()
        val vm = newVm(); load(vm)
        vm.newNote(file("Work").absolutePath); advanceUntilIdle()
        typeBody(vm, "standup notes"); setTitle(vm, "Standup"); close(vm)
        assertTrue(file("Work/Standup.md").exists())
        vm.toggleFolder(file("Work").absolutePath); runCurrent()
        assertEquals(listOf("Standup"), vm.visibleTitles())
    }

    @Test fun expandedFolders_rememberedAfterRestart() = test {
        put("Work/A.md", "a", OLD)
        val vm = newVm(); startApp(vm)
        assertTrue(vm.visibleTitles().isEmpty())
        vm.toggleFolder(file("Work").absolutePath); advanceUntilIdle()
        assertEquals(listOf("A"), vm.visibleTitles())
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        assertEquals(listOf("A"), vm2.visibleTitles())
    }

    @Test fun nestedFolders_showOnlyWhenEveryParentIsExpanded() = test {
        put("A/B/deep.md", "deep", OLD)
        val vm = newVm(); load(vm)
        vm.toggleFolder(file("A/B").absolutePath); runCurrent()
        assertTrue("parent A still collapsed", vm.visibleTitles().isEmpty())
        vm.toggleFolder(file("A").absolutePath); runCurrent()
        assertEquals(listOf("deep"), vm.visibleTitles())
    }

    @Test fun moveSelectionOfSeveralNotes() = test {
        put("A.md", "a", OLD); put("B.md", "b", OLD); put("C.md", "c", OLD)
        file("Box").mkdirs()
        val vm = newVm(); load(vm)
        vm.toggleNoteSelection(file("A.md").absolutePath)
        vm.toggleNoteSelection(file("B.md").absolutePath)
        vm.startMoveSelection()
        vm.completeFolderPicker(file("Box").absolutePath); advanceUntilIdle()
        assertEquals(setOf("A.md", "B.md"), file("Box").list()!!.toSet())
        assertTrue(file("C.md").exists())
        assertTrue(vm.uiState.value.selectedPaths.isEmpty())
    }

    @Test fun deleteSelection_movesAllToTrash() = test {
        put("A.md", "a", OLD); put("B.md", "b", OLD)
        val vm = newVm(); load(vm)
        vm.toggleNoteSelection(file("A.md").absolutePath)
        vm.toggleNoteSelection(file("B.md").absolutePath)
        vm.deleteSelectionToTrash(); advanceUntilIdle()
        assertEquals(setOf("A.md", "B.md"), file("Trash").list()!!.toSet())
        assertTrue(vm.visibleTitles().isEmpty())
    }

    // ── settings ─────────────────────────────────────────────────────────────

    @Test fun sortAndViewSettings_rememberedAfterRestart() = test {
        put("B.md", "b", OLD); put("A.md", "a", OLD - 1)
        val vm = newVm(); startApp(vm)
        vm.setSortMode(SortMode.TITLE_ASC)
        vm.toggleListMode()
        vm.setShowFileLocation(false)
        vm.setShowHashtagScoreDetails(true)
        advanceUntilIdle()
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        val s = vm2.uiState.value
        assertEquals(SortMode.TITLE_ASC, s.sortMode)
        assertEquals(ListViewMode.COLLAGE, s.listMode)
        assertFalse(s.showFileLocation)
        assertTrue(s.showHashtagScoreDetails)
        assertEquals(listOf("A", "B"), vm2.visibleTitles())
    }

    @Test fun pinnedNotes_rememberedAfterRestart() = test {
        put("Old.md", "o", OLDER); put("New.md", "n", OLD)
        val vm = newVm(); startApp(vm)
        vm.togglePin(file("Old.md").absolutePath); advanceUntilIdle()
        assertEquals(listOf("Old", "New"), vm.visibleTitles())
        kill(vm); restartStack()
        val vm2 = newVm(); startApp(vm2)
        assertEquals(listOf("Old", "New"), vm2.visibleTitles())
    }

    @Test fun settingsAndTrashScreens_openAndClose() = test {
        val vm = newVm(); load(vm)
        vm.openSettings(); assertEquals(Screen.SETTINGS, vm.uiState.value.screen)
        vm.backToList(); assertEquals(Screen.LIST, vm.uiState.value.screen)
        vm.openTrash(); advanceUntilIdle(); assertEquals(Screen.TRASH, vm.uiState.value.screen)
    }

    @Test fun startup_withNoFolderChosen_showsPickFolder() = test {
        val noFolder = object : com.marsglorious.hashnote.data.FileStore(app) {
            override suspend fun getFolderPath(): String? = null
            override suspend fun getPref(name: String): String? = null
            override suspend fun setPref(name: String, value: String) {}
        }
        val vm = newVm(com.marsglorious.hashnote.data.NoteRepository(app, index, noFolder, dispatcher, dispatcher))
        vm.bootstrap(app); advanceUntilIdle()
        assertTrue(vm.uiState.value.folderKnown)
        assertFalse(vm.uiState.value.hasFolder)
    }

    /** Wait for work the view model runs on Dispatchers.IO (outside virtual time). */
    private fun kotlinx.coroutines.test.TestScope.waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            check(System.currentTimeMillis() < end) { "timed out waiting" }
            advanceUntilIdle(); Thread.sleep(10)
        }
        advanceUntilIdle()
    }
}
