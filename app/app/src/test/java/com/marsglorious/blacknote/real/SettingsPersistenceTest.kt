package com.marsglorious.blacknote.real

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.marsglorious.blacknote.data.FileStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The REAL DataStore-backed FileStore: folder choice and settings survive a new instance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsPersistenceTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun folderPathAndPrefs_surviveANewFileStore() = runBlocking {
        val a = FileStore(ctx)
        a.saveFolderPath("/storage/emulated/0/Notes")
        a.setPref("ui_sort_mode", "TITLE_ASC")
        val b = FileStore(ctx)
        assertEquals("/storage/emulated/0/Notes", b.getFolderPath())
        assertEquals("TITLE_ASC", b.getPref("ui_sort_mode"))
        assertNull(b.getPref("never_set"))
    }

    @Test fun prefsOverwrite() = runBlocking {
        val fs = FileStore(ctx)
        fs.setPref("ui_list_mode", "LIST"); fs.setPref("ui_list_mode", "COLLAGE")
        assertEquals("COLLAGE", FileStore(ctx).getPref("ui_list_mode"))
    }
}
