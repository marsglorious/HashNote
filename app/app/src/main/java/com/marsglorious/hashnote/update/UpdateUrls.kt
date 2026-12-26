package com.marsglorious.hashnote.update

/**
 * In-app update endpoints. nginx serves files from /var/www/d at
 * https://georealms.net/d/ and 301s /downloads/ to the /d/ index, so the
 * canonical URL is /d/ and redirects are refused.
 *
 * HashNote has its own update file and only installs hashnote.apk or hashnote-*.apk,
 * so it never offers another app's build.
 */
object UpdateUrls {
    const val LATEST_JSON = "https://georealms.net/d/hashnote-latest.json"
    const val APK_PREFIX = "https://georealms.net/d/"
    private const val APK_STABLE_NAME = "hashnote.apk"
    private const val APK_NAME_PREFIX = "hashnote-"

    fun isAllowedApkUrl(url: String): Boolean {
        if (!url.startsWith(APK_PREFIX)) return false
        val rest = url.removePrefix(APK_PREFIX)
        if (rest.isEmpty() || rest.startsWith("/")) return false
        if (".." in rest || "\\" in rest || "://" in rest || "?" in rest || "#" in rest || "/" in rest) return false
        if (rest != APK_STABLE_NAME && !rest.startsWith(APK_NAME_PREFIX)) return false
        return rest.endsWith(".apk")
    }
}
