package com.marsglorious.blacknote.real

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.blacknote.data.FileStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The REAL DataStore-backed FileStore: folder choice and settings survive a new instance.
 *
 * Runs on its own SDK level so it gets its own Robolectric sandbox (own static DataStore).
 * Older tests (e.g. ViewModelBasicTest) drive the real DataStore from a virtual-time
 * dispatcher and leave an edit suspended forever; sharing that instance made this test hang
 * when the whole suite ran.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SettingsPersistenceTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun folderPathAndPrefs_surviveANewFileStore() = runBlocking { withTimeout(30_000) {
        val a = FileStore(ctx)
        a.saveFolderPath("/storage/emulated/0/Notes")
        a.setPref("ui_sort_mode", "TITLE_ASC")
        val b = FileStore(ctx)
        assertEquals("/storage/emulated/0/Notes", b.getFolderPath())
        assertEquals("TITLE_ASC", b.getPref("ui_sort_mode"))
        assertNull(b.getPref("never_set"))
    } }

    @Test fun prefsOverwrite() = runBlocking { withTimeout(30_000) {
        val fs = FileStore(ctx)
        fs.setPref("ui_list_mode", "LIST"); fs.setPref("ui_list_mode", "COLLAGE")
        assertEquals("COLLAGE", FileStore(ctx).getPref("ui_list_mode"))
    } }
}
