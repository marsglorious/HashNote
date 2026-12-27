package com.marsglorious.hashnote.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.util.Log
import androidx.core.content.FileProvider
import com.marsglorious.hashnote.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import javax.net.ssl.HttpsURLConnection

data class UpdateInfo(val version: String, val url: String)

/**
 * In-app updates from https://georealms.net/d/. HTTPS only, timeouts, no redirects, and only
 * HashNote's own APK names are accepted ([UpdateUrls.isAllowedApkUrl]).
 */
class Updater(private val app: Context) {

    /** A newer build than this one, or null (also on any error). */
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val conn = java.net.URL(UpdateUrls.LATEST_JSON).openConnection() as HttpsURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.instanceFollowRedirects = false
            if (conn.responseCode != 200) return@withContext null.also { Log.w(TAG, "check: HTTP ${conn.responseCode}") }
            val json = org.json.JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val url = json.getString("url")
            if (!UpdateUrls.isAllowedApkUrl(url)) return@withContext null.also { Log.w(TAG, "check: rejected url") }
            if (json.getInt("versionCode") <= BuildConfig.VERSION_CODE) null else UpdateInfo(json.getString("version"), url)
        } catch (e: Exception) {
            Log.w(TAG, "check failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Download [update] and open the system installer. Returns false when it failed. */
    suspend fun downloadAndInstall(update: UpdateInfo): Boolean = withContext(Dispatchers.IO) {
        if (!UpdateUrls.isAllowedApkUrl(update.url)) return@withContext false
        try {
            val dm = app.getSystemService(DownloadManager::class.java)
            val dest = File(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE)
            if (dest.exists()) dest.delete()
            val id = dm.enqueue(
                DownloadManager.Request(Uri.parse(update.url))
                    .setTitle("HashNote ${update.version}")
                    .setDescription("Downloading update…")
                    .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, APK_FILE)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            )
            val query = DownloadManager.Query().setFilterById(id)
            while (true) {
                delay(1_000)
                val status = dm.query(query).use { c ->
                    if (!c.moveToFirst()) null else c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                }
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> break
                    DownloadManager.STATUS_FAILED -> return@withContext false
                }
            }
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", dest)
            withContext(Dispatchers.Main) {
                app.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
                })
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "download failed: ${e.message}")
            false
        }
    }

    private companion object {
        const val TAG = "HashNote.updater"
        const val APK_FILE = "hashnote-update.apk"
    }
}

/**
 * Update endpoints. nginx serves /var/www/d at https://georealms.net/d/. HashNote has its own
 * update file and only installs hashnote.apk or hashnote-*.apk, so it never offers another app's build.
 */
object UpdateUrls {
    const val LATEST_JSON = "https://georealms.net/d/hashnote-latest.json"
    const val APK_PREFIX = "https://georealms.net/d/"

    fun isAllowedApkUrl(url: String): Boolean {
        if (!url.startsWith(APK_PREFIX)) return false
        val name = url.removePrefix(APK_PREFIX)
        // One plain file name: no folders, no "..", no query, and no %-encoding (so no encoded "..").
        if (name.any { it == '/' || it == '\\' || it == '%' || it == '?' || it == '#' } || ".." in name) return false
        return (name == "hashnote.apk" || name.startsWith("hashnote-")) && name.endsWith(".apk")
    }
}
