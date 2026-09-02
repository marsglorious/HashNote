package com.marsglorious.blacknote.ui.editor

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marsglorious.blacknote.ui.theme.MdColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// Matches a line consisting entirely of one or more hashtag tokens — these are
// organisational metadata (ratings, topic tags) that shouldn't appear in reader mode.
private val metadataLineRegex = Regex("""^\s*(#[a-zA-Z][a-zA-Z0-9_\-/]*\s*)+$""")

private fun stripMetadataLines(body: String): String =
    body.lines()
        .filterNot { metadataLineRegex.matches(it) }
        .joinToString("\n")
        .trimEnd()

@Composable
fun RenderView(
    title: String,
    body: String,
    noteParentPath: String = "",
    modifier: Modifier = Modifier,
    onWikiLink: ((String) -> Unit)? = null,
    onHashtag: ((String) -> Unit)? = null,
    scrollKey: Any? = null,
    hideMetadata: Boolean = false,
) {
    val scroll = rememberScrollState()
    LaunchedEffect(scrollKey) { scroll.scrollTo(0) }
    val displayBody = if (hideMetadata) remember(body) { stripMetadataLines(body) } else body
    val blocks = remember(displayBody, onWikiLink, onHashtag) { splitIntoBlocks(displayBody) }
    SelectionContainer {
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .verticalScroll(scroll)
    ) {
        Column {
            if (title.isNotBlank()) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 28.sp, color = MdColors.OnSurface, fontWeight = FontWeight.SemiBold,
                    ),
                )
                Spacer(Modifier.height(12.dp))
            }
            for (block in blocks) {
                when (block) {
                    is RenderBlock.Prose -> {
                        val styled = remember(block.text) { renderMarkdown(block.text, onWikiLink, onHashtag) }
                        Text(
                            styled,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                color = MdColors.OnSurface, lineHeight = 24.sp,
                            ),
                        )
                    }
                    is RenderBlock.MdImage -> {
                        val absPath = remember(block.path, noteParentPath) {
                            if (noteParentPath.isNotEmpty()) File(noteParentPath, block.path).absolutePath
                            else block.path
                        }
                        EmbeddedImage(absPath, block.alt)
                    }
                    is RenderBlock.Table -> TableBlock(block)
                }
            }
        }
    }
    } // SelectionContainer
}

@Composable
private fun TableBlock(table: RenderBlock.Table) {
    val borderColor = MdColors.OnSurfaceFaint.copy(alpha = 0.25f)
    val headerBg = MdColors.SurfaceHi2
    val shape = RoundedCornerShape(6.dp)
    val colCount = maxOf(table.headers.size, table.rows.maxOfOrNull { it.size } ?: 0)
    if (colCount == 0) return
    val hasHeader = table.headers.isNotEmpty()

    // Pre-render all cell text once per table change
    val (headerTexts, rowTexts) = remember(table) {
        val h = List(colCount) { col -> renderMarkdown(table.headers.getOrElse(col) { "" }) }
        val r = table.rows.map { row -> List(colCount) { col -> renderMarkdown(row.getOrElse(col) { "" }) } }
        Pair(h, r)
    }

    Spacer(Modifier.height(8.dp))
    // Column-major layout: each Column uses IntrinsicSize.Max so every cell in
    // a column widens to match the widest cell in that column.
    Box(
        Modifier
            .horizontalScroll(rememberScrollState())
            .border(1.dp, borderColor, shape)
            .clip(shape)
    ) {
        Row {
            for (col in 0 until colCount) {
                if (col > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(borderColor))
                Column(Modifier.width(IntrinsicSize.Max)) {
                    if (hasHeader) {
                        Text(
                            headerTexts[col],
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(headerBg)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = MdColors.OnSurface,
                        )
                        HorizontalDivider(color = borderColor, thickness = 1.dp)
                    }
                    rowTexts.forEachIndexed { rowIdx, row ->
                        if (rowIdx > 0) HorizontalDivider(color = borderColor, thickness = 1.dp)
                        Text(
                            row[col],
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            fontSize = 13.sp,
                            color = MdColors.OnSurface,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun EmbeddedImage(absolutePath: String, alt: String) {
    val bitmap by produceState<ImageBitmap?>(null, absolutePath) {
        value = withContext(Dispatchers.IO) { decodeBitmap(absolutePath) }
    }
    bitmap?.let { bmp ->
        Spacer(Modifier.height(6.dp))
        Image(
            bitmap = bmp,
            contentDescription = alt.ifEmpty { null },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.FillWidth,
        )
        Spacer(Modifier.height(6.dp))
    }
}

private fun decodeBitmap(path: String): ImageBitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, opts)
    if (opts.outWidth <= 0) return null
    var sample = 1
    while (opts.outWidth / sample > 1440) sample *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?.asImageBitmap()
}
