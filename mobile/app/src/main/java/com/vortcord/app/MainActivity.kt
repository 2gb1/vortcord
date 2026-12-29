package com.vortcord.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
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
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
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
        private const val TAG = "VortcordMobile"
        private const val DISCORD_APP_URL = "https://discord.com/app"
        private const val BUNDLE_PATH = "/__vortcord_bundle__.js"
        private const val PROXY_PATH = "/__vortcord_proxy__"
        private const val CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        // Tiny ~320-byte loader (stays way under Android's 1 MB Binder IPC limit!)
        // Synchronously fetches the 1.6 MB bundle from local RAM via same-origin XHR BEFORE Discord's webpack starts.
        // Discord's own CSP allows script-src 'self' 'unsafe-eval', so this works natively with ZERO OkHttp HTML proxying!
        private const val DOCUMENT_START_LOADER = """
(function(){
  if (window.__VORTCORD_LOADER_RAN__) return;
  window.__VORTCORD_LOADER_RAN__ = true;
  try {
    var ensureVp = function() {
      if (!document.head) return;
      var m = document.querySelector('meta[name="viewport"]');
      if (!m) { m = document.createElement('meta'); m.name = 'viewport'; document.head.appendChild(m); }
      m.content = 'width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover';
    };
    if (document.head) ensureVp();
    else document.addEventListener('DOMContentLoaded', ensureVp, { once: true });
  } catch(e) {}
  try {
    if (navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
      navigator.serviceWorker.getRegistrations().then(function(regs){
        for (var i = 0; i < regs.length; i++) regs[i].unregister();
      }).catch(function(){});
    }
  } catch(e) {}
  try {
    var xhr = new XMLHttpRequest();
    xhr.open("GET", "$BUNDLE_PATH", false);
    xhr.send(null);
    if (xhr.status === 200 && xhr.responseText && xhr.responseText.length > 10000) {
      (0, eval)(xhr.responseText);
    } else if (window.VortcordMobile && window.VortcordMobile.reportError) {
      window.VortcordMobile.reportError("Bundle load HTTP " + xhr.status);
    }
  } catch (err) {
    try {
      if (window.VortcordMobile && window.VortcordMobile.reportError) {
        window.VortcordMobile.reportError(String(err));
      }
    } catch (_) {}
  }
})();
"""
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

        // Pre-warm bundled JS bytes off the UI thread so first XHR is instant (<10ms)
        ioExecutor.execute {
            otaUpdater.getBundleBytes()
        }

        configureWebView()
        registerBackNavigation()

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            hideSplash()
        } else {
            val initialUrl = resolveStartUrl(intent)
            webView.loadUrl(initialUrl)
        }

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
        // Do NOT force LAYER_TYPE_HARDWARE on WebView (causes double-compositing GPU lag on Android!)
        webView.overScrollMode = View.OVER_SCROLL_NEVER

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
        settings.setSupportMultipleWindows(false)
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.cacheMode = WebSettings.LOAD_DEFAULT

        webView.setDownloadListener { url, _, _, _, _ ->
            if (!url.isNullOrBlank()) {
                openExternalUrl(url)
            }
        }

        // Clean Desktop Chrome UA so Discord enables full WebRTC Voice Channels (Discord blocks voice on Mobile UA)
        settings.userAgentString = CHROME_UA
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        WebView.setWebContentsDebuggingEnabled(isDebuggable)

        // Keep WebView renderer alive when switching to another app so vortcord does NOT restart on return!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } catch (_: Throwable) { }
        }

        val cookies = CookieManager.getInstance()
        cookies.setAcceptCookie(true)
        cookies.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(VortcordJsBridge(), "VortcordMobile")

        // Native Chromium document_start injection with tiny ~320-byte loader (NEVER hits 1 MB Binder limit!)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    DOCUMENT_START_LOADER,
                    setOf("https://discord.com", "https://ptb.discord.com", "https://canary.discord.com")
                )
            } catch (err: Throwable) {
                Log.e(TAG, "addDocumentStartJavaScript failed", err)
            }
        }

        webView.webViewClient = object : WebViewClient() {

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                val host = uri.host?.lowercase() ?: ""
                val path = uri.path ?: ""

                // 1) Serve local vortcordMobile.js bundle instantaneously from RAM on same-origin Discord path
                if (path == BUNDLE_PATH) {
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

                // 2) Same-origin CORS/CSP-safe proxy for vortcord GitHub configs (vip.json, broadcast.json) & Translate
                if (path == PROXY_PATH) {
                    val target = uri.getQueryParameter("url") ?: return null
                    if (isAllowedProxyTarget(target)) {
                        return proxyGetRequest(target)
                    }
                }

                // 3) Block telemetry & analytics to save battery, data, and RAM
                if (isBlockedTelemetry(host, path)) {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        204,
                        "No Content",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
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

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (view != null && url != null && url.contains("discord.com")) {
                    // Fallback for older Android WebViews (< Chrome 90) without DOCUMENT_START_SCRIPT
                    view.evaluateJavascript(DOCUMENT_START_LOADER, null)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (view != null && url != null && url.contains("discord.com")) {
                    view.evaluateJavascript(DOCUMENT_START_LOADER, null)
                }
                mainHandler.postDelayed({ hideSplash() }, 700)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Log.w(TAG, "WebView render process gone (didCrash=${detail?.didCrash()}), reloading...")
                mainHandler.post {
                    try {
                        webView.loadUrl(DISCORD_APP_URL)
                    } catch (_: Throwable) { }
                }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Log.e(TAG, "[WebView] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})")
                }
                return super.onConsoleMessage(consoleMessage)
            }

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

    private fun isAllowedProxyTarget(url: String): Boolean {
        val parsed = try { Uri.parse(url) } catch (_: Throwable) { return false }
        if (parsed.scheme != "https") return false
        val host = parsed.host?.lowercase() ?: return false
        return host == "raw.githubusercontent.com" ||
            host == "2gb1.github.io" ||
            host == "translate.googleapis.com"
    }

    private fun proxyGetRequest(url: String): WebResourceResponse? {
        return try {
            val req = Request.Builder().url(url).header("User-Agent", "vortcord-mobile/1.0").build()
            httpClient.newCall(req).execute().use { res ->
                val bodyBytes = res.body?.bytes() ?: ByteArray(0)
                val mime = (res.header("Content-Type") ?: "application/json").substringBefore(";").trim()
                WebResourceResponse(
                    mime,
                    "utf-8",
                    res.code,
                    res.message.ifBlank { "OK" },
                    mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"),
                    ByteArrayInputStream(bodyBytes)
                )
            }
        } catch (_: Throwable) {
            null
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        try {
            webView.onResume()
            webView.resumeTimers()
        } catch (_: Throwable) { }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            try {
                webView.clearCache(false)
            } catch (_: Throwable) { }
        }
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
        fun reportError(msg: String) {
            Log.e(TAG, "JS Loader Error: $msg")
            mainHandler.post {
                Toast.makeText(this@MainActivity, "vortcord: $msg", Toast.LENGTH_LONG).show()
            }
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
