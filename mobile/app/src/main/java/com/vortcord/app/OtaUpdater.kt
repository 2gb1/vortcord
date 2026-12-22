package com.vortcord.app

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class OtaUpdater(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "vortcord_ota_prefs"
        private const val KEY_VERSION = "bundle_version"
        private const val VERSION_URL = "https://raw.githubusercontent.com/2gb1/vortcord/main/dist/version.json"
        private const val BUNDLE_URL = "https://raw.githubusercontent.com/2gb1/vortcord/main/dist/vortcordMobile.js"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val otaDir: File = File(context.filesDir, "ota").apply { mkdirs() }
    private val otaBundleFile: File = File(otaDir, "vortcordMobile.js")

    @Volatile
    private var cachedBytes: ByteArray? = null

    private fun getApkLastUpdateTime(): Long {
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (_: Throwable) {
            0L
        }
    }

    fun getBundleBytes(): ByteArray {
        cachedBytes?.let { return it }
        val bytes = try {
            val apkUpdatedAt = getApkLastUpdateTime()
            if (otaBundleFile.exists() && apkUpdatedAt > 0L && otaBundleFile.lastModified() < apkUpdatedAt) {
                otaBundleFile.delete()
            }
            if (otaBundleFile.exists() && otaBundleFile.length() > 10_000) {
                otaBundleFile.readBytes()
            } else {
                context.assets.open("vortcord/vortcordMobile.js").use { it.readBytes() }
            }
        } catch (_: Throwable) {
            ByteArray(0)
        }
        if (bytes.isNotEmpty()) {
            cachedBytes = bytes
        }
        return bytes
    }

    fun checkAndDownloadUpdate(): String {
        return try {
            val verReq = Request.Builder()
                .url("$VERSION_URL?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()

            val latestVersion = client.newCall(verReq).execute().use { res ->
                if (!res.isSuccessful) return "Update check failed (${res.code})"
                val body = res.body?.string() ?: return "Empty version response"
                JSONObject(body).optString("version", "")
            }

            if (latestVersion.isBlank()) return "Already up to date"

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentVersion = prefs.getString(KEY_VERSION, "") ?: ""
            if (latestVersion == currentVersion && otaBundleFile.exists() && otaBundleFile.length() > 10_000) {
                return "vortcord is up to date"
            }

            val jsReq = Request.Builder()
                .url("$BUNDLE_URL?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()

            val downloaded = client.newCall(jsReq).execute().use { res ->
                if (!res.isSuccessful) return "Bundle download failed (${res.code})"
                res.body?.bytes() ?: return "Empty bundle"
            }

            if (downloaded.size < 20_000) {
                return "Downloaded bundle invalid"
            }

            val tmpFile = File(otaDir, "vortcordMobile.js.tmp")
            tmpFile.writeBytes(downloaded)
            if (otaBundleFile.exists()) otaBundleFile.delete()
            tmpFile.renameTo(otaBundleFile)

            cachedBytes = downloaded
            prefs.edit().putString(KEY_VERSION, latestVersion).apply()
            "Updated vortcord! Tap Reload App to apply"
        } catch (_: Throwable) {
            "Offline — using cached vortcord"
        }
    }
}
