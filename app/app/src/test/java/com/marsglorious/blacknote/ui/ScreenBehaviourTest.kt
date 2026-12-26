package com.marsglorious.blacknote.ui

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.blacknote.App
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.NoteRepository
import com.marsglorious.blacknote.data.TreeSnapshot
import com.marsglorious.blacknote.real.KnownBug
import com.marsglorious.blacknote.real.KnownBugRule
import com.marsglorious.blacknote.ui.editor.EditorScreen
import com.marsglorious.blacknote.ui.list.NoteListScreen
import com.marsglorious.blacknote.ui.list.TagRow
import com.marsglorious.blacknote.ui.theme.BlackNoteTheme
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.Screen
import com.marsglorious.blacknote.viewmodel.UiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real Compose screens on Robolectric: what the user can see and tap. These back up issues
 * spotted in the Paparazzi images with assertions, and check that typing in the real text
 * fields reaches the view model.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenBehaviourTest {
    @get:Rule(order = 0) val knownBugs = KnownBugRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val vm by lazy {
        AppViewModel(ctx as App, NoteRepository(ctx, null), storagePermissionOverride = { true }, checkUpdatesOnStart = false)
    }
    private val root = "/storage/emulated/0/Notes"
    private fun note(title: String, preview: String = "") =
        Note("$root/$title.md", root, title, preview, 1_766_000_000_000L, 1_766_000_000_000L, emptyList(), null)

    private fun listState(notes: List<Note>, query: String = "", visible: List<Note> = notes) = UiState(
        screen = Screen.LIST, hasFolder = true, folderKnown = true, initialLoadComplete = true,
        query = query, tree = TreeSnapshot(notes, emptyList()), visibleNotes = visible,
    )

    @KnownBug("The + (new note) button shows before a folder is chosen; tapping it fails and raises the crash banner")
    @Test fun newNoteButton_hiddenUntilAFolderIsChosen() {
        compose.setContent { BlackNoteTheme { NoteListScreen(UiState(folderKnown = true, hasFolder = false), vm) } }
        compose.onAllNodesWithContentDescription("New note").assertCountEquals(0)
    }

    @KnownBug("The + button also shows on the 'Files access required' screen")
    @Test fun newNoteButton_hiddenWhilePermissionIsMissing() {
        compose.setContent { BlackNoteTheme { NoteListScreen(UiState(folderKnown = true, hasFolder = true, needsManagePermission = true), vm) } }
        compose.onAllNodesWithContentDescription("New note").assertCountEquals(0)
    }

    @KnownBug("A search with no matches shows a blank screen with no 'no results' message")
    @Test fun searchWithNoMatches_saysSo() {
        compose.setContent { BlackNoteTheme { NoteListScreen(listState(listOf(note("Milk")), query = "zebra", visible = emptyList()), vm) } }
        val hits = compose.onAllNodesWithText("no ", substring = true, ignoreCase = true).fetchSemanticsNodes().size +
            compose.onAllNodesWithText("nothing", substring = true, ignoreCase = true).fetchSemanticsNodes().size
        assertEquals("some 'no results' text is shown", true, hits > 0)
    }

    @KnownBug("A note tagged with its own folder's name shows the same tag chip twice (#work #work)")
    @Test fun folderTagAndSameUserTag_shownOnce() {
        compose.setContent { BlackNoteTheme { TagRow(tags = listOf("work"), virtualFolderTag = "work", folderColor = Color.Blue) } }
        compose.onAllNodesWithText("#work").assertCountEquals(1)
    }

    @Test fun reservedShapeTags_neverShownAsChips() {
        compose.setContent { BlackNoteTheme { TagRow(tags = listOf("garden", "sentence", "short", "paragraph", "long", "line")) } }
        compose.onAllNodesWithText("#garden").assertCountEquals(1)
        for (t in listOf("sentence", "short", "paragraph", "long", "line")) compose.onAllNodesWithText("#$t").assertCountEquals(0)
    }

    @Test fun typingInTheRealSearchField_reachesTheViewModel() {
        compose.setContent { BlackNoteTheme { NoteListScreen(listState(listOf(note("Milk"))), vm) } }
        compose.onAllNodes(hasSetTextAction())[0].performTextInput("mil")
        compose.waitForIdle()
        assertEquals("mil", vm.uiState.value.query)
    }

    @Test fun typingInTheRealEditorBody_reachesTheViewModel() {
        val state = UiState(screen = Screen.EDITOR, hasFolder = true, folderKnown = true,
            editingPath = "$root/A.md", editingParent = root, editingTitle = TextFieldValue("A"), editingBody = TextFieldValue(""))
        compose.setContent { BlackNoteTheme { EditorScreen(state, vm) {} } }
        compose.onAllNodes(hasSetTextAction())[1].performTextInput("hello")   // [0] is the title field
        compose.waitForIdle()
        assertEquals("hello", vm.uiState.value.editingBody.text)
    }

    @Test fun listShowsEveryVisibleNoteTitle() {
        val notes = (1..3).map { note("Note $it", "preview $it") }
        compose.setContent { BlackNoteTheme { NoteListScreen(listState(notes), vm) } }
        for (n in notes) compose.onNodeWithText(n.title).assertExists()
    }
}
