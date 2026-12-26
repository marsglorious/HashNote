package com.marsglorious.blacknote.update

/**
 * In-app update endpoints. nginx serves files from /var/www/d at
 * https://georealms.net/d/ and 301s /downloads/ to the /d/ index, so the
 * canonical URL is /d/ and redirects are refused.
 */
object UpdateUrls {
    const val LATEST_JSON = "https://georealms.net/d/latest.json"
    const val APK_PREFIX = "https://georealms.net/d/"

    fun isAllowedApkUrl(url: String): Boolean {
        if (!url.startsWith(APK_PREFIX)) return false
        val rest = url.removePrefix(APK_PREFIX)
        if (rest.isEmpty() || rest.startsWith("/")) return false
        if (".." in rest || "\\" in rest || "://" in rest || "?" in rest || "#" in rest) return false
        return rest.endsWith(".apk")
    }
}
