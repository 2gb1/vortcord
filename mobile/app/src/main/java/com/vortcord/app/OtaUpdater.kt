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
        private const val VERSION_FALLBACK_URL = "https://2gb1.github.io/vortcord/dist/version.json"
        private const val BUNDLE_URL = "https://raw.githubusercontent.com/2gb1/vortcord/main/dist/vortcordMobile.js"
        private const val BUNDLE_FALLBACK_URL = "https://2gb1.github.io/vortcord/dist/vortcordMobile.js"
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

    private fun fetchStringWithFallback(primaryUrl: String, fallbackUrl: String): String? {
        for (base in listOf(primaryUrl, fallbackUrl)) {
            try {
                val req = Request.Builder()
                    .url("$base?t=${System.currentTimeMillis()}")
                    .header("Cache-Control", "no-cache")
                    .build()
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val text = res.body?.string()
                        if (!text.isNullOrBlank()) return text
                    }
                }
            } catch (_: Throwable) { }
        }
        return null
    }

    private fun fetchBytesWithFallback(primaryUrl: String, fallbackUrl: String): ByteArray? {
        for (base in listOf(primaryUrl, fallbackUrl)) {
            try {
                val req = Request.Builder()
                    .url("$base?t=${System.currentTimeMillis()}")
                    .header("Cache-Control", "no-cache")
                    .build()
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val bytes = res.body?.bytes()
                        if (bytes != null && bytes.size >= 20_000) return bytes
                    }
                }
            } catch (_: Throwable) { }
        }
        return null
    }

    fun checkAndDownloadUpdate(): String {
        return try {
            val verBody = fetchStringWithFallback(VERSION_URL, VERSION_FALLBACK_URL)
                ?: return "Update check failed"
            val latestVersion = JSONObject(verBody).optString("version", "")

            if (latestVersion.isBlank()) return "Already up to date"

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val currentVersion = prefs.getString(KEY_VERSION, "") ?: ""
            if (latestVersion == currentVersion && otaBundleFile.exists() && otaBundleFile.length() > 10_000) {
                return "vortcord is up to date"
            }

            val downloaded = fetchBytesWithFallback(BUNDLE_URL, BUNDLE_FALLBACK_URL)
                ?: return "Bundle download failed"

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
