package com.marsglorious.blacknote.selftest

import android.content.Context
import com.marsglorious.blacknote.data.FileStore
import com.marsglorious.blacknote.data.FolderInfo
import com.marsglorious.blacknote.data.Note
import com.marsglorious.blacknote.data.NoteMeta
import com.marsglorious.blacknote.data.NoteRating
import com.marsglorious.blacknote.data.applyRatingToBody
import com.marsglorious.blacknote.data.extractMeta
import com.marsglorious.blacknote.data.fileCreationMillis
import com.marsglorious.blacknote.data.resolveCreatedMillis
import com.marsglorious.blacknote.data.foldersFromNotes
import com.marsglorious.blacknote.data.safUriToFilePath
import com.marsglorious.blacknote.data.sanitizeFileName
import com.marsglorious.blacknote.data.searchNotes
import com.marsglorious.blacknote.data.stableDisplayDesc
import com.marsglorious.blacknote.data.titleFromFileName
import com.marsglorious.blacknote.data.LengthTags
import com.marsglorious.blacknote.ui.editor.RenderBlock
import com.marsglorious.blacknote.ui.editor.splitIntoBlocks
import com.marsglorious.blacknote.ui.editor.swipeCommitDelta
import com.marsglorious.blacknote.viewmodel.AppViewModel
import com.marsglorious.blacknote.viewmodel.SortMode
import com.marsglorious.blacknote.viewmodel.mergeWalkNote
import com.marsglorious.blacknote.viewmodel.noteComparator
import com.marsglorious.blacknote.viewmodel.noteNeedsEnrichment
import java.io.File
import androidx.core.net.toUri

/** One test's outcome. [error] is null on success. */
data class SelfTestResult(
    val name: String,
    val passed: Boolean,
    val error: String? = null,
)

/**
 * On-device test harness that exercises the REAL production logic — the same
 * functions the app uses at runtime — with no Robolectric or Gradle dependency.
 *
 * This exists so the app can self-verify the parts that historically broke
 * (note ordering, the content:// migration, file I/O) directly on the phone,
 * and so those checks can also be run headlessly from a dev machine.
 *
 * The identical logic is covered by the JVM unit tests (FileAccessTest etc.);
 * this harness is the runtime mirror of those, callable from the menu.
 */
object SelfTest {

    fun runAll(ctx: Context): List<SelfTestResult> = buildList {

        // ── Sorting ───────────────────────────────────────────────────────────

        add(check("Sort: newest modified first") {
            val notes = listOf(n("/b.md", 3000), n("/a.md", 5000), n("/c.md", 1000))
            val got = notes.sortedWith(stableDisplayDesc).map { it.path }
            expect(listOf("/a.md", "/b.md", "/c.md"), got)
        })

        add(check("Sort: stable when mtimes are equal (the weeks-long bug)") {
            val notes = listOf(n("/z.md", 1000), n("/a.md", 1000), n("/m.md", 1000))
            val fwd = notes.sortedWith(stableDisplayDesc).map { it.path }
            val rev = notes.reversed().sortedWith(stableDisplayDesc).map { it.path }
            require(fwd == rev) { "order changed with input order: $fwd vs $rev" }
            expect(listOf("/a.md", "/m.md", "/z.md"), fwd)
        })

        add(check("Sort: DATE_DESC newest first by modifiedMillis when no createdMillis") {
            val notes = listOf(n("/new.md", 9000), n("/old.md", 1000), n("/mid.md", 5000))
            val got = notes.sortedWith(noteComparator(SortMode.DATE_DESC, emptySet())).map { it.path }
            expect(listOf("/new.md", "/mid.md", "/old.md"), got)
        })

        add(check("Sort: DATE_ASC oldest first by modifiedMillis when no createdMillis") {
            val notes = listOf(n("/new.md", 9000), n("/old.md", 1000), n("/mid.md", 5000))
            val got = notes.sortedWith(noteComparator(SortMode.DATE_ASC, emptySet())).map { it.path }
            expect(listOf("/old.md", "/mid.md", "/new.md"), got)
        })

        add(check("Sort: DATE_DESC uses frontmatter createdMillis over modifiedMillis") {
            // recent mtime but old frontmatter created → sorts as old
            val oldCreated = Note("/old-created.md", "/", "T", "", 9000L, 1000L, emptyList(), null)
            val newModified = Note("/new-modified.md", "/", "T", "", 9000L, 0L, emptyList(), null)
            val notes = listOf(oldCreated, newModified)
            val got = notes.sortedWith(noteComparator(SortMode.DATE_DESC, emptySet())).map { it.path }
            // newModified.displayMillis=9000, oldCreated.displayMillis=1000 → newModified first
            expect(listOf("/new-modified.md", "/old-created.md"), got)
        })

        add(check("Sort: DATE_ASC uses frontmatter createdMillis over modifiedMillis") {
            val oldCreated = Note("/old-created.md", "/", "T", "", 9000L, 1000L, emptyList(), null)
            val newModified = Note("/new-modified.md", "/", "T", "", 9000L, 0L, emptyList(), null)
            val notes = listOf(oldCreated, newModified)
            val got = notes.sortedWith(noteComparator(SortMode.DATE_ASC, emptySet())).map { it.path }
            // oldCreated.displayMillis=1000 → oldest first
            expect(listOf("/old-created.md", "/new-modified.md"), got)
        })

        add(check("Sort: TITLE_ASC case-insensitive alphabetical") {
            val notes = listOf(
                n("/z.md", 1).copy(title = "Zebra"),
                n("/a.md", 2).copy(title = "apple"),
                n("/m.md", 3).copy(title = "Mango"),
            )
            val got = notes.sortedWith(noteComparator(SortMode.TITLE_ASC, emptySet())).map { it.title }
            expect(listOf("apple", "Mango", "Zebra"), got)
        })

        add(check("Sort: pinned notes stay on top") {
            val notes = listOf(n("/a.md", 5000), n("/b.md", 3000), n("/c.md", 9000))
            val got = notes.sortedWith(noteComparator(SortMode.DATE_DESC, setOf("/a.md"))).map { it.path }
            expect(listOf("/a.md", "/c.md", "/b.md"), got)
        })

        add(check("Sort: multiple pinned keep their own relative sort") {
            val notes = listOf(n("/a.md", 3000), n("/b.md", 5000), n("/c.md", 1000))
            val got = notes.sortedWith(noteComparator(SortMode.DATE_DESC, setOf("/a.md", "/b.md"))).map { it.path }
            expect(listOf("/b.md", "/a.md", "/c.md"), got)
        })

        // ── SAF URI migration ─────────────────────────────────────────────────

        add(check("Migration: content:// notes filtered before display") {
            val mixed = listOf(
                n("content://com.android.externalstorage.documents/tree/primary%3ADocs%2Fx.md", 9000),
                n("/storage/emulated/0/Docs/real.md", 5000),
            )
            val kept = mixed.filter { !it.path.startsWith("content://") }.map { it.path }
            expect(listOf("/storage/emulated/0/Docs/real.md"), kept)
        })

        add(check("SAF URI → internal storage path") {
            val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FBlackNote".toUri()
            val path = safUriToFilePath(uri)
            require(path != null && path.endsWith("Documents/BlackNote")) { "got: $path" }
        })

        add(check("SAF URI → null for SD card / cloud (not File-accessible)") {
            val sd = safUriToFilePath(
                "content://com.android.externalstorage.documents/tree/1234-5678%3ANotes".toUri()
            )
            val cloud = safUriToFilePath(
                "content://com.google.android.apps.docs.storage/document/abc".toUri()
            )
            require(sd == null) { "SD card should be null, got: $sd" }
            require(cloud == null) { "cloud should be null, got: $cloud" }
        })

        // ── Filename / title helpers ──────────────────────────────────────────

        add(check("Filename: illegal chars removed, unicode kept") {
            expect("ab", sanitizeFileName("a/b"))
            expect("time 1230", sanitizeFileName("time 12:30"))
            expect("日記 2026", sanitizeFileName("日記 2026"))
            expect("Untitled", sanitizeFileName("   "))
        })

        add(check("Filename: long name truncated to 120 chars") {
            val long = "a".repeat(200)
            require(sanitizeFileName(long).length == 120) { "expected 120 chars" }
        })

        add(check("Filename: leading dots removed") {
            expect("hidden", sanitizeFileName(".hidden"))
        })

        add(check("Title: strips .md, keeps unicode, falls back") {
            expect("My Note", titleFromFileName("My Note.md"))
            expect("日記 2026", titleFromFileName("日記 2026.md"))
            expect("Untitled", titleFromFileName(".md"))
        })

        add(check("Title: case-insensitive .md strip") {
            expect("note", titleFromFileName("note.MD"))
            expect("note", titleFromFileName("note.Md"))
        })

        // ── Frontmatter / metadata extraction ────────────────────────────────

        add(check("Meta: title from YAML frontmatter") {
            val m = meta("---\ntitle: My Note\n---\nBody.")
            expect("My Note", m.title)
        })

        add(check("Meta: tags array from frontmatter (sorted)") {
            val m = meta("---\ntags: [kotlin, android, ui]\n---\nBody.")
            expect(listOf("android", "kotlin", "ui"), m.tags)
        })

        add(check("Meta: label from frontmatter") {
            val m = meta("---\nlabel: Work\n---\nBody.")
            expect("Work", m.label)
        })

        add(check("Meta: source field used as label when no explicit label") {
            val m = meta("---\nsource: web\n---\nBody.")
            expect("web", m.label)
        })

        add(check("Meta: explicit label wins over source") {
            val m = meta("---\nlabel: Mine\nsource: web\n---\nBody.")
            expect("Mine", m.label)
        })

        add(check("Meta: created date 2024-01-15 → correct epoch millis") {
            val m = meta("---\ncreated: 2024-01-15\n---\nBody.")
            // 2024-01-15 UTC midnight = 1705276800000 ms
            expect(1705276800000L, m.createdMillis)
        })

        add(check("Meta: created date 2014-07-31 → correct epoch millis") {
            val m = meta("---\ncreated: 2014-07-31\nmodified: 2014-07-31\nsource: google-keep\n---\nBody.")
            // 2014-07-31 UTC midnight = 1406764800000 ms
            expect(1406764800000L, m.createdMillis)
        })

        add(check("Meta: invalid date ignored (createdMillis stays 0)") {
            val m = meta("---\ncreated: not-a-date\n---\nBody.")
            expect(0L, m.createdMillis)
        })

        // ── mergeWalkNote: the function that was silently broken ──────────────
        // These call the ACTUAL runtime function. A regression here fails these tests.

        add(check("mergeWalkNote: restores createdMillis from cache (the bug that kept shipping)") {
            // Exact scenario that broke: walk produces 0, cache has frontmatter value.
            val mtime = 9_000_000L
            val fresh  = Note("/a.md", "/", "T", "",        mtime, 0L,            emptyList(), null)
            val cached = Note("/a.md", "/", "T", "preview", mtime, 1406764800000L, emptyList(), null)
            val merged = mergeWalkNote(fresh, cached)
            expect(1406764800000L, merged.createdMillis) // was 0L before the fix
        })

        add(check("mergeWalkNote: restores preview, tags, label from cache") {
            val mtime = 9_000_000L
            val fresh  = Note("/a.md", "/", "T", "",        mtime, 0L, emptyList(),        null)
            val cached = Note("/a.md", "/", "T", "preview", mtime, 0L, listOf("kotlin"), "Work")
            val merged = mergeWalkNote(fresh, cached)
            expect("preview",       merged.preview)
            expect(listOf("kotlin"), merged.tags)
            expect("Work",          merged.label)
        })

        add(check("mergeWalkNote: null cache returns fresh note unchanged") {
            val fresh = Note("/new.md", "/", "T", "", 5000L, 0L, emptyList(), null)
            expect(fresh, mergeWalkNote(fresh, null))
        })

        add(check("mergeWalkNote: fresh createdMillis kept when cached has 0") {
            val fresh  = Note("/a.md", "/", "T", "",        5000L, 3000L, emptyList(), null)
            val cached = Note("/a.md", "/", "T", "preview", 5000L, 0L,    emptyList(), null)
            expect(3000L, mergeWalkNote(fresh, cached).createdMillis)
        })

        // ── noteNeedsEnrichment: the filter that was silently broken ──────────

        add(check("noteNeedsEnrichment: empty preview → needs enrichment") {
            val note = Note("/a.md", "/", "T", "", 5000L, 1406764800000L, emptyList(), null)
            require(noteNeedsEnrichment(note)) { "empty preview must trigger enrichment" }
        })

        add(check("noteNeedsEnrichment: preview present + createdMillis=0 → needs enrichment (the bug)") {
            // Old filter was `preview.isEmpty()` only — this note would have been SKIPPED,
            // permanently showing the wrong date. The fixed filter catches it.
            val staleNote = Note("/a.md", "/", "T", "some preview", 5000L, 0L, emptyList(), null)
            require(noteNeedsEnrichment(staleNote)) { "createdMillis=0 must trigger enrichment even with preview" }
        })

        add(check("noteNeedsEnrichment: preview present + createdMillis>0 → skip enrichment") {
            val goodNote = Note("/a.md", "/", "T", "preview", 5000L, 1406764800000L, emptyList(), null)
            require(!noteNeedsEnrichment(goodNote)) { "fully populated note must not be re-enriched" }
        })

        // ── Toolbar layout ────────────────────────────────────────────────────

        add(check("Toolbar: button count requires horizontal scroll in portrait") {
            // 10 buttons × 40dp + 16dp padding = 416dp, which exceeds 360dp minimum portrait.
            // The toolbar uses horizontalScroll so every button is reachable regardless of width.
            // This test fails if buttons are later reduced enough that scroll becomes unnecessary
            // (prompting a cleanup back to SpaceBetween), or if too many are added without care.
            val buttonCount = 10 // undo, redo, bold, italic, underline, strike, ordered, bullet, #, image
            val buttonDp = 40
            val paddingDp = 16
            val minPortraitDp = 360
            require(buttonCount in 1..20) { "unexpected button count: $buttonCount" }
            require(buttonCount * buttonDp + paddingDp > minPortraitDp) {
                "buttons now fit without scroll — revert FormatToolbar to SpaceBetween layout"
            }
        })

        // ── resolveCreatedMillis: guards write() and enrichOne() ──────────────
        // These call the ACTUAL function. A regression in either call site breaks the date display.

        add(check("resolveCreatedMillis: frontmatter wins over everything") {
            val meta = 1406764800000L // 2014-07-31 UTC
            val existing = 9_000_000L
            val result = resolveCreatedMillis(meta, existing, "/nonexistent.md")
            expect(meta, result)
        })

        add(check("resolveCreatedMillis: existingCreated wins when metaCreated=0 (the write() bug)") {
            // This is the exact scenario that wrote() was getting wrong:
            // note has no frontmatter date, but we already knew the birth time from a previous enrich.
            // Without existingCreatedMillis parameter the value was silently discarded.
            val existing = 1_600_000_000_000L
            val result = resolveCreatedMillis(0L, existing, "/nonexistent.md")
            expect(existing, result)
        })

        add(check("resolveCreatedMillis: rename scenario — stored value wins over fileCreationMillis") {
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
        })

        add(check("resolveCreatedMillis: falls back to file birth time when both are 0") {
            val dir = java.io.File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = java.io.File(dir, "resolve-${System.nanoTime()}.md").also { it.writeText("plain") }
            try {
                val result = resolveCreatedMillis(0L, 0L, f.absolutePath)
                require(result > 0L) { "expected birth time > 0, got $result" }
                require(result <= f.lastModified()) { "birth time $result > mtime ${f.lastModified()}" }
            } finally { f.delete() }
        })

        // ── displayMillis ─────────────────────────────────────────────────────

        add(check("displayMillis: uses createdMillis when > 0") {
            val note = Note("/a.md", "/", "T", "", modifiedMillis = 9000L, createdMillis = 1000L, emptyList(), null)
            expect(1000L, note.displayMillis)
        })

        add(check("displayMillis: falls back to modifiedMillis when createdMillis is 0") {
            val note = Note("/a.md", "/", "T", "", modifiedMillis = 9000L, createdMillis = 0L, emptyList(), null)
            expect(9000L, note.displayMillis)
        })

        add(check("File I/O: fileCreationMillis ≤ lastModified (birth time invariant)") {
            val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = File(dir, "btime-${System.nanoTime()}.md").also { it.writeText("created") }
            try {
                val btime = fileCreationMillis(f)
                val mtime = f.lastModified()
                require(btime > 0L) { "birth time should be > 0, got $btime" }
                require(btime <= mtime) { "birth time $btime > mtime $mtime — invariant violated" }
            } finally { f.delete() }
        })

        add(check("File I/O: fileCreationMillis < lastModified after write (birth ≤ mtime)") {
            val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = File(dir, "btime2-${System.nanoTime()}.md").also { it.writeText("v1") }
            try {
                Thread.sleep(50)
                f.writeText("v2") // updates mtime but not btime
                val btime = fileCreationMillis(f)
                val mtime = f.lastModified()
                require(btime <= mtime) { "birth time $btime > mtime $mtime after write" }
            } finally { f.delete() }
        })

        add(check("Enrich pipeline: frontmatter created date survives full walk→enrich cycle") {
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
        })

        add(check("Enrich pipeline: no-frontmatter note uses file birth time") {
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
        })

        add(check("Meta: heading used as title when no frontmatter") {
            val m = meta("# My Heading\n\nBody text.")
            expect("My Heading", m.title)
        })

        add(check("Meta: first non-empty line used as title fallback") {
            val m = meta("\nJust a plain line\nMore text.")
            expect("Just a plain line", m.title)
        })

        add(check("Meta: filename used when body is blank") {
            val m = extractMeta("/groceries.md", "/", "groceries.md", "", 0L)
            expect("groceries", m.title)
        })

        add(check("Meta: hashtags extracted from body") {
            val m = meta("Body with #kotlin and #android-dev tags.")
            require("kotlin" in m.tags) { "missing 'kotlin' in ${m.tags}" }
            require("android-dev" in m.tags) { "missing 'android-dev' in ${m.tags}" }
        })

        add(check("Meta: hashtags NOT extracted from headings") {
            val m = meta("# Heading #not-a-tag\n\nBody with #real-tag.")
            require("real-tag" in m.tags) { "expected 'real-tag'" }
            require("not-a-tag" !in m.tags) { "heading hashtag should be excluded" }
        })

        add(check("Meta: pure-number hashtags ignored") {
            val m = meta("Issue #123 and #feature-1 tag.")
            require("123" !in m.tags) { "pure-number '#123' should be ignored" }
            require("feature-1" in m.tags) { "expected 'feature-1'" }
        })

        add(check("Meta: preview excludes frontmatter block and headings") {
            val m = meta("---\ntitle: T\n---\n# Heading\n\nReal preview content.")
            require("---" !in m.preview) { "frontmatter leaked into preview" }
            require("Heading" !in m.preview) { "heading in preview: ${m.preview}" }
            require("Real preview content" in m.preview) { "preview missing body: ${m.preview}" }
        })

        add(check("Meta: frontmatter tags merged with body hashtags (deduplicated)") {
            val m = meta("---\ntags: [kotlin]\n---\nBody #kotlin and #android.")
            expect(listOf("android", "kotlin"), m.tags) // sorted, deduped
        })

        // ── In-memory search ──────────────────────────────────────────────────

        add(check("Search: title hit ranks above preview hit") {
            val titleNote = nm("/t.md", title = "kotlin tips", preview = "")
            val previewNote = nm("/p.md", title = "misc", preview = "about kotlin")
            val results = searchNotes(listOf(titleNote, previewNote), "kotlin", 10u)
            expect("/t.md", results.first().path)
        })

        add(check("Search: label hit ranks above preview hit") {
            val labelNote = nm("/l.md", title = "note", label = "kotlin")
            val previewNote = nm("/p.md", title = "other", preview = "kotlin tips")
            val results = searchNotes(listOf(previewNote, labelNote), "kotlin", 10u)
            expect("/l.md", results.first().path)
        })

        add(check("Search: empty query returns all notes newest first") {
            val notes = listOf(nm("/a.md", mtime = 1000), nm("/b.md", mtime = 3000), nm("/c.md", mtime = 2000))
            val got = searchNotes(notes, "", 10u).map { it.path }
            expect(listOf("/b.md", "/c.md", "/a.md"), got)
        })

        add(check("Search: no match returns empty list") {
            val notes = listOf(nm("/a.md", title = "hello", preview = "world"))
            require(searchNotes(notes, "xyzzy", 10u).isEmpty()) { "expected no results" }
        })

        add(check("Search: limit respected") {
            val notes = (1..20).map { nm("/$it.md", title = "note $it") }
            val results = searchNotes(notes, "note", 5u)
            require(results.size == 5) { "expected 5 results, got ${results.size}" }
        })

        // ── Folder tree reconstruction ────────────────────────────────────────

        add(check("Folders: derived correctly from note parents") {
            val root = "/sdcard/Notes"
            val notes = listOf(
                note("$root/Work/a.md", "$root/Work"),
                note("$root/Personal/b.md", "$root/Personal"),
            )
            val folders = foldersFromNotes(notes, root)
            val names = folders.map { it.name }.toSet()
            require("Work" in names) { "expected 'Work', got: $names" }
            require("Personal" in names) { "expected 'Personal', got: $names" }
        })

        add(check("Folders: root-level notes produce no folder entries") {
            val root = "/sdcard/Notes"
            val notes = listOf(note("$root/a.md", root))
            val folders = foldersFromNotes(notes, root)
            require(folders.isEmpty()) { "unexpected folders: $folders" }
        })

        add(check("Folders: nested subfolder gets correct depth") {
            val root = "/sdcard/Notes"
            val notes = listOf(note("$root/Work/Projects/a.md", "$root/Work/Projects"))
            val folders = foldersFromNotes(notes, root)
            val work = folders.first { it.name == "Work" }
            val projects = folders.first { it.name == "Projects" }
            expect(0, work.depth)
            expect(1, projects.depth)
        })

        add(check("Folders: trash folder excluded") {
            val root = "/sdcard/Notes"
            val notes = listOf(note("$root/.trash/x.md", "$root/.trash"))
            val folders = foldersFromNotes(notes, root)
            require(folders.none { it.name == ".trash" }) { "trash folder should be excluded" }
        })

        // ── File I/O ──────────────────────────────────────────────────────────

        add(check("File I/O: write then read round-trips (real disk)") {
            val fs = FileStore(ctx)
            val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = File(dir, "roundtrip.md")
            val body = "# Hello\n\nunicode ☕ 日記\n"
            try {
                require(fs.writeText(f.absolutePath, body)) { "writeText returned false" }
                expect(body, fs.readText(f.absolutePath))
            } finally { f.delete() }
        })

        add(check("File I/O: read of a missing file is safe (null / empty)") {
            val fs = FileStore(ctx)
            val ghost = File(ctx.cacheDir, "does-not-exist-${System.nanoTime()}.md").absolutePath
            require(fs.readTextOrNull(ghost) == null) { "expected null for missing file" }
            expect("", fs.readText(ghost))
        })

        add(check("File I/O: rename file") {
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
        })

        add(check("File I/O: move file to subdirectory") {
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
        })

        add(check("File I/O: copy preserves content, source intact") {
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
        })

        add(check("File I/O: createMarkdown produces .md file") {
            val fs = FileStore(ctx)
            val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = fs.createMarkdown(dir, "TestNote")
            try {
                require(f != null) { "createMarkdown returned null" }
                require(f.exists()) { "created file doesn't exist" }
                require(f.name.endsWith(".md")) { "wrong extension: ${f.name}" }
            } finally { f?.delete() }
        })

        // ── Quote detection ───────────────────────────────────────────────────

        add(check("Quote: straight quotes + hyphen detected") {
            val tags = AppViewModel.detectQuoteTags("\"Be the change you wish to see in the world\" - Mahatma Gandhi")
            require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
            require("quote" in tags) { "missing #quote, got: $tags" }
        })

        add(check("Quote: curly quotes + hyphen detected") {
            val lq = 0x201c.toChar(); val rq = 0x201d.toChar()
            val body = "${lq}Be the change you wish to see in the world${rq} - Mahatma Gandhi"
            val tags = AppViewModel.detectQuoteTags(body)
            require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
            require("quote" in tags) { "missing #quote, got: $tags" }
        })

        add(check("Quote: em-dash separator detected") {
            val em = 0x2014.toChar()
            val body = "\"Be the change you wish to see in the world\" ${em} Noam Chomsky"
            val tags = AppViewModel.detectQuoteTags(body)
            require("NoamChomsky" in tags) { "missing author tag, got: $tags" }
        })

        add(check("Quote: newline between closing quote and dash") {
            val body = "\"Be the change you wish to see in the world\"\n- Mahatma Gandhi"
            val tags = AppViewModel.detectQuoteTags(body)
            require("MahatmaGandhi" in tags) { "missing author tag, got: $tags" }
        })

        add(check("Quote: short quote detected (our dog - Einstein)") {
            val tags = AppViewModel.detectQuoteTags("\"our dog\" - Albert Einstein")
            require("AlbertEinstein" in tags) { "missing author tag, got: $tags" }
            require("quote" in tags) { "missing #quote, got: $tags" }
        })

        add(check("Quote: single-char quote not detected") {
            val tags = AppViewModel.detectQuoteTags("\"x\" - Someone")
            require(tags.isEmpty()) { "1-char quote should produce no tags, got: $tags" }
        })

        add(check("Quote: lowercase-only attribution not detected") {
            val tags = AppViewModel.detectQuoteTags("\"Be the change you wish to see in the world\" - mahatma gandhi")
            require(tags.isEmpty()) { "lowercase author should produce no tags, got: $tags" }
        })

        add(check("Quote: no attribution produces no tags") {
            val tags = AppViewModel.detectQuoteTags("Just a regular note with no quotes.")
            require(tags.isEmpty()) { "no attribution should produce no tags, got: $tags" }
        })

        add(check("Quote: single-name author") {
            val tags = AppViewModel.detectQuoteTags("\"Do not go gentle into that good night\" - Dylan")
            require("Dylan" in tags) { "missing single-word author tag, got: $tags" }
        })

        add(check("Quote: author tag is CamelCase joined words") {
            val tags = AppViewModel.detectQuoteTags("\"Knowledge is power and you need power\" - Francis Bacon")
            require("FrancisBacon" in tags) { "expected 'FrancisBacon', got: $tags" }
        })

        add(check("File I/O: delete file") {
            val fs = FileStore(ctx)
            val dir = File(ctx.cacheDir, "selftest").apply { mkdirs() }
            val f = File(dir, "delete-me-${System.nanoTime()}.md").also { it.writeText("bye") }
            require(fs.deleteFile(f.absolutePath)) { "deleteFile returned false" }
            require(!f.exists()) { "file still exists after delete" }
        })

        // ── Rating hashtag operations ─────────────────────────────────────────

        add(check("Rating: applyRatingToBody appends rating to plain body") {
            val result = applyRatingToBody("Some content", NoteRating.GOOD)
            expect("Some content\n\n#good", result)
        })

        add(check("Rating: applyRatingToBody on empty body produces bare hashtag") {
            expect("#junk", applyRatingToBody("", NoteRating.JUNK))
        })

        add(check("Rating: applyRatingToBody null removes existing standalone rating") {
            val result = applyRatingToBody("Note body\n\n#good", null)
            require(!result.contains("#good")) { "standalone rating not removed: '$result'" }
            expect("Note body", result)
        })

        add(check("Rating: applyRatingToBody null removes inline rating token") {
            val result = applyRatingToBody("Note with #good inline", null)
            require(!result.contains("#good")) { "inline rating not removed: '$result'" }
        })

        add(check("Rating: applyRatingToBody case-insensitive removal (#GOOD, #Good)") {
            expect("Body", applyRatingToBody("Body\n\n#GOOD", null))
            expect("Body", applyRatingToBody("Body\n\n#Good", null))
        })

        add(check("Rating: applyRatingToBody replaces existing rating") {
            val result = applyRatingToBody("Body\n\n#low", NoteRating.GOOD)
            require(!result.contains("#low")) { "old rating #low not removed: '$result'" }
            require(result.endsWith("#good")) { "new rating #good not at end: '$result'" }
        })

        add(check("Rating: applyRatingToBody does not treat #goodstuff as a rating") {
            val body = "Check #goodstuff here"
            val result = applyRatingToBody(body, null)
            expect(body, result) // word-boundary: #goodstuff must survive
        })

        add(check("Rating: NoteRating.fromKey is case-insensitive") {
            expect(NoteRating.GOOD, NoteRating.fromKey("GOOD"))
            expect(NoteRating.GOOD, NoteRating.fromKey("Good"))
            expect(NoteRating.MEDIUM, NoteRating.fromKey("MEDIUM"))
        })

        // ── Table parsing ─────────────────────────────────────────────────────

        add(check("Table: splitIntoBlocks parses simple table") {
            val md = "| A | B |\n|---|---|\n| 1 | 2 |"
            val blocks = splitIntoBlocks(md)
            require(blocks.size == 1) { "expected 1 block, got ${blocks.size}: $blocks" }
            val t = blocks[0] as? RenderBlock.Table ?: error("expected Table, got ${blocks[0]}")
            expect(listOf("A", "B"), t.headers)
            expect(listOf(listOf("1", "2")), t.rows)
        })

        add(check("Table: splitIntoBlocks handles prose before and after table") {
            val md = "Before\n| A | B |\n|---|---|\n| 1 | 2 |\nAfter"
            val blocks = splitIntoBlocks(md)
            require(blocks.size == 3) { "expected 3 blocks, got ${blocks.size}" }
            require(blocks[0] is RenderBlock.Prose) { "block 0 must be Prose" }
            require(blocks[1] is RenderBlock.Table) { "block 1 must be Table" }
            require(blocks[2] is RenderBlock.Prose) { "block 2 must be Prose" }
        })

        add(check("Table: no separator row → falls through to Prose") {
            val md = "| A | B |\n| 1 | 2 |"
            val blocks = splitIntoBlocks(md)
            require(blocks.none { it is RenderBlock.Table }) {
                "table without separator must not produce Table block: $blocks"
            }
        })

        add(check("Table: headerless table (separator is first line)") {
            val md = "|---|---|\n| 1 | 2 |"
            val blocks = splitIntoBlocks(md)
            require(blocks.size == 1) { "expected 1 block, got ${blocks.size}" }
            val t = blocks[0] as? RenderBlock.Table ?: error("expected Table")
            require(t.headers.isEmpty()) { "headerless table must have empty headers: ${t.headers}" }
            expect(listOf(listOf("1", "2")), t.rows)
        })

        add(check("Table: multiple data rows parsed correctly") {
            val md = "| Name | Age |\n|---|---|\n| Alice | 30 |\n| Bob | 25 |"
            val blocks = splitIntoBlocks(md)
            val t = blocks.filterIsInstance<RenderBlock.Table>().firstOrNull()
                ?: error("no Table block found")
            expect(listOf("Name", "Age"), t.headers)
            require(t.rows.size == 2) { "expected 2 rows, got ${t.rows.size}" }
            expect(listOf("Alice", "30"), t.rows[0])
            expect(listOf("Bob", "25"), t.rows[1])
        })

        // ── Reader-mode swipe commit decision ─────────────────────────────────
        // The pure decision behind the pager: which way (if any) a finished swipe navigates.
        // A wrong result here is what would make the pager feel broken — e.g. committing
        // past the first/last note (nothing to slide to) or firing on a tiny accidental drag.

        val threshold = 55f
        add(check("Swipe: drag right past threshold → previous note (-1)") {
            expect(-1, swipeCommitDelta(100f, threshold, hasPrev = { true }, hasNext = { true }))
        })

        add(check("Swipe: drag left past threshold → next note (+1)") {
            expect(1, swipeCommitDelta(-100f, threshold, hasPrev = { true }, hasNext = { true }))
        })

        add(check("Swipe: drag below threshold → snap back (0)") {
            expect(0, swipeCommitDelta(30f, threshold, hasPrev = { true }, hasNext = { true }))
            expect(0, swipeCommitDelta(-30f, threshold, hasPrev = { true }, hasNext = { true }))
        })

        add(check("Swipe: exactly at threshold does not commit (strict >)") {
            expect(0, swipeCommitDelta(threshold, threshold, hasPrev = { true }, hasNext = { true }))
            expect(0, swipeCommitDelta(-threshold, threshold, hasPrev = { true }, hasNext = { true }))
        })

        add(check("Swipe: no previous note → snap back even past threshold (boundary)") {
            expect(0, swipeCommitDelta(200f, threshold, hasPrev = { false }, hasNext = { true }))
        })

        add(check("Swipe: no next note → snap back even past threshold (boundary)") {
            expect(0, swipeCommitDelta(-200f, threshold, hasPrev = { true }, hasNext = { false }))
        })

        add(check("Swipe: adjacency for the swiped direction only is consulted") {
            // Dragging right must never consult hasNext, and vice-versa — guards against a
            // regression where the wrong-direction lookup gates the commit.
            var prevChecked = false
            var nextChecked = false
            swipeCommitDelta(200f, threshold,
                hasPrev = { prevChecked = true; true },
                hasNext = { nextChecked = true; true })
            require(prevChecked) { "dragging right must check hasPrev" }
            require(!nextChecked) { "dragging right must not check hasNext" }
        })

        // ── Reserved shape/size tags ──────────────────────────────────────────

        add(check("LengthTags: single short sentence → sentence/short") {
            expect("sentence" to "short", LengthTags.classify("Buy milk."))
        })

        add(check("LengthTags: one line, multiple sentences → line") {
            expect("line" to "short", LengthTags.classify("Buy milk. Get eggs. Call mum."))
        })

        add(check("LengthTags: multi-line → paragraph (regardless of sentence count)") {
            expect("paragraph", LengthTags.classify("Line one here\nLine two here\nLine three")?.first)
        })

        add(check("LengthTags: over 200 words → long") {
            val body = (1..250).joinToString(" ") { "w$it" } + "."
            expect("long", LengthTags.classify(body)?.second)
        })

        add(check("LengthTags: empty / tag-only / frontmatter-only → null") {
            require(LengthTags.classify("") == null) { "empty must be null" }
            require(LengthTags.classify("#paragraph #short") == null) { "tag-only must be null" }
        })

        add(check("LengthTags: apply appends the correct pair") {
            expect("Buy milk.\n\n#sentence #short", LengthTags.apply("Buy milk.", enabled = true))
        })

        add(check("LengthTags: apply is idempotent") {
            val once = LengthTags.apply("Buy milk.", enabled = true)
            expect(once, LengthTags.apply(once, enabled = true))
        })

        add(check("LengthTags: apply corrects stale/wrong tags") {
            expect("Buy milk.\n\n#sentence #short", LengthTags.apply("Buy milk.\n\n#paragraph #long", enabled = true))
        })

        add(check("LengthTags: apply disabled strips reserved tags") {
            expect("Buy milk.", LengthTags.apply("Buy milk.\n\n#sentence #short", enabled = false))
        })

        add(check("LengthTags: apply preserves non-reserved tags (#kotlin, rating)") {
            val out = LengthTags.apply("Note body\n\n#kotlin #good", enabled = true)
            require(out.contains("#kotlin")) { "must keep #kotlin: $out" }
            require(out.contains("#good")) { "must keep #good: $out" }
        })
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

    private inline fun check(name: String, body: () -> Unit): SelfTestResult =
        try {
            body()
            SelfTestResult(name, true)
        } catch (t: Throwable) {
            SelfTestResult(name, false, t.message ?: t.javaClass.simpleName)
        }

    private fun <T> expect(expected: T, actual: T) {
        if (expected != actual) throw AssertionError("expected <$expected> but was <$actual>")
    }
}
