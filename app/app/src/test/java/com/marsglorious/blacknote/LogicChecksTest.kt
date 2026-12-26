package com.marsglorious.blacknote

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.blacknote.data.FileStore
import com.marsglorious.blacknote.data.FolderInfo
import com.marsglorious.blacknote.data.LengthTags
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.NoteMeta
import com.marsglorious.blacknote.data.NoteRating
import com.marsglorious.blacknote.data.applyRatingToBody
import com.marsglorious.blacknote.data.extractMeta
import com.marsglorious.blacknote.data.fileCreationMillis
import com.marsglorious.blacknote.data.foldersFromNotes
import com.marsglorious.blacknote.data.resolveCreatedMillis
import com.marsglorious.blacknote.data.safUriToFilePath
import com.marsglorious.blacknote.data.sanitizeFileName
import com.marsglorious.blacknote.data.searchNotes
import com.marsglorious.blacknote.data.stableDisplayDesc
import com.marsglorious.blacknote.data.titleFromFileName
import com.marsglorious.blacknote.ui.editor.RenderBlock
import com.marsglorious.blacknote.ui.editor.splitIntoBlocks
import com.marsglorious.blacknote.ui.editor.swipeCommitDelta
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.SortMode
import com.marsglorious.blacknote.viewmodel.mergeWalkNote
import com.marsglorious.blacknote.viewmodel.noteComparator
import com.marsglorious.blacknote.viewmodel.noteNeedsEnrichment
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pure-logic checks that used to live in the debug-only SelfTest object (never wired to a
 * screen). Moved here as ordinary JVM tests. Checks already covered by other unit tests
 * (sorting, SAF paths, file names, swipe, length tags, folders) were dropped as duplicates.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogicChecksTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    /** Meta: title from YAML frontmatter */
    @Test fun metaTitleFromYAMLFrontmatter() {
        val m = meta("---\ntitle: My Note\n---\nBody.")
        expect("My Note", m.title)
    }

    /** Meta: tags array from frontmatter (sorted) */
    @Test fun metaTagsArrayFromFrontmatterSorted() {
        val m = meta("---\ntags: [kotlin, android, ui]\n---\nBody.")
        expect(listOf("android", "kotlin", "ui"), m.tags)
    }

    /** Meta: label from frontmatter */
    @Test fun metaLabelFromFrontmatter() {
        val m = meta("---\nlabel: Work\n---\nBody.")
        expect("Work", m.label)
    }

    /** Meta: source field used as label when no explicit label */
    @Test fun metaSourceFieldUsedAsLabelWhenNoExplicitLabel() {
        val m = meta("---\nsource: web\n---\nBody.")
        expect("web", m.label)
    }

    /** Meta: explicit label wins over source */
    @Test fun metaExplicitLabelWinsOverSource() {
        val m = meta("---\nlabel: Mine\nsource: web\n---\nBody.")
        expect("Mine", m.label)
    }

    /** Meta: created date 2024-01-15 → correct epoch millis */
    @Test fun metaCreatedDate20240115CorrectEpochMillis() {
        val m = meta("---\ncreated: 2024-01-15\n---\nBody.")
        // 2024-01-15 UTC midnight = 1705276800000 ms
        expect(1705276800000L, m.createdMillis)
    }

    /** Meta: created date 2014-07-31 → correct epoch millis */
    @Test fun metaCreatedDate20140731CorrectEpochMillis() {
        val m = meta("---\ncreated: 2014-07-31\nmodified: 2014-07-31\nsource: google-keep\n---\nBody.")
        // 2014-07-31 UTC midnight = 1406764800000 ms
        expect(1406764800000L, m.createdMillis)
    }

    /** Meta: invalid date ignored (createdMillis stays 0) */
    @Test fun metaInvalidDateIgnoredCreatedMillisStays0() {
        val m = meta("---\ncreated: not-a-date\n---\nBody.")
        expect(0L, m.createdMillis)
    }

    /** mergeWalkNote: restores createdMillis from cache (the bug that kept shipping) */
    @Test fun mergeWalkNoteRestoresCreatedMillisFromCacheTheBugThatKeptShipping() {
        // Exact scenario that broke: walk produces 0, cache has frontmatter value.
        val mtime = 9_000_000L
        val fresh  = Note("/a.md", "/", "T", "",        mtime, 0L,            emptyList(), null)
        val cached = Note("/a.md", "/", "T", "preview", mtime, 1406764800000L, emptyList(), null)
        val merged = mergeWalkNote(fresh, cached)
        expect(1406764800000L, merged.createdMillis) // was 0L before the fix
    }

    /** mergeWalkNote: restores preview, tags, label from cache */
    @Test fun mergeWalkNoteRestoresPreviewTagsLabelFromCache() {
        val mtime = 9_000_000L
        val fresh  = Note("/a.md", "/", "T", "",        mtime, 0L, emptyList(),        null)
        val cached = Note("/a.md", "/", "T", "preview", mtime, 0L, listOf("kotlin"), "Work")
        val merged = mergeWalkNote(fresh, cached)
        expect("preview",       merged.preview)
        expect(listOf("kotlin"), merged.tags)
        expect("Work",          merged.label)
    }

    /** mergeWalkNote: null cache returns fresh note unchanged */
    @Test fun mergeWalkNoteNullCacheReturnsFreshNoteUnchanged() {
        val fresh = Note("/new.md", "/", "T", "", 5000L, 0L, emptyList(), null)
        expect(fresh, mergeWalkNote(fresh, null))
    }

    /** mergeWalkNote: fresh createdMillis kept when cached has 0 */
    @Test fun mergeWalkNoteFreshCreatedMillisKeptWhenCachedHas0() {
        val fresh  = Note("/a.md", "/", "T", "",        5000L, 3000L, emptyList(), null)
        val cached = Note("/a.md", "/", "T", "preview", 5000L, 0L,    emptyList(), null)
        expect(3000L, mergeWalkNote(fresh, cached).createdMillis)
    }

    /** noteNeedsEnrichment: empty preview → needs enrichment */
    @Test fun noteNeedsEnrichmentEmptyPreviewNeedsEnrichment() {
        val note = Note("/a.md", "/", "T", "", 5000L, 1406764800000L, emptyList(), null)
        require(noteNeedsEnrichment(note)) { "empty preview must trigger enrichment" }
    }

    /** noteNeedsEnrichment: preview present + createdMillis=0 → needs enrichment (the bug) */
    @Test fun noteNeedsEnrichmentPreviewPresentCreatedMillis0NeedsEnrichmentTheBug() {
        // Old filter was `preview.isEmpty()` only — this note would have been SKIPPED,
        // permanently showing the wrong date. The fixed filter catches it.
        val staleNote = Note("/a.md", "/", "T", "some preview", 5000L, 0L, emptyList(), null)
        require(noteNeedsEnrichment(staleNote)) { "createdMillis=0 must trigger enrichment even with preview" }
    }

    /** noteNeedsEnrichment: preview present + createdMillis>0 → skip enrichment */
    @Test fun noteNeedsEnrichmentPreviewPresentCreatedMillis0SkipEnrichment() {
        val goodNote = Note("/a.md", "/", "T", "preview", 5000L, 1406764800000L, emptyList(), null)
        require(!noteNeedsEnrichment(goodNote)) { "fully populated note must not be re-enriched" }
    }

    /** resolveCreatedMillis: frontmatter wins over everything */
    @Test fun resolveCreatedMillisFrontmatterWinsOverEverything() {
        val meta = 1406764800000L // 2014-07-31 UTC
        val existing = 9_000_000L
        val result = resolveCreatedMillis(meta, existing, "/nonexistent.md")
        expect(meta, result)
    }

    /** resolveCreatedMillis: existingCreated wins when metaCreated=0 (the write() bug) */
    @Test fun resolveCreatedMillisExistingCreatedWinsWhenMetaCreated0TheWriteBug() {
        // This is the exact scenario that wrote() was getting wrong:
        // note has no frontmatter date, but we already knew the birth time from a previous enrich.
        // Without existingCreatedMillis parameter the value was silently discarded.
        val existing = 1_600_000_000_000L
        val result = resolveCreatedMillis(0L, existing, "/nonexistent.md")
        expect(existing, result)
    }

    /** resolveCreatedMillis: rename scenario — stored value wins over fileCreationMillis */
    @Test fun resolveCreatedMillisRenameScenarioStoredValueWinsOverFileCreationMillis() {
        // Exact bug: renameToMatchTitle called resolveCreatedMillis(meta.createdMillis, 0L, newPath)
        // instead of resolveCreatedMillis(meta.createdMillis, existingCreated, newPath).
        // With 0L, a note without frontmatter always fell through to fileCreationMillis,
        // which on many devices returns mtime — so editing+renaming in the same session
        // reset the displayed date to the edit time.
        val dir = java.io.File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = java.io.File(dir, "rename-${System.nanoTime()}.md").also { it.writeText("Body.") }
        try {
            val storedCreated = 1_406_764_800_000L // 2014-07-31: older than any test file
            val meta = extractMeta(f.absolutePath, dir.absolutePath, f.name, f.readText(), f.lastModified())
            expect(0L, meta.createdMillis) // no frontmatter

            // Bug path: existingCreated passed as 0 → falls to fileCreationMillis (may be mtime)
            val viaFilesystem = resolveCreatedMillis(meta.createdMillis, 0L, f.absolutePath)
            require(viaFilesystem != storedCreated) { "file btime must differ from 2014 sentinel" }

            // Fixed path: existingCreated from in-memory tree → storedCreated wins
            val withFix = resolveCreatedMillis(meta.createdMillis, storedCreated, f.absolutePath)
            expect(storedCreated, withFix)
        } finally { f.delete() }
    }

    /** resolveCreatedMillis: falls back to file birth time when both are 0 */
    @Test fun resolveCreatedMillisFallsBackToFileBirthTimeWhenBothAre0() {
        val dir = java.io.File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = java.io.File(dir, "resolve-${System.nanoTime()}.md").also { it.writeText("plain") }
        try {
            val result = resolveCreatedMillis(0L, 0L, f.absolutePath)
            require(result > 0L) { "expected birth time > 0, got $result" }
            require(result <= f.lastModified()) { "birth time $result > mtime ${f.lastModified()}" }
        } finally { f.delete() }
    }

    /** displayMillis: uses createdMillis when > 0 */
    @Test fun displayMillisUsesCreatedMillisWhen0() {
        val note = Note("/a.md", "/", "T", "", modifiedMillis = 9000L, createdMillis = 1000L, emptyList(), null)
        expect(1000L, note.displayMillis)
    }

    /** displayMillis: falls back to modifiedMillis when createdMillis is 0 */
    @Test fun displayMillisFallsBackToModifiedMillisWhenCreatedMillisIs0() {
        val note = Note("/a.md", "/", "T", "", modifiedMillis = 9000L, createdMillis = 0L, emptyList(), null)
        expect(9000L, note.displayMillis)
    }

    /** File I/O: fileCreationMillis ≤ lastModified (birth time invariant) */
    @Test fun fileIOFileCreationMillisLastModifiedBirthTimeInvariant() {
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = File(dir, "btime-${System.nanoTime()}.md").also { it.writeText("created") }
        try {
            val btime = fileCreationMillis(f)
            val mtime = f.lastModified()
            require(btime > 0L) { "birth time should be > 0, got $btime" }
            require(btime <= mtime) { "birth time $btime > mtime $mtime — invariant violated" }
        } finally { f.delete() }
    }

    /** File I/O: fileCreationMillis < lastModified after write (birth ≤ mtime) */
    @Test fun fileIOFileCreationMillisLastModifiedAfterWriteBirthMtime() {
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = File(dir, "btime2-${System.nanoTime()}.md").also { it.writeText("v1") }
        try {
            Thread.sleep(50)
            f.writeText("v2") // updates mtime but not btime
            val btime = fileCreationMillis(f)
            val mtime = f.lastModified()
            require(btime <= mtime) { "birth time $btime > mtime $mtime after write" }
        } finally { f.delete() }
    }

    /** Enrich pipeline: frontmatter created date survives full walk→enrich cycle */
    @Test fun enrichPipelineFrontmatterCreatedDateSurvivesFullWalkEnrichCycle() {
        // Simulate the full pipeline for a Google Keep import note.
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val content = "---\ncreated: 2014-07-31\nmodified: 2014-07-31\nsource: google-keep\n---\nBody text."
        val f = File(dir, "keep-${System.nanoTime()}.md").also { it.writeText(content) }
        try {
            val mtime = f.lastModified()
            // Step 1: walk produces createdMillis=0
            val walkNote = Note(f.absolutePath, dir.absolutePath, "keep", "", mtime, 0L, emptyList(), null)
            expect(0L, walkNote.createdMillis)
            // Step 2: extractMeta finds the frontmatter date
            val m = extractMeta(f.absolutePath, dir.absolutePath, f.name, content, mtime)
            expect(1406764800000L, m.createdMillis)
            // Step 3: effectiveCreated = frontmatter value (not birth time fallback)
            val effectiveCreated = if (m.createdMillis > 0L) m.createdMillis else fileCreationMillis(f)
            expect(1406764800000L, effectiveCreated)
            // Step 4: enriched note has correct createdMillis
            val enrichedNote = Note.fromMeta(m).copy(createdMillis = effectiveCreated)
            expect(1406764800000L, enrichedNote.createdMillis)
            expect(1406764800000L, enrichedNote.displayMillis)
            // Step 5: it's a midnight-UTC value → date-only display format
            require(effectiveCreated % 86_400_000L == 0L) { "expected midnight-UTC value for date-only format" }
        } finally { f.delete() }
    }

    /** Enrich pipeline: no-frontmatter note uses file birth time */
    @Test fun enrichPipelineNoFrontmatterNoteUsesFileBirthTime() {
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = File(dir, "plain-${System.nanoTime()}.md").also { it.writeText("Just a plain note.") }
        try {
            val mtime = f.lastModified()
            val walkNote = Note(f.absolutePath, dir.absolutePath, "plain", "", mtime, 0L, emptyList(), null)
            val m = extractMeta(f.absolutePath, dir.absolutePath, f.name, f.readText(), mtime)
            expect(0L, m.createdMillis)
            val effectiveCreated = if (m.createdMillis > 0L) m.createdMillis else fileCreationMillis(f)
            require(effectiveCreated > 0L) { "expected birth time > 0, got $effectiveCreated" }
            require(effectiveCreated <= mtime) { "birth time $effectiveCreated > mtime $mtime" }
        } finally { f.delete() }
    }

    /** Meta: heading used as title when no frontmatter */
    @Test fun metaHeadingUsedAsTitleWhenNoFrontmatter() {
        val m = meta("# My Heading\n\nBody text.")
        expect("My Heading", m.title)
    }

    /** Meta: first non-empty line used as title fallback */
    @Test fun metaFirstNonEmptyLineUsedAsTitleFallback() {
        val m = meta("\nJust a plain line\nMore text.")
        expect("Just a plain line", m.title)
    }

    /** Meta: filename used when body is blank */
    @Test fun metaFilenameUsedWhenBodyIsBlank() {
        val m = extractMeta("/groceries.md", "/", "groceries.md", "", 0L)
        expect("groceries", m.title)
    }

    /** Meta: hashtags extracted from body */
    @Test fun metaHashtagsExtractedFromBody() {
        val m = meta("Body with #kotlin and #android-dev tags.")
        require("kotlin" in m.tags) { "missing 'kotlin' in ${m.tags}" }
        require("android-dev" in m.tags) { "missing 'android-dev' in ${m.tags}" }
    }

    /** Meta: hashtags NOT extracted from headings */
    @Test fun metaHashtagsNOTExtractedFromHeadings() {
        val m = meta("# Heading #not-a-tag\n\nBody with #real-tag.")
        require("real-tag" in m.tags) { "expected 'real-tag'" }
        require("not-a-tag" !in m.tags) { "heading hashtag should be excluded" }
    }

    /** Meta: pure-number hashtags ignored */
    @Test fun metaPureNumberHashtagsIgnored() {
        val m = meta("Issue #123 and #feature-1 tag.")
        require("123" !in m.tags) { "pure-number '#123' should be ignored" }
        require("feature-1" in m.tags) { "expected 'feature-1'" }
    }

    /** Meta: preview excludes frontmatter block and headings */
    @Test fun metaPreviewExcludesFrontmatterBlockAndHeadings() {
        val m = meta("---\ntitle: T\n---\n# Heading\n\nReal preview content.")
        require("---" !in m.preview) { "frontmatter leaked into preview" }
        require("Heading" !in m.preview) { "heading in preview: ${m.preview}" }
        require("Real preview content" in m.preview) { "preview missing body: ${m.preview}" }
    }

    /** Meta: frontmatter tags merged with body hashtags (deduplicated) */
    @Test fun metaFrontmatterTagsMergedWithBodyHashtagsDeduplicated() {
        val m = meta("---\ntags: [kotlin]\n---\nBody #kotlin and #android.")
        expect(listOf("android", "kotlin"), m.tags) // sorted, deduped
    }

    /** Search: title hit ranks above preview hit */
    @Test fun searchTitleHitRanksAbovePreviewHit() {
        val titleNote = nm("/t.md", title = "kotlin tips", preview = "")
        val previewNote = nm("/p.md", title = "misc", preview = "about kotlin")
        val results = searchNotes(listOf(titleNote, previewNote), "kotlin", 10u)
        expect("/t.md", results.first().path)
    }

    /** Search: label hit ranks above preview hit */
    @Test fun searchLabelHitRanksAbovePreviewHit() {
        val labelNote = nm("/l.md", title = "note", label = "kotlin")
        val previewNote = nm("/p.md", title = "other", preview = "kotlin tips")
        val results = searchNotes(listOf(previewNote, labelNote), "kotlin", 10u)
        expect("/l.md", results.first().path)
    }

    /** Search: empty query returns all notes newest first */
    @Test fun searchEmptyQueryReturnsAllNotesNewestFirst() {
        val notes = listOf(nm("/a.md", mtime = 1000), nm("/b.md", mtime = 3000), nm("/c.md", mtime = 2000))
        val got = searchNotes(notes, "", 10u).map { it.path }
        expect(listOf("/b.md", "/c.md", "/a.md"), got)
    }

    /** Search: no match returns empty list */
    @Test fun searchNoMatchReturnsEmptyList() {
        val notes = listOf(nm("/a.md", title = "hello", preview = "world"))
        require(searchNotes(notes, "xyzzy", 10u).isEmpty()) { "expected no results" }
    }

    /** Search: limit respected */
    @Test fun searchLimitRespected() {
        val notes = (1..20).map { nm("/$it.md", title = "note $it") }
        val results = searchNotes(notes, "note", 5u)
        require(results.size == 5) { "expected 5 results, got ${results.size}" }
    }

    /** File I/O: write then read round-trips (real disk) */
    @Test fun fileIOWriteThenReadRoundTripsRealDisk() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = File(dir, "roundtrip.md")
        val body = "# Hello\n\nunicode ☕ 日記\n"
        try {
            require(fs.writeText(f.absolutePath, body)) { "writeText returned false" }
            expect(body, fs.readText(f.absolutePath))
        } finally { f.delete() }
    }

    /** File I/O: read of a missing file is safe (null / empty) */
    @Test fun fileIOReadOfAMissingFileIsSafeNullEmpty() {
        val fs = FileStore(ctx)
        val ghost = File(ctx.cacheDir, "does-not-exist-${System.nanoTime()}.md").absolutePath
        require(fs.readTextOrNull(ghost) == null) { "expected null for missing file" }
        expect("", fs.readText(ghost))
    }

    /** File I/O: rename file */
    @Test fun fileIORenameFile() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val src = File(dir, "rename-src-${System.nanoTime()}.md").also { it.writeText("hi") }
        try {
            val renamed = fs.renameFile(src, "renamed-${System.nanoTime()}.md")
            require(renamed != null) { "renameFile returned null" }
            require(renamed.exists()) { "renamed file missing" }
            require(!src.exists()) { "original still exists after rename" }
            renamed.delete()
        } finally { src.delete() }
    }

    /** File I/O: move file to subdirectory */
    @Test fun fileIOMoveFileToSubdirectory() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val src = File(dir, "move-${System.nanoTime()}.md").also { it.writeText("move me") }
        val dest = File(dir, "subdir-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val moved = fs.moveFile(src, dest)
            require(moved != null) { "moveFile returned null" }
            require(moved.exists()) { "moved file doesn't exist at dest" }
            require(!src.exists()) { "source still exists after move" }
            expect("move me", moved.readText())
        } finally { src.delete(); dest.deleteRecursively() }
    }

    /** File I/O: copy preserves content, source intact */
    @Test fun fileIOCopyPreservesContentSourceIntact() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val src = File(dir, "copy-src-${System.nanoTime()}.md").also { it.writeText("copied ☕") }
        val dest = File(dir, "copy-dest-${System.nanoTime()}").also { it.mkdirs() }
        try {
            val copied = fs.copyFile(src, dest)
            require(copied != null) { "copyFile returned null" }
            require(src.exists()) { "source removed after copy" }
            expect("copied ☕", copied.readText())
        } finally { src.delete(); dest.deleteRecursively() }
    }

    /** File I/O: createMarkdown produces .md file */
    @Test fun fileIOCreateMarkdownProducesMdFile() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = fs.createMarkdown(dir, "TestNote")
        try {
            require(f != null) { "createMarkdown returned null" }
            require(f.exists()) { "created file doesn't exist" }
            require(f.name.endsWith(".md")) { "wrong extension: ${f.name}" }
        } finally { f?.delete() }
    }

    /** Quote: straight quotes + hyphen detected */
    @Test fun quoteStraightQuotesHyphenDetected() {
        val tags = AppViewModel.detectQuoteTags("\"Be the change you wish to see in the world\" - Mahatma Gandhi")
        require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
        require("quote" in tags) { "missing #quote, got: $tags" }
    }

    /** Quote: curly quotes + hyphen detected */
    @Test fun quoteCurlyQuotesHyphenDetected() {
        val lq = 0x201c.toChar(); val rq = 0x201d.toChar()
        val body = "${lq}Be the change you wish to see in the world${rq} - Mahatma Gandhi"
        val tags = AppViewModel.detectQuoteTags(body)
        require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
        require("quote" in tags) { "missing #quote, got: $tags" }
    }

    /** Quote: em-dash separator detected */
    @Test fun quoteEmDashSeparatorDetected() {
        val em = 0x2014.toChar()
        val body = "\"Be the change you wish to see in the world\" ${em} Noam Chomsky"
        val tags = AppViewModel.detectQuoteTags(body)
        require("NoamChomsky" in tags) { "missing author tag, got: $tags" }
    }

    /** Quote: newline between closing quote and dash */
    @Test fun quoteNewlineBetweenClosingQuoteAndDash() {
        val body = "\"Be the change you wish to see in the world\"\n- Mahatma Gandhi"
        val tags = AppViewModel.detectQuoteTags(body)
        require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
    }

    /** Quote: short quote detected (our dog - Einstein) */
    @Test fun quoteShortQuoteDetectedOurDogEinstein() {
        val tags = AppViewModel.detectQuoteTags("\"our dog\" - Albert Einstein")
        require("AlbertEinstein" in tags) { "missing author tag, got: $tags" }
        require("quote" in tags) { "missing #quote, got: $tags" }
    }

    /** Quote: single-char quote not detected */
    @Test fun quoteSingleCharQuoteNotDetected() {
        val tags = AppViewModel.detectQuoteTags("\"x\" - Someone")
        require(tags.isEmpty()) { "1-char quote should produce no tags, got: $tags" }
    }

    /** Quote: lowercase-only attribution not detected */
    @Test fun quoteLowercaseOnlyAttributionNotDetected() {
        val tags = AppViewModel.detectQuoteTags("\"Be the change you wish to see in the world\" - mahatma gandhi")
        require(tags.isEmpty()) { "lowercase author should produce no tags, got: $tags" }
    }

    /** Quote: no attribution produces no tags */
    @Test fun quoteNoAttributionProducesNoTags() {
        val tags = AppViewModel.detectQuoteTags("Just a regular note with no quotes.")
        require(tags.isEmpty()) { "no attribution should produce no tags, got: $tags" }
    }

    /** Quote: single-name author */
    @Test fun quoteSingleNameAuthor() {
        val tags = AppViewModel.detectQuoteTags("\"Do not go gentle into that good night\" - Dylan")
        require("Dylan" in tags) { "missing single-word author tag, got: $tags" }
    }

    /** Quote: author tag is CamelCase joined words */
    @Test fun quoteAuthorTagIsCamelCaseJoinedWords() {
        val tags = AppViewModel.detectQuoteTags("\"Knowledge is power and you need power\" - Francis Bacon")
        require("FrancisBacon" in tags) { "expected 'FrancisBacon', got: $tags" }
    }

    /** File I/O: delete file */
    @Test fun fileIODeleteFile() {
        val fs = FileStore(ctx)
        val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
        val f = File(dir, "delete-me-${System.nanoTime()}.md").also { it.writeText("bye") }
        require(fs.deleteFile(f.absolutePath)) { "deleteFile returned false" }
        require(!f.exists()) { "file still exists after delete" }
    }

    /** Rating: applyRatingToBody appends rating to plain body */
    @Test fun ratingApplyRatingToBodyAppendsRatingToPlainBody() {
        val result = applyRatingToBody("Some content", NoteRating.GOOD)
        expect("Some content\n\n#good", result)
    }

    /** Rating: applyRatingToBody on empty body produces bare hashtag */
    @Test fun ratingApplyRatingToBodyOnEmptyBodyProducesBareHashtag() {
        expect("#junk", applyRatingToBody("", NoteRating.JUNK))
    }

    /** Rating: applyRatingToBody null removes existing standalone rating */
    @Test fun ratingApplyRatingToBodyNullRemovesExistingStandaloneRating() {
        val result = applyRatingToBody("Note body\n\n#good", null)
        require(!result.contains("#good")) { "standalone rating not removed: '$result'" }
        expect("Note body", result)
    }

    /** Rating: applyRatingToBody null removes inline rating token */
    @Test fun ratingApplyRatingToBodyNullRemovesInlineRatingToken() {
        val result = applyRatingToBody("Note with #good inline", null)
        require(!result.contains("#good")) { "inline rating not removed: '$result'" }
    }

    /** Rating: applyRatingToBody case-insensitive removal (#GOOD, #Good) */
    @Test fun ratingApplyRatingToBodyCaseInsensitiveRemovalGOODGood() {
        expect("Body", applyRatingToBody("Body\n\n#GOOD", null))
        expect("Body", applyRatingToBody("Body\n\n#Good", null))
    }

    /** Rating: applyRatingToBody replaces existing rating */
    @Test fun ratingApplyRatingToBodyReplacesExistingRating() {
        val result = applyRatingToBody("Body\n\n#low", NoteRating.GOOD)
        require(!result.contains("#low")) { "old rating #low not removed: '$result'" }
        require(result.endsWith("#good")) { "new rating #good not at end: '$result'" }
    }

    /** Rating: applyRatingToBody does not treat #goodstuff as a rating */
    @Test fun ratingApplyRatingToBodyDoesNotTreatGoodstuffAsARating() {
        val body = "Check #goodstuff here"
        val result = applyRatingToBody(body, null)
        expect(body, result) // word-boundary: #goodstuff must survive
    }

    /** Rating: NoteRating.fromKey is case-insensitive */
    @Test fun ratingNoteRatingFromKeyIsCaseInsensitive() {
        expect(NoteRating.GOOD, NoteRating.fromKey("GOOD"))
        expect(NoteRating.GOOD, NoteRating.fromKey("Good"))
        expect(NoteRating.MEDIUM, NoteRating.fromKey("MEDIUM"))
    }

    /** Table: splitIntoBlocks parses simple table */
    @Test fun tableSplitIntoBlocksParsesSimpleTable() {
        val md = "| A | B |\n|---|---|\n| 1 | 2 |"
        val blocks = splitIntoBlocks(md)
        require(blocks.size == 1) { "expected 1 block, got ${blocks.size}: $blocks" }
        val t = blocks[0] as? RenderBlock.Table ?: error("expected Table, got ${blocks[0]}")
        expect(listOf("A", "B"), t.headers)
        expect(listOf(listOf("1", "2")), t.rows)
    }

    /** Table: splitIntoBlocks handles prose before and after table */
    @Test fun tableSplitIntoBlocksHandlesProseBeforeAndAfterTable() {
        val md = "Before\n| A | B |\n|---|---|\n| 1 | 2 |\nAfter"
        val blocks = splitIntoBlocks(md)
        require(blocks.size == 3) { "expected 3 blocks, got ${blocks.size}" }
        require(blocks[0] is RenderBlock.Prose) { "block 0 must be Prose" }
        require(blocks[1] is RenderBlock.Table) { "block 1 must be Table" }
        require(blocks[2] is RenderBlock.Prose) { "block 2 must be Prose" }
    }

    /** Table: no separator row → falls through to Prose */
    @Test fun tableNoSeparatorRowFallsThroughToProse() {
        val md = "| A | B |\n| 1 | 2 |"
        val blocks = splitIntoBlocks(md)
        require(blocks.none { it is RenderBlock.Table }) {
            "table without separator must not produce Table block: $blocks"
        }
    }

    /** Table: headerless table (separator is first line) */
    @Test fun tableHeaderlessTableSeparatorIsFirstLine() {
        val md = "|---|---|\n| 1 | 2 |"
        val blocks = splitIntoBlocks(md)
        require(blocks.size == 1) { "expected 1 block, got ${blocks.size}" }
        val t = blocks[0] as? RenderBlock.Table ?: error("expected Table")
        require(t.headers.isEmpty()) { "headerless table must have empty headers: ${t.headers}" }
        expect(listOf(listOf("1", "2")), t.rows)
    }

    /** Table: multiple data rows parsed correctly */
    @Test fun tableMultipleDataRowsParsedCorrectly() {
        val md = "| Name | Age |\n|---|---|\n| Alice | 30 |\n| Bob | 25 |"
        val blocks = splitIntoBlocks(md)
        val t = blocks.filterIsInstance<RenderBlock.Table>().firstOrNull()
            ?: error("no Table block found")
        expect(listOf("Name", "Age"), t.headers)
        require(t.rows.size == 2) { "expected 2 rows, got ${t.rows.size}" }
        expect(listOf("Alice", "30"), t.rows[0])
        expect(listOf("Bob", "25"), t.rows[1])
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun n(path: String, mtime: Long) =
        Note(path, "/root", "T", "", mtime, mtime, emptyList(), null)

    private fun note(path: String, parent: String) =
        Note(path, parent, "T", "", 1000L, 1000L, emptyList(), null)

    private fun meta(text: String) =
        extractMeta("/f.md", "/", "f.md", text, 0L)

    private fun nm(
        path: String,
        title: String = "t",
        preview: String = "",
        label: String? = null,
        mtime: Long = 1000L,
    ) = NoteMeta(path, "/", title, preview, mtime, 0L, emptyList(), label)

    private fun <T> expect(expected: T, actual: T) {
        if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>")
    }

}
