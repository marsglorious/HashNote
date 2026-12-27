package com.marsglorious.hashnote.data

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Every note-file operation (docs/PLAN.md §1, §4, §5). The files in the chosen folder are the
 * truth; [index] is kept in step with every change here, and re-reads files changed elsewhere.
 * Changes run one at a time under [fileMutex] and never overwrite an existing file.
 */
open class NoteRepository(
    private val ctx: Context,
    private val index: SearchIndex?,
    val fs: FileStore = FileStore(ctx),
    /** File and index work runs here. Tests pass their test dispatcher to keep virtual time. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
) {
    private val fileMutex = Mutex()

    /** Every note-file change runs here: one at a time, off the main thread. */
    private suspend fun <T> locked(block: suspend () -> T): T = fileMutex.withLock { withContext(io) { block() } }

    /** The notes as last indexed, for an instant list at start-up. May be stale until [refreshTree]. */
    suspend fun cachedNotes(): List<Note> = withContext(io) {
        runCatching { index?.all() }.getOrNull().orEmpty().sortedWith(stableDisplayDesc)
    }

    /**
     * Walk the folder: every note file (title, folder, file time) and every folder. Index rows are
     * dropped only for files that no longer exist on disk, so a rename during the walk cannot lose a note.
     */
    open suspend fun refreshTree(): TreeSnapshot = withContext(io) {
        val root = fs.getRootFile() ?: return@withContext TreeSnapshot.EMPTY
        val notes = mutableListOf<Note>()
        val folders = mutableListOf<FolderInfo>()
        walk(root, notes, folders, depth = 0)
        val idx = index
        if (idx != null) runCatching {
            val alive = notes.mapTo(HashSet()) { it.path }
            for (p in idx.paths()) if (p !in alive && !File(p).exists()) idx.delete(p)
        }
        TreeSnapshot(notes.sortedWith(stableDisplayDesc), folders)
    }

    private fun walk(dir: File, notes: MutableList<Note>, folders: MutableList<FolderInfo>, depth: Int) {
        for (f in dir.listFiles().orEmpty()) {
            if (f.isDirectory) {
                if (f.name == TRASH_FOLDER_NAME || f.name == TRASH_FOLDER_LEGACY || f.name.startsWith(".")) continue
                val before = notes.size
                val at = folders.size
                walk(f, notes, folders, depth + 1)
                // An image folder with no notes in it is not shown as a folder.
                if (f.name.equals(ATTACHMENTS, ignoreCase = true) && notes.size == before) continue
                folders.add(at, FolderInfo(f.absolutePath, dir.absolutePath, f.name, depth))
            } else if (f.isFile && isNoteFile(f.name)) {
                notes += Note(f.absolutePath, dir.absolutePath, titleFromFileName(f.name), "", f.lastModified(), 0L, emptyList(), null)
            }
        }
    }

    private fun findTrashFolder(root: File): File? =
        File(root, TRASH_FOLDER_NAME).takeIf { it.isDirectory } ?: File(root, TRASH_FOLDER_LEGACY).takeIf { it.isDirectory }

    open suspend fun refreshTrash(): List<Note> = withContext(io) {
        val trash = fs.getRootFile()?.let { findTrashFolder(it) } ?: return@withContext emptyList()
        trash.listFiles().orEmpty().filter { it.isFile && isNoteFile(it.name) }
            .map { Note(it.absolutePath, trash.absolutePath, titleFromFileName(it.name), "", it.lastModified(), 0L, emptyList(), null) }
            .sortedWith(stableDisplayDesc)
    }

    /**
     * The one search (docs/PLAN.md §3) over [notes]: every word must match, best first, newest
     * first on ties, no cap. Bodies come from the index; without one, the list preview is used.
     */
    open suspend fun search(query: String, notes: List<Note>): List<SearchHit> = withContext(cpu) {
        val words = NoteSearch.words(query)
        if (words.isEmpty()) return@withContext emptyList()
        val byPath = notes.associateBy { it.path }
        val hits = ArrayList<SearchHit>()
        fun consider(n: Note, tags: List<String>, body: String) {
            val score = NoteSearch.score(words, n.title, tags, body) ?: return
            hits += NoteSearch.hit(words, score, n.path, n.title, n.preview, body)
        }
        val idx = index
        if (idx != null) {
            runCatching { idx.candidates(words) { path, tags, body -> byPath[path]?.let { consider(it, tags, body) } } }
        } else {
            for (n in notes) consider(n, n.tags, n.preview)
        }
        hits.sortedWith(
            compareByDescending<SearchHit> { it.score }
                .thenByDescending { byPath[it.path]?.modifiedMillis ?: 0L }
                .thenBy { it.path }
        )
    }

    open suspend fun read(path: String): String? = withContext(io) { fs.readTextOrNull(path) }

    /** Read a note's file into the list and the index. [knownCreated] keeps an already known created date. */
    open suspend fun readNote(path: String, knownCreated: Long = 0L): Note? = locked { indexFile(File(path), knownCreated) }

    /** Write [text] to the note at [path] and index it. */
    open suspend fun write(path: String, parent: String, text: String, existingCreatedMillis: Long = 0L): Boolean = locked {
        if (!fs.writeText(path, text)) return@locked false
        indexFile(File(path), existingCreatedMillis, text)
        true
    }

    open suspend fun copyImageToAttachments(uri: android.net.Uri, noteParentPath: String): String? =
        withContext(io) { fs.copyUriToAttachments(uri, noteParentPath) }

    /** Set (or clear) the rating tag of a note that is not open. No write when it is already set. */
    open suspend fun setRating(path: String, rating: NoteRating?, existingCreatedMillis: Long = 0L): Boolean = locked {
        val text = fs.readTextOrNull(path) ?: return@locked false
        val updated = applyRatingToBody(text, rating)
        if (updated == text) return@locked true
        if (!fs.writeText(path, updated)) return@locked false
        indexFile(File(path), existingCreatedMillis, updated)
        true
    }

    /** Make an empty "Untitled.md" ("Untitled 2.md", …) in [parentFolder] or the root. */
    open suspend fun create(parentFolder: String?): Pair<String, String>? = locked {
        val root = fs.getRootFile() ?: return@locked null
        val target = parentFolder?.let { File(it) }?.takeIf { it.isDirectory } ?: root
        for (i in 1..999) {
            val f = File(target, if (i == 1) "Untitled.md" else "Untitled $i.md")
            if (runCatching { f.createNewFile() }.getOrDefault(false)) return@locked f.absolutePath to target.absolutePath
        }
        null
    }

    /** Move a note into Trash, under a free name. Returns false (and changes nothing) on failure. */
    open suspend fun moveToTrash(path: String): Boolean = locked {
        val root = fs.getRootFile() ?: return@locked false
        val trash = findTrashFolder(root) ?: fs.ensureSubfolder(root, TRASH_FOLDER_NAME) ?: return@locked false
        fs.moveNoClobber(File(path), trash) ?: return@locked false
        runCatching { index?.delete(path) }
        true
    }

    /** Move a trashed note back to the notes folder, under a free name. */
    open suspend fun restoreFromTrash(path: String): Boolean = locked {
        val root = fs.getRootFile() ?: return@locked false
        val restored = fs.moveNoClobber(File(path), root) ?: return@locked false
        indexFile(restored, 0L)
        true
    }

    open suspend fun deletePermanently(path: String): Boolean = locked {
        val ok = fs.deleteFile(path)
        if (ok) runCatching { index?.delete(path) }
        ok
    }

    /** Move a note into [targetFolder], under a free name. Returns the new path, or null. */
    open suspend fun moveTo(path: String, targetFolder: String): String? = locked {
        val targetDir = File(targetFolder).takeIf { it.isDirectory } ?: return@locked null
        val moved = fs.moveNoClobber(File(path), targetDir) ?: return@locked null
        runCatching { index?.move(path, moved.absolutePath, targetDir.absolutePath, titleFromFileName(moved.name)) }
        moved.absolutePath
    }

    open suspend fun copyTo(path: String, targetFolder: String): Boolean = locked {
        val targetDir = File(targetFolder).takeIf { it.isDirectory } ?: return@locked false
        val copy = fs.copyNoClobber(File(path), targetDir) ?: return@locked false
        indexFile(copy, 0L)
        true
    }

    /** Permanently delete every note in the trash folder. Returns the number removed. */
    open suspend fun emptyTrash(): Int = locked {
        val trash = fs.getRootFile()?.let { findTrashFolder(it) } ?: return@locked 0
        trash.listFiles().orEmpty().count { it.isFile && fs.deleteFile(it.absolutePath) }
    }

    /**
     * Rename the note's file to [title] (cleaned, cut to fit). Keeps a "Name (2)" style name
     * when the name is taken. Returns the new path (the old one if the name already fits),
     * or null if the rename failed.
     */
    open suspend fun rename(path: String, title: String): String? = locked {
        val current = File(path)
        if (!current.exists()) return@locked null
        val base = sanitizeFileName(title)
        if (baseName(current.name) == base) return@locked path
        val renamed = fs.moveNoClobber(current, current.parentFile ?: return@locked null, base) ?: return@locked null
        if (renamed.absolutePath != path) {
            runCatching { index?.move(path, renamed.absolutePath, renamed.parent, titleFromFileName(renamed.name)) }
        }
        renamed.absolutePath
    }

    /** Make a folder in the notes folder. Null when it already exists or cannot be made. */
    open suspend fun createFolder(name: String): String? = locked {
        val root = fs.getRootFile() ?: return@locked null
        val dir = File(root, sanitizeFileName(name, fallback = "Folder"))
        if (dir.exists()) null else fs.ensureSubfolder(root, dir.name)?.absolutePath
    }

    /** Read [file] (unless its [text] is given) and store it in the index. Returns it as a list note. */
    private fun indexFile(file: File, knownCreated: Long, text: String? = null): Note? {
        val body = text ?: fs.readTextOrNull(file.absolutePath) ?: return null
        val meta = extractMeta(file.absolutePath, file.parent ?: "", file.name, body, file.lastModified())
        val note = meta.copy(createdMillis = resolveCreatedMillis(meta.createdMillis, knownCreated, file.absolutePath))
        runCatching { index?.upsert(note, body) }
        return note
    }

    private companion object {
        const val ATTACHMENTS = "attachments"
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
    return truncateUtf8(cleaned, MAX_BASE_BYTES).trimEnd('.', ' ').ifBlank { fallback }
}

internal fun isNoteFile(name: String) =
    name.endsWith(".md", ignoreCase = true) || name.endsWith(".txt", ignoreCase = true)

/**
 * Pick the best creation timestamp for a note's FTS entry.
 * Priority: frontmatter `created` > caller-supplied existing value > file birth time.
 * Extracting this as a named function makes it directly testable — without it,
 * a regression in write() or readNote() silently resets the displayed date to mtime.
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

/** Set or clear the rating tag (#junk/#low/#medium/#good): any old rating tag is removed first. */
internal fun applyRatingToBody(text: String, rating: NoteRating?): String {
    val cleaned = Hashtags.remove(text, NoteRating.entries.map { it.key })
    return if (rating == null) cleaned else Hashtags.append(cleaned, rating.key)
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
