package com.marsglorious.hashnote.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File
import java.nio.file.Files

private val Context.dataStore by preferencesDataStore(name = "hashnote_prefs")

open class FileStore(private val ctx: Context) {
    private val keyFolder = stringPreferencesKey("notes_folder_path")

    open suspend fun getFolderPath(): String? =
        ctx.dataStore.data.map { it[keyFolder] }.first()

    open suspend fun saveFolderPath(path: String) {
        ctx.dataStore.edit { prefs -> prefs[keyFolder] = path }
    }

    open suspend fun getRootFile(): File? =
        getFolderPath()?.let { File(it).takeIf { f -> f.isDirectory } }

    open suspend fun getPref(name: String): String? =
        runCatching { ctx.dataStore.data.map { it[stringPreferencesKey(name)] }.first() }.getOrNull()

    open suspend fun setPref(name: String, value: String) {
        runCatching { ctx.dataStore.edit { it[stringPreferencesKey(name)] = value } }
    }

    open fun readTextOrNull(path: String): String? =
        runCatching { File(path).readText() }.getOrNull()

    open fun writeText(path: String, text: String): Boolean =
        runCatching { File(path).writeText(text); true }.getOrDefault(false)

    open fun ensureSubfolder(parent: File, name: String): File? {
        val dir = File(parent, name)
        return if (dir.isDirectory || dir.mkdirs()) dir else null
    }

    open fun deleteFile(path: String): Boolean =
        runCatching { File(path).delete() }.getOrDefault(false)

    /**
     * Move (or rename) [source] into [targetDir] as "[base].ext", or "[base] (2).ext", … when that
     * name is taken. Never replaces an existing file: Files.move without REPLACE_EXISTING fails
     * instead, and the next free name is tried. A case-only rename goes through a temporary name,
     * because phone storage ignores case. Returns the new file, or null if nothing moved.
     */
    open fun moveNoClobber(source: File, targetDir: File, base: String = baseName(source.name)): File? =
        placeNoClobber(source, targetDir, base) { from, to ->
            if (to.parentFile == from.parentFile && to.name.equals(from.name, ignoreCase = true) && to.exists()) {
                if (!Files.isSameFile(from.toPath(), to.toPath())) throw java.nio.file.FileAlreadyExistsException(to.path)
                val tmp = File(from.parentFile, ".${from.name}.${System.nanoTime()}.tmp")
                Files.move(from.toPath(), tmp.toPath())
                Files.move(tmp.toPath(), to.toPath())
            } else {
                Files.move(from.toPath(), to.toPath())
            }
        }

    /** Copy [source] into [targetDir] under the first free name. Never replaces a file. */
    open fun copyNoClobber(source: File, targetDir: File): File? =
        placeNoClobber(source, targetDir, baseName(source.name)) { from, to -> Files.copy(from.toPath(), to.toPath()) }

    private fun placeNoClobber(source: File, targetDir: File, base: String, op: (File, File) -> Unit): File? {
        val ext = extOf(source.name)
        for (n in 1..999) {
            val dest = File(targetDir, numberedName(base, n, ext))
            if (dest.absolutePath == source.absolutePath) return source
            if (dest.exists() && !dest.name.equals(source.name, ignoreCase = true)) continue
            try {
                op(source, dest)
                return dest
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                continue
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    /**
     * Copy an image from a content URI into the note's attachments folder.
     * Returns the filename (e.g. "photo.jpg") on success, null on failure.
     * The attachment folder is created at {noteParentPath}/attachments/ automatically.
     */
    open fun copyUriToAttachments(uri: Uri, noteParentPath: String): String? = runCatching {
        val mime = ctx.contentResolver.getType(uri) ?: "image/jpeg"
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        val displayName = ctx.contentResolver.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        val baseName = displayName?.substringBeforeLast('.').takeIf { !it.isNullOrBlank() }
            ?: "image_${System.currentTimeMillis()}"
        val attachDir = File(noteParentPath, "attachments").also { it.mkdirs() }
        var dest = File(attachDir, "$baseName.$ext")
        var counter = 1
        while (dest.exists()) { dest = File(attachDir, "${baseName}_$counter.$ext"); counter++ }
        ctx.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
        if (dest.exists() && dest.length() > 0) dest.name else null
    }.getOrNull()
}

/**
 * Convert the folder picker's tree URI to an absolute file path on internal storage.
 * Returns null for SD card and cloud storage URIs — those can't be accessed
 * via java.io.File regardless of permissions.
 */
fun safUriToFilePath(uri: Uri): String? = runCatching {
    val docId = DocumentsContract.getTreeDocumentId(uri) ?: return null
    val colon = docId.indexOf(':')
    if (colon < 0) return null
    val volume = docId.substring(0, colon)
    val rel = docId.substring(colon + 1)
    if (volume == "primary") "${Environment.getExternalStorageDirectory()}/$rel"
    else null
}.getOrNull()

/** "Name" for "Name.md" / "Name.txt"; the whole name for anything else. */
internal fun baseName(fileName: String): String = fileName.removeSuffix(extOf(fileName))

/** ".md" or ".txt" (as written in [fileName]), or "" when it has neither. */
internal fun extOf(fileName: String): String = when {
    fileName.endsWith(".md", ignoreCase = true) -> fileName.takeLast(3)
    fileName.endsWith(".txt", ignoreCase = true) -> fileName.takeLast(4)
    else -> ""
}

internal fun numberedName(base: String, n: Int, ext: String) = if (n == 1) "$base$ext" else "$base ($n)$ext"

/** File names may be at most 255 bytes. Leave room for " (999).txt". */
internal const val MAX_BASE_BYTES = 240

/** Cut [s] to at most [maxBytes] UTF-8 bytes without splitting a character. */
internal fun truncateUtf8(s: String, maxBytes: Int): String {
    var bytes = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val len = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
        if (bytes + len > maxBytes) break
        bytes += len
        i += Character.charCount(cp)
    }
    return s.substring(0, i)
}
