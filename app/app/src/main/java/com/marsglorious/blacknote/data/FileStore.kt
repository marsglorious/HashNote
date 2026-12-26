package com.marsglorious.blacknote.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.File

private val Context.dataStore by preferencesDataStore(name = "blacknote_prefs")

open class FileStore(private val ctx: Context) {
    private val keyFolder = stringPreferencesKey("notes_folder_path")
    private val keyLegacyUri = stringPreferencesKey("notes_tree_uri")

    open suspend fun getFolderPath(): String? {
        ctx.dataStore.data.map { it[keyFolder] }.first()?.let { return it }
        // Migration from old SAF URI
        val legacy = ctx.dataStore.data.map { it[keyLegacyUri] }.first() ?: return null
        val path = safUriToPath(legacy) ?: return null
        saveFolderPath(path)
        return path
    }

    open suspend fun saveFolderPath(path: String) {
        ctx.dataStore.edit { prefs ->
            prefs[keyFolder] = path
            prefs.remove(keyLegacyUri)
        }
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

    open fun readText(path: String): String =
        runCatching { File(path).readText() }.getOrDefault("")

    open fun writeText(path: String, text: String): Boolean =
        runCatching { File(path).writeText(text); true }.getOrDefault(false)

    open fun createMarkdown(parent: File, fileName: String): File? {
        val safe = sanitizeFileName(fileName)
        return runCatching {
            File(parent, "$safe.md").also { it.createNewFile() }
        }.getOrNull()
    }

    open fun ensureSubfolder(parent: File, name: String): File? {
        val dir = File(parent, name)
        return if (dir.isDirectory || dir.mkdirs()) dir else null
    }

    open fun moveFile(source: File, targetDir: File): File? {
        val dest = File(targetDir, source.name)
        if (source.renameTo(dest)) return dest
        val copied = runCatching { source.copyTo(dest, overwrite = true) }.getOrNull() ?: return null
        val sameLength = copied.exists() && copied.length() == source.length()
        if (!sameLength || !source.delete()) {
            // A failed delete would leave two copies. Drop the copy and keep the original.
            runCatching { copied.delete() }
            return null
        }
        return copied
    }

    open fun copyFile(source: File, targetDir: File): File? {
        val dest = File(targetDir, source.name)
        return runCatching { source.copyTo(dest, overwrite = false) }.getOrNull()
    }

    open fun deleteFile(path: String): Boolean =
        runCatching { File(path).delete() }.getOrDefault(false)

    open fun renameFile(file: File, newName: String): File? {
        val dest = File(file.parent ?: return null, newName)
        return if (file.renameTo(dest)) dest else null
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
        ctx.contentResolver.openInputStream(uri)?.use { it.copyTo(dest.outputStream()) }
        if (dest.exists() && dest.length() > 0) dest.name else null
    }.getOrNull()

    private fun safUriToPath(uriString: String): String? =
        safUriToFilePath(uriString.toUri())
}

/**
 * Convert a SAF tree URI to an absolute file path on internal storage.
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
