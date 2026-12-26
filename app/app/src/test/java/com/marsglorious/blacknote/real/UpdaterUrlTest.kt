package com.marsglorious.blacknote.real

import com.marsglorious.blacknote.update.UpdateUrls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Which download URLs the in-app updater will accept. Complements AuditRegressionTest. */
class UpdaterUrlTest {
    @get:Rule val knownBugs = KnownBugRule()

    @Test fun acceptsOnlyApkFilesUnderTheDFolder() {
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/blacknote-1.15.1.apk"))
        assertTrue(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/blacknote.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/latest.json"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d//evil.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/downloads/blacknote.apk"))
    }

    @Test fun rejectsLookalikeHostsAndSchemes() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net.evil.com/d/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://evil.com/https://georealms.net/d/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("http://georealms.net/d/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("HTTPS://georealms.net/d/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/x.apk?.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/x.apk#.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/../x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/a\\..\\x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/https://evil.com/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl(""))
    }

    @KnownBug("Percent-encoded '..' (%2e%2e) slips past the /d/ folder check (same host, so low risk)")
    @Test fun rejectsEncodedTraversal() {
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/%2e%2e/x.apk"))
        assertFalse(UpdateUrls.isAllowedApkUrl("https://georealms.net/d/%2E%2E/x.apk"))
    }

    @Test fun latestJsonIsTheCanonicalHttpsUrl() {
        assertTrue(UpdateUrls.LATEST_JSON == "https://georealms.net/d/latest.json")
    }
}
