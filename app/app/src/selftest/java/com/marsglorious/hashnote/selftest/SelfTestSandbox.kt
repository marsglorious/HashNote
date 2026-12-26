package com.marsglorious.hashnote.selftest

import android.content.Context
import com.marsglorious.hashnote.data.FileStore
import java.io.File
import java.util.UUID

/**
 * Safety rules for the on-device test run. The self test must never read, change or delete
 * the user's real notes, so every path it touches is checked here first.
 *
 * A target is allowed only when ALL of these hold:
 *  1. Its canonical path (symlinks resolved) is strictly inside one of [allowedBases]
 *     (the test app's own private folders).
 *  2. Its last path segment starts with [SANDBOX_PREFIX].
 *  3. It is not equal to, inside, or a parent of any [protectedPaths] entry
 *     (the real notes folder, the private folders of the real app and of the app it
 *     replaced, shared storage roots).
 * Path comparisons are by whole path segments, so ".../com.marsglorious.hashnote.selftest"
 * is never mistaken for being inside ".../com.marsglorious.hashnote" or the other way round.
 */
object SelfTestGuard {
    const val SANDBOX_PREFIX = "hashnote-selftest-"
    const val MARKER_NAME = ".hashnote-selftest-marker"

    /** Package name of the notes app before it was renamed to HashNote. */
    const val OLD_REAL_PACKAGE = "com.marsglorious.blacknote"

    /** Returns null when [target] is safe to use, otherwise the reason it is refused. */
    fun refusal(target: File, allowedBases: List<File>, protectedPaths: List<File>): String? {
        val t = canonical(target) ?: return "cannot resolve target path"
        if (!t.name.startsWith(SANDBOX_PREFIX)) return "target folder name must start with $SANDBOX_PREFIX"
        val bases = allowedBases.mapNotNull { canonical(it) }
        if (bases.isEmpty()) return "no allowed base folder"
        if (bases.none { isStrictlyInside(t, it) }) return "target is outside the test app's private folders"
        for (p in protectedPaths.mapNotNull { canonical(it) }) {
            if (t == p) return "target IS a protected location ($p)"
            if (isStrictlyInside(t, p)) return "target is inside a protected location ($p)"
            if (isStrictlyInside(p, t)) return "target contains a protected location ($p)"
        }
        return null
    }

    /** Throws if [target] is not a safe sandbox. */
    fun require(target: File, allowedBases: List<File>, protectedPaths: List<File>) {
        refusal(target, allowedBases, protectedPaths)?.let { throw SecurityException("Self test refused: $it") }
    }

    /** The test app's own private folders: the only places a sandbox may live. */
    fun allowedBases(ctx: Context): List<File> =
        listOfNotNull(ctx.filesDir, ctx.cacheDir, ctx.getExternalFilesDir(null))

    /**
     * Places that must never be touched: the real app's private folders and, when known, the
     * real notes folder. Shared storage in general is excluded by rule 1 (a sandbox must be
     * inside this app's own private folders), so it does not need listing here.
     */
    fun protectedPaths(ctx: Context, realNotesFolder: String?): List<File> {
        val realPkg = ctx.packageName.removeSuffix(".selftest")
        val out = mutableListOf<File>()
        if (realPkg != ctx.packageName) {
            // Only when running as the separate test app: the real apps' folders are siblings.
            // The app before the rename may still be installed beside it, so both are protected.
            for (pkg in listOf(realPkg, OLD_REAL_PACKAGE).distinct()) {
                ctx.filesDir.parentFile?.parentFile?.let { out += File(it, pkg) }       // /data/user/0/<real>
                ctx.getExternalFilesDir(null)?.parentFile?.parentFile?.let { out += File(it, pkg) } // Android/data/<real>
                out += File("/data/data/$pkg")
            }
        }
        realNotesFolder?.takeIf { it.isNotBlank() }?.let { out += File(it) }
        return out
    }

    internal fun canonical(f: File): File? = runCatching { f.canonicalFile }.getOrNull()

    internal fun isStrictlyInside(child: File, parent: File): Boolean {
        val c = child.toPath().normalize()
        val p = parent.toPath().normalize()
        return c != p && c.startsWith(p)   // Path.startsWith compares whole segments
    }
}

/**
 * A fresh, uniquely named folder for one test run, plus its own SQLite index file.
 * Created by [create], which runs the guard; [destroy] re-checks the guard and the marker
 * file before deleting, so it can only ever remove a folder this code made.
 */
class SelfTestSandbox private constructor(
    val dir: File,
    val notesDir: File,
    val dbFile: File,
    private val allowedBases: List<File>,
    private val protectedPaths: List<File>,
    private val runId: String,
) {
    companion object {
        fun create(base: File, allowedBases: List<File>, protectedPaths: List<File>): SelfTestSandbox {
            val runId = UUID.randomUUID().toString().take(8)
            val dir = File(base, SelfTestGuard.SANDBOX_PREFIX + System.currentTimeMillis() + "-" + runId)
            SelfTestGuard.require(dir, allowedBases, protectedPaths)
            if (dir.exists()) throw SecurityException("Self test refused: sandbox folder already exists")
            if (!dir.mkdirs()) throw IllegalStateException("could not create sandbox folder")
            File(dir, SelfTestGuard.MARKER_NAME).writeText(runId)
            val notes = File(dir, "notes").apply { mkdirs() }
            val db = File(dir, "selftest-index.db")
            return SelfTestSandbox(dir, notes, db, allowedBases, protectedPaths, runId)
        }

        fun forApp(ctx: Context, realNotesFolder: String? = null): SelfTestSandbox {
            val bases = SelfTestGuard.allowedBases(ctx)
            val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            return create(base, bases, SelfTestGuard.protectedPaths(ctx, realNotesFolder))
        }

        /** Remove sandboxes left by a run that crashed. Only marked sandbox folders are touched. */
        fun sweepStale(base: File, allowedBases: List<File>, protectedPaths: List<File>): Int {
            var removed = 0
            for (d in base.listFiles() ?: emptyArray()) {
                if (!d.isDirectory || !d.name.startsWith(SelfTestGuard.SANDBOX_PREFIX)) continue
                if (SelfTestGuard.refusal(d, allowedBases, protectedPaths) != null) continue
                if (!File(d, SelfTestGuard.MARKER_NAME).isFile) continue
                if (d.deleteRecursively()) removed++
            }
            return removed
        }
    }

    /** Re-run the guard on this sandbox; null when it is still safe. */
    fun recheck(): String? = SelfTestGuard.refusal(dir, allowedBases, protectedPaths)

    /** Every file and folder in the sandbox was created by this run; delete them all. */
    fun destroy(): Boolean {
        if (SelfTestGuard.refusal(dir, allowedBases, protectedPaths) != null) return false
        val marker = File(dir, SelfTestGuard.MARKER_NAME)
        if (!marker.isFile || marker.readText() != runId) return false
        return dir.deleteRecursively()
    }

    /** Throws unless [path] is inside this sandbox. Used before every bulk file operation. */
    fun requireInside(path: File) {
        val c = SelfTestGuard.canonical(path) ?: throw SecurityException("unresolvable path")
        val d = SelfTestGuard.canonical(dir) ?: throw SecurityException("unresolvable sandbox")
        if (!SelfTestGuard.isStrictlyInside(c, d)) throw SecurityException("Self test refused: path outside sandbox")
    }
}

/**
 * FileStore whose notes folder is fixed to the sandbox and whose settings live in memory.
 * It never reads or writes the app's DataStore, so the self test cannot change any setting
 * of the app it runs in, and getFolderPath() can never return the real notes folder.
 */
open class SandboxFileStore(ctx: Context, private val folder: String) : FileStore(ctx) {
    private val prefs = java.util.concurrent.ConcurrentHashMap<String, String>()
    override suspend fun getFolderPath(): String = folder
    override suspend fun saveFolderPath(path: String) {
        require(path == folder) { "self test may not switch the notes folder" }
    }
    override suspend fun getPref(name: String): String? = prefs[name]
    override suspend fun setPref(name: String, value: String) { prefs[name] = value }
    fun prefsSnapshot(): Map<String, String> = HashMap(prefs)
    fun restorePrefs(from: Map<String, String>) { prefs.clear(); prefs.putAll(from) }
}

/** SandboxFileStore that counts note-file writes, so tests can catch needless rewrites. */
class CountingSandboxFileStore(ctx: Context, folder: String) : SandboxFileStore(ctx, folder) {
    val writes = java.util.concurrent.atomic.AtomicInteger()
    override fun writeText(path: String, text: String): Boolean {
        writes.incrementAndGet()
        return super.writeText(path, text)
    }
    fun resetCounts() { writes.set(0) }
}
