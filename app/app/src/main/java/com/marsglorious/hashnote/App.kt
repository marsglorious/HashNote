package com.marsglorious.hashnote

import android.app.Application
import com.marsglorious.hashnote.data.NoteRepository
import com.marsglorious.hashnote.data.SearchIndex
import java.io.File

open class App : Application() {

    companion object {
        /** The search index / startup cache, in app-private storage. Rebuilt from the note files. */
        const val DB_NAME = "hashnote.db"
    }

    /** Null if the SQLite index failed to open — we then fall back to in-memory search. */
    var searchIndex: SearchIndex? = null
        private set

    val repository: NoteRepository by lazy { NoteRepository(this, searchIndex) }

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        try {
            val dbPath = File(filesDir, DB_NAME).absolutePath
            searchIndex = SearchIndex(dbPath)
        } catch (t: Throwable) {
            CrashReporter.report(this, "SearchIndex.init", t)
            searchIndex = null
        }
    }
}
