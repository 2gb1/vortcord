package com.vortcord.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    companion object {
        private const val DISCORD_APP_URL = "https://discord.com/app"
        private const val BUNDLE_PATH = "/__vortcord_bundle__.js"
        private const val CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val INJECT_TAG =
            "<script>try{if(navigator.serviceWorker){navigator.serviceWorker.getRegistrations().then(function(r){r.forEach(function(x){x.unregister()})})}}catch(e){}</script><script src=\"$BUNDLE_PATH\"></script>"
    }

    private lateinit var webView: WebView
    private lateinit var splashOverlay: LinearLayout
    private lateinit var otaUpdater: OtaUpdater

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingWebPermission: PermissionRequest? = null
    private var splashHidden = false
    private var lastBackPressAt = 0L

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = filePathCallback
        filePathCallback = null
        if (cb == null) return@registerForActivityResult

        val data = result.data
        val uris = mutableListOf<Uri>()
        if (result.resultCode == RESULT_OK && data != null) {
            val clip = data.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i)?.uri?.let { uris.add(it) }
                }
            } else {
                data.data?.let { uris.add(it) }
            }
        }
        cb.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val req = pendingWebPermission
        pendingWebPermission = null
        if (req != null) {
            val grantedResources = req.resources.filter { res ->
                when (res) {
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> grants[Manifest.permission.RECORD_AUDIO] == true
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> grants[Manifest.permission.CAMERA] == true
                    else -> true
                }
            }
            if (grantedResources.isNotEmpty()) {
                req.grant(grantedResources.toTypedArray())
            } else {
                req.deny()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        window.statusBarColor = Color.parseColor("#090912")
        window.navigationBarColor = Color.parseColor("#090912")

        otaUpdater = OtaUpdater(applicationContext)
        webView = findViewById(R.id.vortWebView)
        splashOverlay = findViewById(R.id.splashOverlay)

        // Pre-warm bundled JS bytes off the UI thread
        ioExecutor.execute {
            otaUpdater.getBundleBytes()
        }

        configureWebView()
        registerBackNavigation()

        val initialUrl = resolveStartUrl(intent)
        webView.loadUrl(initialUrl)

        // Safety timeout so splash never stays stuck on slow networks
        mainHandler.postDelayed({ hideSplash() }, 6500)

        // Check GitHub for silent OTA plugin/UI updates after boot settles
        mainHandler.postDelayed({
            ioExecutor.execute {
                otaUpdater.checkAndDownloadUpdate()
            }
        }, 9000)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = resolveStartUrl(intent)
        if (url != DISCORD_APP_URL) {
            webView.loadUrl(url)
        }
    }

    private fun resolveStartUrl(intent: Intent?): String {
        val data = intent?.data?.toString()
        if (!data.isNullOrBlank() && (data.startsWith("https://discord.com") || data.startsWith("https://discord.gg"))) {
            return data
        }
        return DISCORD_APP_URL
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.setBackgroundColor(Color.parseColor("#090912"))
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.allowFileAccess = true
        settings.allowContentAccess = true
        settings.loadWithOverviewMode = false
        settings.useWideViewPort = true
        settings.textZoom = 100
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.setSupportZoom(false)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        // Use clean Desktop Chrome UA so Discord enables full WebRTC Voice Channels (Discord blocks voice on Mobile UA)
        settings.userAgentString = CHROME_UA
        WebView.setWebContentsDebuggingEnabled(true)

        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(VortcordJsBridge(), "VortcordMobile")

        // Native Chromium document_start injection (guarantees vortcord hooks webpack BEFORE Discord boots)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val bundleBytes = otaUpdater.getBundleBytes()
            if (bundleBytes.isNotEmpty()) {
                try {
                    WebViewCompat.addDocumentStartJavaScript(
                        webView,
                        String(bundleBytes, Charsets.UTF_8),
                        setOf("https://discord.com", "https://ptb.discord.com", "https://canary.discord.com")
                    )
                } catch (_: Throwable) { }
            }
        }

        webView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                val url = uri.toString()
                val host = uri.host?.lowercase() ?: ""

                // 1) Serve local vortcordMobile.js bundle on same-origin Discord path (avoids fake-host DNS/CORP failures)
                if (uri.path == BUNDLE_PATH) {
                    val bytes = otaUpdater.getBundleBytes()
                    val headers = mapOf(
                        "Access-Control-Allow-Origin" to "*",
                        "Cache-Control" to "no-store"
                    )
                    return WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        200,
                        "OK",
                        headers,
                        ByteArrayInputStream(bytes)
                    )
                }

                // 2) Block telemetry & analytics to save battery, data, and RAM
                if (isBlockedTelemetry(host, uri.path ?: "")) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        204,
                        "No Content",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }

                // 3) Intercept main Discord HTML document, strip CSP, and inject vortcord before webpack runs
                if (
                    request.isForMainFrame &&
                    request.method.equals("GET", ignoreCase = true) &&
                    (host == "discord.com" || host == "ptb.discord.com" || host == "canary.discord.com")
                ) {
                    return interceptAndInjectDiscordHtml(url, request)
                }

                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host?.lowercase() ?: return false
                if (
                    host == "discord.com" ||
                    host.endsWith(".discord.com") ||
                    host == "discord.gg" ||
                    host == "discordapp.com" ||
                    host.endsWith(".discordapp.com")
                ) {
                    return false
                }
                openExternalUrl(uri.toString())
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && url != null && url.contains("discord.com")) {
                    // Guaranteed CSP-bypassing fallback if HTML interception was skipped
                    view.evaluateJavascript("Boolean(window.__VORTCORD_MOBILE_LOADED__)") { loaded ->
                        if (loaded != "true") {
                            ioExecutor.execute {
                                val jsBytes = otaUpdater.getBundleBytes()
                                if (jsBytes.isNotEmpty()) {
                                    val jsText = String(jsBytes, Charsets.UTF_8)
                                    mainHandler.post {
                                        view.evaluateJavascript(jsText, null)
                                    }
                                }
                            }
                        }
                    }
                }
                mainHandler.postDelayed({ hideSplash() }, 700)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                mainHandler.post {
                    val needed = mutableListOf<String>()
                    for (res in request.resources) {
                        if (res == PermissionRequest.RESOURCE_AUDIO_CAPTURE &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.RECORD_AUDIO)
                        }
                        if (res == PermissionRequest.RESOURCE_VIDEO_CAPTURE &&
                            ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                        ) {
                            needed.add(Manifest.permission.CAMERA)
                        }
                    }

                    if (needed.isEmpty()) {
                        request.grant(request.resources)
                    } else {
                        pendingWebPermission = request
                        permissionLauncher.launch(needed.toTypedArray())
                    }
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    fileChooserLauncher.launch(intent)
                    true
                } catch (_: Throwable) {
                    this@MainActivity.filePathCallback = null
                    false
                }
            }
        }
    }

    private fun isBlockedTelemetry(host: String, path: String): Boolean {
        if (host.endsWith("sentry.io") || host.endsWith("google-analytics.com") || host.endsWith("doubleclick.net")) {
            return true
        }
        if (host.endsWith("discord.com") && (path.contains("/science") || path.contains("/metrics") || path.contains("/track"))) {
            return true
        }
        return false
    }

    private fun interceptAndInjectDiscordHtml(url: String, request: WebResourceRequest): WebResourceResponse? {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
            val cookies = CookieManager.getInstance().getCookie(url)
            if (!cookies.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookies)
            }
            request.requestHeaders?.forEach { (k, v) ->
                if (
                    !k.equals("Accept-Encoding", ignoreCase = true) &&
                    !k.equals("Host", ignoreCase = true) &&
                    !k.equals("User-Agent", ignoreCase = true) &&
                    !k.equals("Accept", ignoreCase = true)
                ) {
                    reqBuilder.header(k, v)
                }
            }

            httpClient.newCall(reqBuilder.build()).execute().use { res ->
                if (!res.isSuccessful) {
                    return null
                }
                val contentType = res.header("Content-Type") ?: "text/html; charset=utf-8"
                if (!contentType.contains("text/html", ignoreCase = true)) {
                    return null
                }

                // Persist any Set-Cookie headers from Discord
                val cookieMgr = CookieManager.getInstance()
                res.headers("Set-Cookie").forEach { cookieMgr.setCookie(url, it) }

                val rawHtml = res.body?.string() ?: return null
                val headMatch = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(rawHtml)
                val injectedHtml = if (headMatch != null) {
                    val pos = headMatch.range.last + 1
                    rawHtml.substring(0, pos) + INJECT_TAG + rawHtml.substring(pos)
                } else {
                    "$INJECT_TAG$rawHtml"
                }

                val cleanHeaders = mutableMapOf<String, String>()
                for (name in res.headers.names()) {
                    val lower = name.lowercase()
                    if (
                        lower == "content-security-policy" ||
                        lower == "content-security-policy-report-only" ||
                        lower == "x-frame-options" ||
                        lower == "content-encoding" ||
                        lower == "content-length" ||
                        lower == "transfer-encoding"
                    ) continue
                    res.header(name)?.let { cleanHeaders[name] = it }
                }

                WebResourceResponse(
                    "text/html",
                    "utf-8",
                    res.code,
                    res.message.ifBlank { "OK" },
                    cleanHeaders,
                    ByteArrayInputStream(injectedHtml.toByteArray(Charsets.UTF_8))
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun hideSplash() {
        if (splashHidden) return
        splashHidden = true
        mainHandler.post {
            splashOverlay.animate()
                .alpha(0f)
                .setDuration(240)
                .withEndAction {
                    splashOverlay.visibility = View.GONE
                }
                .start()
        }
    }

    private fun openExternalUrl(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (_: Throwable) { }
    }

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("window.__VORTCORD_HANDLE_BACK__ ? window.__VORTCORD_HANDLE_BACK__() : false") { handled ->
                    if (handled == "true") return@evaluateJavascript
                    if (webView.canGoBack()) {
                        webView.goBack()
                        return@evaluateJavascript
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressAt < 2000L) {
                        finish()
                    } else {
                        lastBackPressAt = now
                        Toast.makeText(this@MainActivity, "Press back again to exit vortcord", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    private fun updateVoiceService(active: Boolean) {
        val intent = Intent(this, VoiceKeepAliveService::class.java)
        try {
            if (active) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(intent)
                } else {
                    startService(intent)
                }
            } else {
                stopService(intent)
            }
        } catch (_: Throwable) { }
    }

    override fun onDestroy() {
        updateVoiceService(false)
        ioExecutor.shutdownNow()
        webView.destroy()
        super.onDestroy()
    }

    inner class VortcordJsBridge {
        @JavascriptInterface
        fun getVersion(): String = "1.0.0"

        @JavascriptInterface
        fun openExternal(url: String) {
            mainHandler.post { openExternalUrl(url) }
        }

        @JavascriptInterface
        fun vibrate(ms: Long) {
            try {
                val dur = ms.coerceIn(5L, 80L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib.vibrate(VibrationEffect.createOneShot(dur, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vib.vibrate(dur)
                    }
                }
            } catch (_: Throwable) { }
        }

        @JavascriptInterface
        fun notifyReady() {
            hideSplash()
        }

        @JavascriptInterface
        fun checkOtaUpdate(): String {
            return otaUpdater.checkAndDownloadUpdate()
        }

        @JavascriptInterface
        fun applyOtaUpdate(): Boolean {
            mainHandler.post { webView.reload() }
            return true
        }

        @JavascriptInterface
        fun reloadApp() {
            mainHandler.post { webView.reload() }
        }

        @JavascriptInterface
        fun getRamMb(): Int {
            return try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val pids = intArrayOf(android.os.Process.myPid())
                val mem = am.getProcessMemoryInfo(pids)
                if (mem.isNotEmpty()) mem[0].totalPss / 1024 else 0
            } catch (_: Throwable) {
                0
            }
        }

        @JavascriptInterface
        fun setVoiceActive(active: Boolean) {
            mainHandler.post { updateVoiceService(active) }
        }
    }
}
