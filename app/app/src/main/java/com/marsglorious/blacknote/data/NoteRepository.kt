package com.marsglorious.blacknote.data

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Tree-aware note store. The on-disk source of truth is the folder the user picked;
 * we mirror everything we know into a SQLite index (see [SearchIndex]) that doubles as a
 * startup cache — so the list can render instantly from the index while a background file
 * scan refreshes the tree structure.
 *
 * Folders are derived from the file walk only — never persisted into the index — so the
 * index continues to deal only in flat notes (each note carries its `parent` path string,
 * which is enough to rebuild the tree on the Kotlin side).
 */
open class NoteRepository(
    private val ctx: Context,
    private val index: SearchIndex?,
    val fs: FileStore = FileStore(ctx),
    /** File and index work runs here. Tests pass their test dispatcher to keep virtual time. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) {
    open val hasNativeIndex: Boolean get() = index != null

    /** Serialises every note-file mutation so startup passes cannot race the editor autosave. */
    private val fileMutex = Mutex()

    /** Instant — pulls whatever is currently cached in the FTS index. May be stale. */
    suspend fun cachedNotes(limit: Int = 20000): List<Note> = withContext(io) {
        if (index == null) return@withContext emptyList()
        runCatching {
            index.allSorted(limit.toUInt()).map { meta ->
                Note.fromMeta(meta).let { it.copy(preview = stripFrontmatter(it.preview)) }
            }
        }.getOrDefault(emptyList())
    }

    /** Walk the file tree, refresh the FTS index, return (notes, folders). */
    open suspend fun refreshTree(): TreeSnapshot = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext TreeSnapshot.EMPTY
        val notes = mutableListOf<Note>()
        val folders = mutableListOf<FolderInfo>()
        val alivePaths = mutableListOf<String>()
        walk(root, rootPath = root.absolutePath, notes = notes, folders = folders, alivePaths = alivePaths)
        if (index != null) runCatching { index.retain(alivePaths) }
        TreeSnapshot(notes = notes.sortedWith(stableDisplayDesc), folders = folders)
    }

    /** Locate the trash folder by either current or legacy name. Does not create. */
    private fun findTrashFolder(root: File): File? =
        (File(root, TRASH_FOLDER_NAME).takeIf { it.isDirectory }
            ?: File(root, TRASH_FOLDER_LEGACY).takeIf { it.isDirectory })

    open suspend fun refreshTrash(): List<Note> = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext emptyList()
        val trash = findTrashFolder(root) ?: return@withContext emptyList()
        val notes = mutableListOf<Note>()
        for (doc in trash.listFiles() ?: emptyArray()) {
            if (!doc.isFile || !isNoteFile(doc.name)) continue
            val fileName = doc.name
            val mtime = doc.lastModified()
            notes += Note(
                path = doc.absolutePath,
                parent = trash.absolutePath,
                title = titleFromFileName(fileName),
                preview = "",
                modifiedMillis = mtime,
                createdMillis = 0L,
                tags = emptyList(),
                label = null,
            )
        }
        notes.sortedWith(stableDisplayDesc)
    }

    private fun walk(
        dir: File,
        rootPath: String,
        notes: MutableList<Note>,
        folders: MutableList<FolderInfo>,
        alivePaths: MutableList<String>,
        depth: Int = 0,
    ) {
        for (doc in dir.listFiles() ?: emptyArray()) {
            // Skip the trash folder (current or legacy name) and anything hidden.
            if (doc.isDirectory) {
                val n = doc.name
                if (n == TRASH_FOLDER_NAME || n == TRASH_FOLDER_LEGACY) continue
                if (n.startsWith(".")) continue
            }
            if (doc.isDirectory) {
                folders += FolderInfo(
                    path = doc.absolutePath,
                    parent = dir.absolutePath,
                    name = doc.name,
                    depth = depth,
                )
                walk(doc, rootPath, notes, folders, alivePaths, depth + 1)
            } else if (doc.isFile && isNoteFile(doc.name)) {
                val fileName = doc.name
                val titleFromName = titleFromFileName(fileName)
                val path = doc.absolutePath
                val parent = dir.absolutePath
                val mtime = doc.lastModified()
                notes += Note(
                    path = path, parent = parent, title = titleFromName,
                    preview = "", modifiedMillis = mtime, createdMillis = 0L,
                    tags = emptyList(), label = null,
                )
                alivePaths += path
            }
        }
    }

    open suspend fun search(query: String, fallback: List<Note>, limit: Int = 200): List<Note> =
        withContext(cpu) {
            val q = query.trim()
            if (q.isEmpty()) return@withContext fallback
            if (index != null) {
                runCatching { index.query(q, limit.toUInt()).map { Note.fromMeta(it) } }
                    .getOrDefault(emptyList())
            } else {
                searchNotes(fallback.map { it.toMeta() }, q, limit.toUInt())
                    .map { Note.fromMeta(it) }
            }
        }

    open suspend fun read(path: String): String? = withContext(io) {
        fs.readTextOrNull(path)
    }

    /**
     * Read a single note's body, extract its metadata, upsert the FTS index, and return
     * an enriched copy with preview/tags/label populated.
     */
    open suspend fun enrichOne(note: Note): Note? = withContext(io) {
        val text = fs.readTextOrNull(note.path) ?: return@withContext null
        val fileName = File(note.path).name
        val meta = runCatching {
            extractMeta(note.path, note.parent, fileName, text, note.modifiedMillis)
        }.getOrNull() ?: return@withContext null
        val effectiveCreated = resolveCreatedMillis(meta.createdMillis, note.createdMillis, note.path)
        val idx = index
        if (idx != null) {
            runCatching {
                idx.upsert(meta.path, meta.parent, note.title, text, meta.label, meta.tags,
                           meta.modifiedMillis, effectiveCreated)
            }
        }
        val cleanPreview = stripFrontmatter(meta.preview)
        Note.fromMeta(meta).copy(title = note.title, preview = cleanPreview, createdMillis = effectiveCreated)
    }

    private fun stripFrontmatter(s: String): String {
        if (!s.startsWith("---")) return s
        val close = s.indexOf("\n---", startIndex = 3)
        if (close < 0) return s
        val after = close + 4
        val rest = if (after < s.length && s[after] == '\n') s.substring(after + 1) else s.substring(after)
        return rest.trimStart()
    }

    /**
     * Write [text] to [path]. Returns true on success.
     * [existingCreatedMillis] preserves the note's creation date across edits — callers
     * should pass the in-memory note's createdMillis so it is never reset to 0 by the
     * FTS upsert when the file has no frontmatter `created` field.
     */
    open suspend fun write(
        path: String,
        parent: String,
        text: String,
        existingCreatedMillis: Long = 0L,
    ): Boolean = fileMutex.withLock {
        withContext(io) { writeBody(path, parent, text, existingCreatedMillis) }
    }

    /**
     * Read-modify-write under [fileMutex]. Does not bump mtime when [transform]
     * returns the text already on disk.
     */
    open suspend fun rewriteIfChanged(
        path: String,
        parent: String,
        existingCreatedMillis: Long,
        transform: (String) -> String,
    ): Boolean = fileMutex.withLock {
        withContext(io) {
            val body = fs.readTextOrNull(path) ?: return@withContext false
            val updated = transform(body)
            if (updated == body) return@withContext false
            return@withContext writeBody(path, parent, updated, existingCreatedMillis)
        }
    }

    private fun writeBody(
        path: String,
        parent: String,
        text: String,
        existingCreatedMillis: Long,
    ): Boolean {
        val ok = fs.writeText(path, text)
        if (!ok) return false
        val idx = index
        if (idx != null) {
            runCatching {
                val fileName = File(path).name
                val meta = extractMeta(path, parent, fileName, text, System.currentTimeMillis())
                val effectiveCreated = resolveCreatedMillis(meta.createdMillis, existingCreatedMillis, path)
                // List title is the filename. The index stores the same title so search matches the list.
                idx.upsert(meta.path, meta.parent, titleFromFileName(fileName), text, meta.label, meta.tags,
                           meta.modifiedMillis, effectiveCreated)
            }
        }
        return true
    }

    open suspend fun copyImageToAttachments(uri: android.net.Uri, noteParentPath: String): String? =
        withContext(io) { fs.copyUriToAttachments(uri, noteParentPath) }

    open suspend fun setRating(path: String, parent: String, rating: NoteRating?, existingCreatedMillis: Long = 0L): Boolean =
        fileMutex.withLock {
            withContext(io) {
                val text = fs.readTextOrNull(path) ?: return@withContext false
                val updated = applyRatingToBody(text, rating)
                if (updated == text) return@withContext true
                return@withContext writeBody(path, parent, updated, existingCreatedMillis)
            }
        }

    open suspend fun create(parentFolder: String?): Pair<String, String>? = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext null
        val target: File = if (parentFolder.isNullOrBlank() || parentFolder == root.absolutePath) root
            else File(parentFolder).takeIf { it.isDirectory } ?: root
        // Default name "Untitled.md", deduped on collision.
        var name = "Untitled"
        var i = 2
        while (File(target, "$name.md").exists()) { name = "Untitled $i"; i++; if (i > 999) break }
        val doc = fs.createMarkdown(target, name) ?: return@withContext null
        doc.absolutePath to target.absolutePath
    }

    open suspend fun moveToTrash(noteUri: String, parentUri: String): Boolean = withContext(io) {
        val tag = "BlackNote.moveToTrash"
        val root = fs.getRootFile()
            ?: run { android.util.Log.w(tag, "no root folder"); return@withContext false }
        val trash = findTrashFolder(root)
            ?: fs.ensureSubfolder(root, TRASH_FOLDER_NAME)
            ?: run {
                android.util.Log.w(tag, "could not create $TRASH_FOLDER_NAME in ${root.absolutePath}")
                return@withContext false
            }
        val sourceFile = File(noteUri)
        val result = fs.moveFile(sourceFile, trash)
        if (result == null) {
            // Try resolving parent from file directly
            val freshParent = sourceFile.parentFile
            val result2 = if (freshParent != null && freshParent != File(parentUri)) {
                fs.moveFile(sourceFile, trash)
            } else null
            if (result2 == null) {
                android.util.Log.w(tag, "moveFile returned null for $noteUri")
                return@withContext false
            }
        }
        val srcStill = sourceFile.exists()
        val destFile = File(trash, sourceFile.name)
        val destReadable = destFile.exists() && destFile.canRead()
        if (srcStill || !destReadable) {
            android.util.Log.w(tag, "post-move verify failed: srcStill=$srcStill destReadable=$destReadable")
            return@withContext false
        }
        runCatching { index?.delete(noteUri) }
        true
    }

    open suspend fun restoreFromTrash(noteUri: String): Boolean = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext false
        val trash = findTrashFolder(root) ?: return@withContext false
        val sourceFile = File(noteUri)
        fs.moveFile(sourceFile, root) ?: return@withContext false
        true
    }

    open suspend fun deletePermanently(noteUri: String): Boolean = withContext(io) {
        val ok = fs.deleteFile(noteUri)
        if (ok) runCatching { index?.delete(noteUri) }
        ok
    }

    open suspend fun moveTo(noteUri: String, parentUri: String, targetFolderUri: String): Boolean = withContext(io) {
        val targetDir = File(targetFolderUri).takeIf { it.isDirectory } ?: return@withContext false
        val sourceFile = File(noteUri)
        val moved = fs.moveFile(sourceFile, targetDir) != null
        if (!moved) {
            // Try finding the actual parent from the file's current location
            val currentParent = sourceFile.parentFile
            if (currentParent != null && currentParent.absolutePath != parentUri) {
                val retried = fs.moveFile(sourceFile, targetDir) != null
                if (retried) {
                    runCatching { index?.delete(noteUri) }
                    return@withContext true
                }
            }
        }
        if (moved) runCatching { index?.delete(noteUri) }
        moved
    }

    open suspend fun copyTo(noteUri: String, targetFolderUri: String): Boolean = withContext(io) {
        val targetDir = File(targetFolderUri).takeIf { it.isDirectory } ?: return@withContext false
        fs.copyFile(File(noteUri), targetDir) != null
    }

    /** Permanently delete every note in the trash folder. Returns the number removed. */
    open suspend fun emptyTrash(): Int = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext 0
        val trash = findTrashFolder(root) ?: return@withContext 0
        var removed = 0
        for (doc in trash.listFiles() ?: emptyArray()) {
            if (!doc.isFile) continue
            if (fs.deleteFile(doc.absolutePath)) {
                runCatching { index?.delete(doc.absolutePath) }
                removed++
            }
        }
        removed
    }

    /**
     * Rename the note's file to match its title. Returns the (possibly new) path.
     */
    open suspend fun renameToMatchTitle(
        currentUri: String, parent: String, desiredTitle: String,
        existingCreatedMillis: Long = 0L,
    ): String = fileMutex.withLock { withContext(io) {
        val current = File(currentUri)
        if (!current.exists()) return@withContext currentUri
        val currentName = current.name
        val ext = if (currentName.endsWith(".txt", ignoreCase = true)) ".txt" else ".md"
        val base = sanitizeFileName(desiredTitle)
        val desiredName = "$base$ext"
        if (currentName.equals(desiredName, ignoreCase = true)) return@withContext currentUri
        val parentDir = current.parentFile ?: return@withContext currentUri
        var attempt = desiredName
        var i = 2
        while (File(parentDir, attempt).exists()) {
            attempt = "$base ($i)$ext"; i++
            if (i > 50) break
        }
        val renamed = fs.renameFile(current, attempt) ?: return@withContext currentUri
        val newPath = renamed.absolutePath
        val idx = index
        if (idx != null) {
            runCatching { idx.delete(currentUri) }
            val text = fs.readText(newPath)
            val meta = extractMeta(newPath, parent, attempt, text, System.currentTimeMillis())
            val effectiveCreated = resolveCreatedMillis(meta.createdMillis, existingCreatedMillis, newPath)
            runCatching {
                idx.upsert(meta.path, meta.parent, titleFromFileName(attempt), text, meta.label, meta.tags,
                           meta.modifiedMillis, effectiveCreated)
            }
        }
        newPath
    } }

    /** Create a folder under the root, returning its path string for optimistic UI updates. */
    suspend fun createFolderReturningUri(name: String): String? = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext null
        val safe = sanitizeFileName(name, fallback = "Folder")
        if (File(root, safe).exists()) return@withContext null
        fs.ensureSubfolder(root, safe)?.absolutePath
    }
}

/**
 * Make a string safe to use as a file name while keeping every character that
 * filesystems actually allow — unicode letters (CJK, accents, emoji) included.
 */
internal fun sanitizeFileName(name: String, fallback: String = "Untitled"): String {
    val cleaned = name
        .replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trimStart('.')
        .trimEnd('.', ' ')
        .take(120)
    return cleaned.ifBlank { fallback }
}

internal fun isNoteFile(name: String) =
    name.endsWith(".md", ignoreCase = true) || name.endsWith(".txt", ignoreCase = true)

/**
 * Pick the best creation timestamp for a note's FTS entry.
 * Priority: frontmatter `created` > caller-supplied existing value > file birth time.
 * Extracting this as a named function makes it directly testable — without it,
 * a regression in write() or enrichOne() silently resets the displayed date to mtime.
 */
internal fun resolveCreatedMillis(metaCreated: Long, existingCreated: Long, filePath: String): Long = when {
    metaCreated > 0L -> metaCreated
    existingCreated > 0L -> existingCreated
    else -> fileCreationMillis(java.io.File(filePath))
}

/**
 * Read the file's birth time (creation time) via NIO BasicFileAttributes.
 * Falls back to [lastModified] if birth time is unavailable or looks like ctime
 * (ctime can be newer than mtime; birth time is always ≤ mtime).
 */
internal fun fileCreationMillis(file: java.io.File): Long {
    return try {
        val attrs = java.nio.file.Files.readAttributes(
            file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java
        )
        val btime = attrs.creationTime().toMillis()
        val mtime = file.lastModified()
        if (btime in 1L..mtime) btime else mtime
    } catch (_: Exception) {
        file.lastModified()
    }
}

/** Strip ".md" or ".txt" (case-insensitive) — used by the list to derive the title. */
internal fun titleFromFileName(fileName: String): String {
    val base = when {
        fileName.endsWith(".md", ignoreCase = true) -> fileName.dropLast(3)
        fileName.endsWith(".txt", ignoreCase = true) -> fileName.dropLast(4)
        else -> fileName
    }.trim()
    return base.ifBlank { "Untitled" }
}

/** modifiedMillis descending + path tiebreaker. */
internal val stableDisplayDesc: Comparator<Note> =
    compareByDescending<Note> { it.modifiedMillis }.then(compareBy { it.path })

/**
 * Reconstruct the folder tree from a flat note list using each note's `parent` path, so the
 * startup DB cache can show folders at the top instantly — before the file walk runs. The
 * walk still adds any empty folders (those containing no notes) a moment later.
 */
internal fun foldersFromNotes(notes: List<Note>, rootPath: String): List<FolderInfo> {
    val root = rootPath.trimEnd('/')
    val paths = LinkedHashSet<String>()
    for (n in notes) {
        var p = n.parent.trimEnd('/')
        // Add this note's folder and every ancestor up to (but not including) the root.
        while (p.startsWith("$root/")) {
            paths.add(p)
            val slash = p.lastIndexOf('/')
            if (slash <= 0) break
            p = p.substring(0, slash)
        }
    }
    return paths.mapNotNull { path ->
        val slash = path.lastIndexOf('/')
        val name = path.substring(slash + 1)
        if (name == TRASH_FOLDER_NAME || name == TRASH_FOLDER_LEGACY || name.startsWith(".")) {
            return@mapNotNull null
        }
        FolderInfo(
            path = path,
            parent = path.substring(0, slash),
            name = name,
            depth = path.removePrefix("$root/").count { it == '/' },
        )
    }.sortedBy { it.path }
}

private val RATING_ALT = NoteRating.entries.joinToString("|") { it.key }
private val RATING_STANDALONE_PATTERN = Regex("^#($RATING_ALT)$", RegexOption.IGNORE_CASE)
private val RATING_TOKEN_PATTERN = Regex("""(?<![A-Za-z0-9_/-])#($RATING_ALT)(?![A-Za-z0-9_/-])""", RegexOption.IGNORE_CASE)

/**
 * Apply or remove a rating hashtag in a note body.
 * Removes all existing rating hashtags (standalone lines and inline tokens, case-insensitive),
 * then appends the new rating at the bottom — or returns the cleaned body if rating is null.
 */
internal fun applyRatingToBody(text: String, rating: NoteRating?): String {
    val standalonePattern = RATING_STANDALONE_PATTERN
    val tokenPattern = RATING_TOKEN_PATTERN
    val lines = text.trimEnd().lines()
        .filter { !it.trim().matches(standalonePattern) }
    val cleaned = lines.joinToString("\n")
        .replace(tokenPattern, "")
        .lines().map { it.trimEnd() }.joinToString("\n")
        .trimEnd()
    return when {
        rating == null -> cleaned
        cleaned.isEmpty() -> "#${rating.key}"
        else -> "$cleaned\n\n#${rating.key}"
    }
}

data class FolderInfo(
    val path: String,
    val parent: String,
    val name: String,
    val depth: Int,
)

data class TreeSnapshot(
    val notes: List<Note>,
    val folders: List<FolderInfo>,
) {
    companion object { val EMPTY = TreeSnapshot(emptyList(), emptyList()) }
}
