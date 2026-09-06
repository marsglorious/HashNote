package com.marsglorious.blacknote.ui.editor

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.core.spring
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marsglorious.blacknote.ui.theme.MdColors
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.EditorMode
import com.marsglorious.blacknote.viewmodel.HashtagSuggestion
import com.marsglorious.blacknote.viewmodel.UiState
import com.marsglorious.blacknote.viewmodel.noteComparator
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private val ratingDetectRegex: Regex = run {
    val alt = com.marsglorious.blacknote.data.NoteRating.entries.joinToString("|") { it.key }
    Regex("""(?<![A-Za-z0-9_/-])#($alt)(?![A-Za-z0-9_/-])""", RegexOption.IGNORE_CASE)
}

/**
 * Decide which way a finished reader-mode swipe should commit.
 *  -1 = navigate to the previous note (finger dragged right, past the threshold)
 *   1 = navigate to the next note     (finger dragged left,  past the threshold)
 *   0 = snap back (below threshold, or there is no note in that direction)
 *
 * [hasPrev]/[hasNext] are evaluated lazily so we only query the (sorted) note pool for the
 * direction actually swiped. Pulled out as a pure function so the boundary rules — don't
 * commit below threshold, don't commit past the first/last note — are unit-testable.
 */
internal fun swipeCommitDelta(
    totalDrag: Float,
    threshold: Float,
    hasPrev: () -> Boolean,
    hasNext: () -> Boolean,
): Int = when {
    totalDrag > threshold && hasPrev() -> -1
    totalDrag < -threshold && hasNext() -> 1
    else -> 0
}

@Composable
fun EditorScreen(state: UiState, viewModel: AppViewModel, onBack: () -> Unit) {
    BackHandler { onBack() }
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri -> if (uri != null) viewModel.insertImage(uri) }
    val isReader = state.editorMode == EditorMode.RENDER
    val readerBgColor by animateColorAsState(
        targetValue = when {
            !isReader -> MdColors.Background
            state.readerContext != null ->
                lerp(MdColors.ReaderBackground, MdColors.hashtagColor(state.readerContext!!), 0.07f)
            else -> MdColors.ReaderBackground
        },
        animationSpec = tween(400),
        label = "reader_bg",
    )
    Column(
        Modifier
            .fillMaxSize()
            .background(readerBgColor)
            .windowInsetsPadding(WindowInsets.systemBars)
            .imePadding(),
    ) {
        // Page info: current position and total within the active reader context
        val (pageNum, pageTotal) = remember(
            state.editingPath, state.readerContext, state.tree.notes, state.sortMode, state.pinned, state.editingParent,
        ) {
            val ctx = state.readerContext ?: return@remember 0 to 0
            val currentPath = state.editingPath ?: return@remember 0 to 0
            val comp = noteComparator(state.sortMode, state.pinned)
            val pool = state.tree.notes.filter { n -> n.matchesContext(ctx) }.sortedWith(comp)
            val idx = pool.indexOfFirst { it.path == currentPath }
            if (idx < 0) 0 to 0 else (idx + 1) to pool.size
        }

        val currentRating = remember(state.editingBody.text) {
            ratingDetectRegex.find(state.editingBody.text)
                ?.groupValues?.get(1)
                ?.let { com.marsglorious.blacknote.data.NoteRating.fromKey(it) }
        }
        EditorTopBar(
            onBack = onBack,
            mode = state.editorMode,
            onToggleMode = { viewModel.toggleEditorMode() },
            readerContext = state.readerContext,
            onClearContext = { viewModel.setReaderContext(state.readerContext) },
            pageNum = pageNum,
            pageTotal = pageTotal,
            savingHint = if (state.isSaving) "saving…" else null,
            rating = currentRating,
            onSetRating = { r -> viewModel.setRatingInEditor(r) },
        )
        Spacer(Modifier.height(6.dp))
        if (state.editorMode == EditorMode.RENDER) {
            val coroutineScope = rememberCoroutineScope()
            val offsetX = remember { Animatable(0f) }
            val screenWidthPx = with(LocalDensity.current) {
                LocalConfiguration.current.screenWidthDp.dp.toPx()
            }
            val swipeThresholdPx = with(LocalDensity.current) { 55.dp.toPx() }

            // Direction the user is currently swiping: -1 = right (toward prev), +1 = left (toward next), 0 = idle
            var dragDirection by remember { mutableStateOf(0) }
            // Whether a commit-animation is in flight (finger released past threshold)
            var isCommitting by remember { mutableStateOf(false) }
            // Content of the note adjacent in the swipe direction, preloaded at drag start
            var adjacentTitle by remember { mutableStateOf("") }
            var adjacentBody by remember { mutableStateOf("") }
            var adjacentParent by remember { mutableStateOf("") }
            var hasAdjacent by remember { mutableStateOf(false) }
            // The exact adjacent note captured at drag time — commit navigates to THIS note,
            // so the note that slid in is always the note we land on (no pool re-derivation).
            var adjacentNote by remember { mutableStateOf<Note?>(null) }

            Box(
                Modifier
                    .weight(1f)
                    .pointerInput(Unit) {
                        var totalDrag = 0f
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                // Ignore gesture-end while a commit animation is already running.
                                // Without this, this gesture's snap-back animateTo would cancel the
                                // in-flight commit animation, skipping its cleanup and leaving
                                // isCommitting stuck true — which freezes all further swipes.
                                if (isCommitting) {
                                    totalDrag = 0f
                                } else {
                                    // Commit only if past threshold AND we actually have the
                                    // captured adjacent note in that direction (its existence is
                                    // exactly what hasPrev/hasNext test).
                                    val committed = adjacentNote
                                    val delta = swipeCommitDelta(
                                        totalDrag, swipeThresholdPx,
                                        hasPrev = { dragDirection == -1 && committed != null },
                                        hasNext = { dragDirection == 1 && committed != null },
                                    )
                                    totalDrag = 0f
                                    if (delta != 0 && committed != null) {
                                        val targetX = if (delta < 0) screenWidthPx else -screenWidthPx
                                        isCommitting = true
                                        coroutineScope.launch {
                                            // try/finally guarantees the flags reset even if this
                                            // animation is cancelled (e.g. scope torn down), so the
                                            // swipe mechanism can never wedge in the committing state.
                                            try {
                                                offsetX.animateTo(targetX, tween(220, easing = FastOutSlowInEasing))
                                                // Navigate to the EXACT note that slid in — not a
                                                // re-derived pool[idx+delta], which could differ if
                                                // the enrich pass re-sorted the pool mid-slide.
                                                viewModel.navigateReaderTo(committed)
                                                offsetX.snapTo(0f)
                                            } finally {
                                                isCommitting = false
                                                dragDirection = 0
                                                hasAdjacent = false
                                                adjacentNote = null
                                            }
                                        }
                                    } else {
                                        // Cancel: snap both notes back
                                        dragDirection = 0
                                        hasAdjacent = false
                                        adjacentNote = null
                                        coroutineScope.launch {
                                            offsetX.animateTo(0f, spring(stiffness = 380f, dampingRatio = 0.82f))
                                        }
                                    }
                                }
                            },
                            onDragCancel = {
                                totalDrag = 0f
                                if (!isCommitting) {
                                    dragDirection = 0
                                    hasAdjacent = false
                                    adjacentNote = null
                                    coroutineScope.launch {
                                        offsetX.animateTo(0f, spring(stiffness = 380f, dampingRatio = 0.82f))
                                    }
                                }
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                if (!isCommitting) {
                                    totalDrag += dragAmount
                                    // Re-evaluate the swipe direction from the CURRENT net drag,
                                    // not just the first movement. If the finger reverses across
                                    // zero mid-gesture, the adjacent pane must switch to the note
                                    // for the new direction — otherwise the pane shows one note
                                    // while the commit (swipeCommitDelta on the final totalDrag)
                                    // navigates to another, "swapping to a different note entirely".
                                    val dir = when {
                                        totalDrag > 8f -> -1
                                        totalDrag < -8f -> 1
                                        else -> 0
                                    }
                                    if (dir != 0 && dir != dragDirection) {
                                        dragDirection = dir
                                        val adj = viewModel.peekAdjacentNote(dir)
                                        hasAdjacent = adj != null
                                        adjacentNote = adj
                                        if (adj != null) {
                                            adjacentTitle = adj.title
                                            adjacentBody = adj.preview  // instant placeholder
                                            adjacentParent = adj.parent
                                            // Load the FULL body and swap it into the pane while
                                            // still dragging, so the incoming note shows complete
                                            // content as it slides in — not just the preview with
                                            // the rest popping in after the animation settles.
                                            coroutineScope.launch {
                                                viewModel.bodyForSwipe(adj.path)?.let { full ->
                                                    if (dragDirection == dir) adjacentBody = full
                                                }
                                            }
                                        }
                                    }
                                    coroutineScope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                                }
                            },
                        )
                    }
            ) {
                // Adjacent pane: frozen preview content throughout drag and commit animation.
                // Content never updates mid-slide — the prefetch ensures the full body is
                // ready the moment navigateReader fires after the animation ends.
                if (hasAdjacent && (dragDirection != 0 || isCommitting)) {
                    val adjX = when {
                        dragDirection < 0 -> offsetX.value - screenWidthPx  // prev enters from left
                        else              -> offsetX.value + screenWidthPx  // next enters from right
                    }
                    RenderView(
                        title = adjacentTitle,
                        body = adjacentBody,
                        noteParentPath = adjacentParent,
                        enableSelection = false,
                        modifier = Modifier.fillMaxSize().offset { IntOffset(adjX.roundToInt(), 0) },
                    )
                }
                // Current note: tracks finger 1:1, slides off screen when committed.
                // After snap the current pane (now at 0) holds the settled final content.
                RenderView(
                    title = state.editingTitle.text,
                    body = state.editingBody.text,
                    noteParentPath = state.editingParent,
                    scrollKey = state.editingPath,
                    modifier = Modifier.fillMaxSize().offset { IntOffset(offsetX.value.roundToInt(), 0) },
                    onWikiLink = { viewModel.openWikiLink(it) },
                    onHashtag = { viewModel.setReaderContext(it) },
                )
            }
        } else {
            TitleField(value = state.editingTitle, onChange = { viewModel.onTitleChange(it) })
            Spacer(Modifier.height(4.dp))
            BodyField(
                value = state.editingBody,
                onChange = { viewModel.onBodyChange(it) },
                modifier = Modifier.weight(1f),
            )
            val currentInNote = remember(state.editingBody.text) {
                AppViewModel.HASHTAG_REGEX
                    .findAll(state.editingBody.text)
                    .map { it.groupValues[1].lowercase() }
                    .toSet()
            }
            if (state.hashtagPickerOpen) {
                HashtagPickerPanel(
                    suggestions = state.hashtagSuggestions,
                    currentInNote = currentInNote,
                    showScoreDetails = state.showHashtagScoreDetails,
                    onTap = { viewModel.toggleHashtag(it) },
                    onPickNew = { viewModel.insertHashtag(it) },
                    onDismiss = { viewModel.closeHashtagPicker() },
                )
            }
            FormatToolbar(
                state = state,
                onApply = { viewModel.format(it) },
                onUndo = { viewModel.undo() },
                onRedo = { viewModel.redo() },
                onHashtag = { viewModel.openHashtagPicker() },
                onInsertImage = {
                    imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                },
            )
        }
    }
}

@Composable
private fun EditorTopBar(
    onBack: () -> Unit,
    mode: EditorMode,
    onToggleMode: () -> Unit,
    readerContext: String?,
    onClearContext: () -> Unit,
    pageNum: Int,
    pageTotal: Int,
    savingHint: String?,
    rating: com.marsglorious.blacknote.data.NoteRating? = null,
    onSetRating: (com.marsglorious.blacknote.data.NoteRating?) -> Unit = {},
) {
    val ratingCycle = com.marsglorious.blacknote.data.NoteRating.entries
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .background(if (mode == EditorMode.RENDER) MdColors.ReaderSurface else MdColors.Surface)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Left: back button
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = MdColors.OnSurface)
        }
        // Center: page numbers + hashtag chip (render mode with active context only)
        if (mode == EditorMode.RENDER && readerContext != null) {
            val chipColor = MdColors.hashtagColor(readerContext)
            val chipShape = RoundedCornerShape(8.dp)
            Row(
                modifier = Modifier.align(Alignment.Center),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Page position: "3 / 12" in two colors to the left of the chip
                if (pageTotal > 0) {
                    Text(
                        "$pageNum",
                        fontSize = 13.sp,
                        color = chipColor,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        " / ",
                        fontSize = 11.sp,
                        color = MdColors.OnSurfaceFaint,
                    )
                    Text(
                        "$pageTotal",
                        fontSize = 13.sp,
                        color = MdColors.OnSurfaceDim,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                // Chip
                Box(
                    Modifier
                        .clip(chipShape)
                        .background(Brush.verticalGradient(listOf(chipColor.copy(alpha = 0.55f), chipColor.copy(alpha = 0.30f))))
                        .border(1.dp, chipColor.copy(alpha = 0.60f), chipShape)
                        .clickable(onClick = onClearContext)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                ) {
                    Text("#$readerContext", fontSize = 13.sp, color = chipColor, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        // Right: saving hint + rating dot + mode toggle
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (savingHint != null) {
                Text(savingHint, fontSize = 12.sp, color = MdColors.OnSurfaceDim)
                Spacer(Modifier.width(8.dp))
            }
            // Tappable rating chip — cycles null→JUNK→LOW→MEDIUM→GOOD→null
            val ratingColor = MdColors.ratingColor(rating)
            val chipShape = RoundedCornerShape(7.dp)
            Box(
                modifier = Modifier
                    .clip(chipShape)
                    .background(
                        if (rating != null)
                            Brush.verticalGradient(
                                listOf(ratingColor.copy(alpha = 0.52f), ratingColor.copy(alpha = 0.28f))
                            )
                        else
                            Brush.verticalGradient(
                                listOf(MdColors.OnSurfaceFaint.copy(alpha = 0.12f), MdColors.OnSurfaceFaint.copy(alpha = 0.06f))
                            )
                    )
                    .border(
                        1.dp,
                        if (rating != null) ratingColor.copy(alpha = 0.55f) else MdColors.OnSurfaceFaint.copy(alpha = 0.25f),
                        chipShape
                    )
                    .clickable {
                        val nextRating = if (rating == null) ratingCycle.first()
                        else ratingCycle.getOrNull(ratingCycle.indexOf(rating) + 1)
                        onSetRating(nextRating)
                    }
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "#${rating?.key ?: "rate"}",
                    fontSize = 11.sp,
                    color = if (rating != null) ratingColor else MdColors.OnSurfaceFaint,
                    fontWeight = if (rating != null) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onToggleMode) {
                Icon(
                    if (mode == EditorMode.EDIT) Icons.Outlined.MenuBook else Icons.Outlined.Edit,
                    contentDescription = if (mode == EditorMode.EDIT) "Preview" else "Edit",
                    tint = MdColors.OnSurface,
                )
            }
        }
    }
}

@Composable
private fun TitleField(value: TextFieldValue, onChange: (TextFieldValue) -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = false,
            textStyle = MaterialTheme.typography.titleLarge.copy(
                fontSize = 28.sp, color = MdColors.OnSurface, fontWeight = FontWeight.SemiBold
            ),
            cursorBrush = SolidColor(MdColors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.testTag("editor_title"),
        )
        if (value.text.isEmpty()) {
            Text(
                "Title",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 28.sp, color = MdColors.OnSurfaceFaint
                ),
            )
        }
    }
}

@Composable
private fun BodyField(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    val styler = remember { MarkdownVisualTransformation() }
    Box(modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .verticalScroll(scroll)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MdColors.OnSurface),
                cursorBrush = SolidColor(MdColors.Accent),
                visualTransformation = styler,
                modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp).testTag("editor_body"),
            )
            if (value.text.isEmpty()) {
                Text(
                    "Start writing in Markdown…",
                    style = MaterialTheme.typography.bodyLarge.copy(color = MdColors.OnSurfaceFaint),
                )
            }
        }
        EditorScrollIndicator(scroll, Modifier.align(Alignment.TopEnd))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HashtagPickerPanel(
    suggestions: List<HashtagSuggestion>,
    currentInNote: Set<String>,
    showScoreDetails: Boolean,
    onTap: (String) -> Unit,
    onPickNew: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var expanded by remember { mutableStateOf(true) }
    var showNewTagInput by remember { mutableStateOf(false) }
    var newTagText by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val halfScreen = (LocalConfiguration.current.screenHeightDp / 2).dp

    LaunchedEffect(showNewTagInput) {
        if (showNewTagInput) { delay(60); focusRequester.requestFocus() }
    }

    Column(Modifier.fillMaxWidth().background(MdColors.SurfaceHi2)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Hashtags",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MdColors.OnSurfaceDim,
                modifier = Modifier.weight(1f),
            )
            if (suggestions.isNotEmpty()) {
                Text("${suggestions.size}", fontSize = 11.sp, color = MdColors.OnSurfaceFaint, modifier = Modifier.padding(end = 2.dp))
            }
            TextButton(
                onClick = { showNewTagInput = !showNewTagInput; if (!showNewTagInput) newTagText = ""; expanded = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("+ new #", fontSize = 11.sp, color = MdColors.Accent, fontWeight = FontWeight.Medium)
            }
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MdColors.OnSurfaceDim,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.Close, "Close hashtag picker", tint = MdColors.OnSurfaceDim, modifier = Modifier.size(18.dp))
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(180)),
            exit = shrinkVertically(tween(150)),
        ) {
            Column {
                HorizontalDivider(color = MdColors.Divider, thickness = 1.dp)

                // Inline new-tag input
                if (showNewTagInput) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MdColors.SurfaceHi)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("#", color = MdColors.Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(4.dp))
                        BasicTextField(
                            value = newTagText,
                            onValueChange = { raw ->
                                newTagText = raw.lowercase()
                                    .filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '/' }
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MdColors.OnSurface),
                            cursorBrush = SolidColor(MdColors.Accent),
                            modifier = Modifier.weight(1f).focusRequester(focusRequester),
                            decorationBox = { inner ->
                                Box {
                                    if (newTagText.isEmpty()) Text("type a tag name…", color = MdColors.OnSurfaceFaint, fontSize = 14.sp)
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.width(6.dp))
                        TextButton(
                            onClick = {
                                val tag = newTagText.trim()
                                if (tag.isNotBlank()) { onPickNew(tag); newTagText = ""; showNewTagInput = false }
                            },
                            enabled = newTagText.isNotBlank(),
                        ) {
                            Text("Add", color = if (newTagText.isNotBlank()) MdColors.Accent else MdColors.OnSurfaceFaint, fontSize = 13.sp)
                        }
                        TextButton(onClick = { newTagText = ""; showNewTagInput = false }) {
                            Text("Cancel", color = MdColors.OnSurfaceDim, fontSize = 12.sp)
                        }
                    }
                    HorizontalDivider(color = MdColors.Divider, thickness = 1.dp)
                }

                if (suggestions.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(72.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "No hashtags yet — tap \"+ new #\" to create one",
                            fontSize = 12.sp,
                            color = MdColors.OnSurfaceDim,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 24.dp),
                        )
                    }
                } else {
                    val chipScroll = rememberScrollState()
                    Box(Modifier.fillMaxWidth().heightIn(max = halfScreen)) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth().verticalScroll(chipScroll).padding(6.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Glowing (in-note) chips come first so they're always visible at the top
                            for (s in suggestions.filter { it.tag.lowercase() in currentInNote }) {
                                HashtagChip(s, showScoreDetails, isActive = true, onTap = onTap)
                            }
                            for (s in suggestions.filter { it.tag.lowercase() !in currentInNote }) {
                                HashtagChip(s, showScoreDetails, isActive = false, onTap = onTap)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HashtagChip(
    s: HashtagSuggestion,
    showScoreDetails: Boolean,
    isActive: Boolean,
    onTap: (String) -> Unit,
) {
    val color = MdColors.hashtagColor(s.tag)
    val shape = RoundedCornerShape(10.dp)
    val bgTop = if (isActive) color else color.copy(alpha = 0.22f)
    val bgBot = if (isActive) color.copy(alpha = 0.80f) else color.copy(alpha = 0.12f)
    val borderColor = if (isActive) color else color.copy(alpha = 0.35f)
    val borderWidth = if (isActive) 2.dp else 1.dp
    val textColor = if (isActive) MdColors.Background else color.copy(alpha = 0.70f)
    val subColor = if (isActive) MdColors.Background.copy(alpha = 0.80f) else color.copy(alpha = 0.50f)
    Box(
        Modifier
            .clip(shape)
            .background(Brush.verticalGradient(listOf(bgTop, bgBot)))
            .border(borderWidth, borderColor, shape)
            .clickable { onTap(s.tag) }
            .padding(horizontal = 6.dp, vertical = 3.dp),
    ) {
        Column {
            Text("#${s.tag}", color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "${s.noteCount} ${if (s.noteCount == 1) "note" else "notes"}  ·  ★${s.score}",
                color = subColor,
                fontSize = 9.sp,
            )
            if (showScoreDetails) {
                Spacer(Modifier.height(4.dp))
                HorizontalDivider(color = borderColor.copy(alpha = 0.25f), thickness = 1.dp)
                Spacer(Modifier.height(3.dp))
                ScoreRow("mentions", s.scoreMentions, "Tag words (or synonyms) found in this note — title hits count 5×, body 1×", color)
                ScoreRow("overlap", s.scoreOverlap, "Rare words this note shares with tagged notes — uncommon words count more than common ones", color)
                ScoreRow("length", s.scoreLength, "How close this note's length is to the tag group's average", color)
                ScoreRow("group", s.scoreGroup, "Popularity on a log scale — minor boost for commonly used tags", color)
                ScoreRow("recency", s.scoreRecency, "How recently any note was tagged with it — decays to 0 over 30 days", color)
            }
        }
    }
}

@Composable
private fun ScoreRow(label: String, value: Int, description: String, color: androidx.compose.ui.graphics.Color) {
    Column(Modifier.padding(bottom = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                fontSize = 9.sp,
                color = color.copy(alpha = 0.60f),
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.width(52.dp),
            )
            Text(
                "+$value",
                fontSize = 9.sp,
                color = color.copy(alpha = 0.85f),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            )
        }
        Text(
            description,
            fontSize = 8.sp,
            color = color.copy(alpha = 0.48f),
            fontStyle = FontStyle.Italic,
        )
    }
}

@Composable
private fun EditorScrollIndicator(scroll: ScrollState, modifier: Modifier) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(scroll.value) {
        alpha.animateTo(1f, tween(80))
        delay(1200.milliseconds)
        alpha.animateTo(0f, tween(360))
    }
    if (scroll.maxValue > 0) {
        BoxWithConstraints(modifier.width(14.dp).fillMaxHeight()) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val viewportPx = constraints.maxHeight.toFloat()
            val contentPx = viewportPx + scroll.maxValue
            val minThumbPx = with(density) { 40.dp.toPx() }
            val thumbPx = (viewportPx * viewportPx / contentPx).coerceAtLeast(minThumbPx)
            val thumbY = (scroll.value.toFloat() / scroll.maxValue) * (viewportPx - thumbPx)
            Box(
                Modifier
                    .offset { IntOffset(0, thumbY.toInt()) }
                    .width(5.dp)
                    .height(with(density) { thumbPx.toDp() })
                    .clip(RoundedCornerShape(50))
                    .background(MdColors.OnSurfaceDim.copy(alpha = alpha.value * 0.95f))
                    .align(Alignment.TopEnd)
            )
        }
    }
}
