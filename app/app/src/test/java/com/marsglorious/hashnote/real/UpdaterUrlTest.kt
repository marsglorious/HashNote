package com.marsglorious.hashnote.real

import com.marsglorious.hashnote.update.UpdateUrls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Which download URLs the in-app updater will accept. Complements AuditRegressionTest. */
class UpdaterUrlTest {
    @get:Rule val knownBugs = KnownBugRule()

    @Test fun acceptsOnlyApkFilesUnderTheDFolder() {
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-1.15.1.apk"))
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/latest.json"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-latest.json"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d//hashnote-evil.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/downloads/hashnote.apk"))
    }

    @Test fun rejectsLookalikeHostsAndSchemes() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net.evil.com/d/hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://evil.com/https://georealms.net/d/hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("http://georealms.net/d/hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("HTTPS://georealms.net/d/hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-x.apk?.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-x.apk#.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/../hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/a\\..\\hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/https://evil.com/hashnote-x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl(""))
    }

    @Test fun rejectsEncodedTraversal() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/%2e%2e/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-%2E%2E/x.apk"))
        // Without a real '/': an encoded "../" still must not get through.
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-%2e%2e%2fsecret.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-%2E%2E.apk"))
    }

    @Test fun acceptsOnlyHashNoteApkNames() {
        // The download folder also holds other apps' APKs; HashNote must never install one.
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/notes-1.16.0.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/agentdeck.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/sub/hashnote-1.16.0.apk"))
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/hashnote-1.16.0-abc1234.apk"))
    }

    @Test fun latestJsonIsTheCanonicalHttpsUrl() {
        assertTrue(UpdateUrls.LATEST_JSON == "https://georealms.net/d/hashnote-latest.json")
    }
}
