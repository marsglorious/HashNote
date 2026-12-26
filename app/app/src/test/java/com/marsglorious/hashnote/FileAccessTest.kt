package com.marsglorious.hashnote

import androidx.core.net.toUri
import com.marsglorious.hashnote.data.safUriToFilePath
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAF URI → file-path conversion tests — requires Robolectric for Environment APIs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileAccessTest {

    @Test
    fun safUriToFilePath_convertsInternalStorageUri() {
        val uri = "content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FNotes".toUri()
        val path = safUriToFilePath(uri)
        assertTrue("Should be non-null for the primary volume, got: $path", path != null)
        assertTrue("Should end with Documents/Notes, got: $path", path?.endsWith("Documents/Notes") == true)
    }

    @Test
    fun safUriToFilePath_returnsNullForSdCard() {
        val uri = "content://com.android.externalstorage.documents/tree/1234-5678%3ANotes".toUri()
        val path = safUriToFilePath(uri)
        assertNull("SD card URI should return null — not accessible via java.io.File", path)
    }

    @Test
    fun safUriToFilePath_returnsNullForCloudStorage() {
        val uri = "content://com.google.android.apps.docs.storage/document/abc123".toUri()
        val path = safUriToFilePath(uri)
        assertNull("Cloud storage URI should return null", path)
    }
}
