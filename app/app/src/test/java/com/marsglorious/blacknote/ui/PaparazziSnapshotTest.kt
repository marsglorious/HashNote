package com.marsglorious.blacknote.ui

import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.marsglorious.blacknote.data.FolderInfo
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.ui.editor.FormatToolbar
import com.marsglorious.blacknote.ui.editor.HashtagPickerPanel
import com.marsglorious.blacknote.ui.editor.RenderView
import com.marsglorious.blacknote.ui.list.EmptyFolderState
import com.marsglorious.blacknote.ui.list.EmptyNotesPlaceholderPreview
import com.marsglorious.blacknote.ui.list.FolderCard
import com.marsglorious.blacknote.ui.list.ManagePermissionScreen
import com.marsglorious.blacknote.ui.list.NoteCard
import com.marsglorious.blacknote.ui.list.SettingsCard
import com.marsglorious.blacknote.ui.list.TrashEmptyState
import com.marsglorious.blacknote.ui.list.UpdateBanner
import com.marsglorious.blacknote.ui.theme.MdColors
import com.marsglorious.blacknote.viewmodel.HashtagSuggestion
import com.marsglorious.blacknote.viewmodel.UiState
import org.junit.Rule
import org.junit.Test

/**
 * Paparazzi screenshot tests for the screens users actually see.
 * Composables take state and lambdas, so a snapshot does not boot a ViewModel.
 *
 * ./gradlew recordPaparazziDebug
 * ./gradlew verifyPaparazziDebug
 */
class PaparazziSnapshotTest {

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_5,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    private fun note(title: String, preview: String, tags: List<String> = listOf("groceries")) =
        Note("/notes/$title.md", "/notes", title, preview, 1_700_000_000_000L, 1_700_000_000_000L, tags, null)

    @Composable
    private fun frame(content: @Composable () -> Unit) {
        Column(Modifier.background(MdColors.Background).padding(16.dp), content = { content() })
    }

    @Test
    fun emptyNoteList() {
        paparazzi.snapshot { frame { EmptyNotesPlaceholderPreview() } }
    }

    @Test
    fun listWithNotesAndFolder() {
        paparazzi.snapshot {
            frame {
                FolderCard(
                    folder = FolderInfo("/notes/Inbox", "/notes", "Inbox", 0),
                    expanded = true,
                    noteCount = 2,
                    color = Color(0xFF8AB4F8),
                    onClick = {},
                )
                NoteCard(
                    note = note("Milk", "Oat milk and eggs"),
                    indent = 1,
                    showMenu = false,
                    onClick = {}, onLongClick = {}, onDismissMenu = {},
                    onMove = {}, onCopy = {}, onDelete = {},
                )
                NoteCard(
                    note = note("Week plan", "Monday market, Tuesday bread", listOf("plan")),
                    indent = 0,
                    pinned = true,
                    showMenu = false,
                    onClick = {}, onLongClick = {}, onDismissMenu = {},
                    onMove = {}, onCopy = {}, onDelete = {},
                )
            }
        }
    }

    @Test
    fun searchHighlight() {
        paparazzi.snapshot {
            frame {
                NoteCard(
                    note = note("Sourdough", "Feed the starter tonight"),
                    indent = 0,
                    titleHighlights = listOf(0, 1, 2),
                    previewHighlights = listOf(9, 10, 11, 12, 13, 14, 15),
                    showMenu = false,
                    onClick = {}, onLongClick = {}, onDismissMenu = {},
                    onMove = {}, onCopy = {}, onDelete = {},
                )
            }
        }
    }

    @Test
    fun permissionGate() {
        paparazzi.snapshot { frame { ManagePermissionScreen(onGrant = {}) } }
    }

    @Test
    fun emptyFolder() {
        paparazzi.snapshot { frame { EmptyFolderState(onPick = {}) } }
    }

    @Test
    fun editorEditMode() {
        paparazzi.snapshot {
            frame {
                Text("Shopping list", color = MdColors.OnSurface)
                Text("Milk\nEggs\n[[Bakery]]", color = MdColors.OnSurface)
                FormatToolbar(
                    state = UiState(canUndo = true),
                    onApply = {},
                    onUndo = {},
                    onRedo = {},
                )
            }
        }
    }

    @Test
    fun readerWithTableWikiAndImage() {
        paparazzi.snapshot {
            RenderView(
                title = "Market",
                body = """
                    See [[Bakery]] and #weekend.

                    | Item | Qty |
                    | --- | --- |
                    | Milk | 2 |

                    ![loaf](attachments/loaf.png)
                """.trimIndent(),
                noteParentPath = "",
            )
        }
    }

    @Test
    fun formatToolbar() {
        paparazzi.snapshot {
            frame {
                FormatToolbar(state = UiState(), onApply = {}, onUndo = {}, onRedo = {})
            }
        }
    }

    @Test
    fun hashtagPicker() {
        paparazzi.snapshot {
            frame {
                HashtagPickerPanel(
                    suggestions = listOf(
                        HashtagSuggestion("groceries", noteCount = 4, score = 12),
                        HashtagSuggestion("weekend", noteCount = 2, score = 5),
                    ),
                    currentInNote = setOf("groceries"),
                    showScoreDetails = false,
                    onTap = {},
                    onPickNew = {},
                    onDismiss = {},
                )
            }
        }
    }

    @Test
    fun trashEmpty() {
        paparazzi.snapshot { frame { TrashEmptyState() } }
    }

    @Test
    fun settings() {
        paparazzi.snapshot {
            frame {
                SettingsCard(
                    title = "Notes folder",
                    subtitle = "Choose where BlackNote stores your .md files",
                    icon = Icons.Outlined.CreateNewFolder,
                    onClick = {},
                )
            }
        }
    }

    @Test
    fun updateBanner() {
        paparazzi.snapshot {
            frame {
                UpdateBanner(
                    version = "1.15.1",
                    isDownloading = false,
                    onInstall = {},
                    onDismiss = {},
                )
            }
        }
    }
}
