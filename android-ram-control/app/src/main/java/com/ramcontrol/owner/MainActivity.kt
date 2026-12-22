package com.ramcontrol.owner

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.lang.ref.WeakReference
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var pendingOpenSupportTab: Boolean = false

    private val webPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
            val pending = pendingWebPermissionRequest
            pendingWebPermissionRequest = null
            if (pending != null) {
                try {
                    val requested = pending.resources ?: emptyArray()
                    val granted = mutableListOf<String>()
                    if (requested.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    ) {
                        granted.add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    }
                    if (requested.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    ) {
                        granted.add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    }
                    if (granted.isNotEmpty()) {
                        pending.grant(granted.toTypedArray())
                    } else {
                        pending.deny()
                    }
                } catch (_: Throwable) {
                }
            }
        }

    private val startupPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val headerColor = Color.parseColor("#17212B")
        val bgColor = Color.parseColor("#0E1621")
        window.statusBarColor = headerColor
        window.navigationBarColor = bgColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = 0
        }

        handleIncomingSupportIntent(intent)

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(bgColor)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(false)
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.textZoom = 100
            settings.mediaPlaybackRequiresUserGesture = false
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val originHost = request.origin?.host ?: ""
                val trusted = originHost == "appassets.androidplatform.net" ||
                    originHost == "localhost" ||
                    originHost == "127.0.0.1" ||
                    originHost.endsWith("vercel.app") ||
                    originHost.endsWith("run.app")
                if (!trusted) {
                    try {
                        request.deny()
                    } catch (_: Throwable) {
                    }
                    return
                }
                val resources = request.resources ?: emptyArray()
                val missing = mutableListOf<String>()
                if (resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE) &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                ) {
                    missing.add(Manifest.permission.RECORD_AUDIO)
                }
                if (resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE) &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                ) {
                    missing.add(Manifest.permission.CAMERA)
                }
                if (missing.isEmpty()) {
                    runOnUiThread {
                        try {
                            request.grant(request.resources)
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    runOnUiThread {
                        pendingWebPermissionRequest = request
                        webPermissionsLauncher.launch(missing.toTypedArray())
                    }
                }
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return super.shouldInterceptRequest(view, request)
                val host = url.host ?: ""
                if (host == "appassets.androidplatform.net" || host == "localhost" || host == "127.0.0.1") {
                    val reqPath = url.path ?: "/"
                    if (reqPath.startsWith("/api/")) {
                        val jsonBytes = "{\"ok\":true,\"offline\":true}".toByteArray(StandardCharsets.UTF_8)
                        return WebResourceResponse(
                            "application/json",
                            "UTF-8",
                            200,
                            "OK",
                            mapOf("Cache-Control" to "no-store"),
                            ByteArrayInputStream(jsonBytes)
                        )
                    }
                    val assetResponse = openLocalAssetResponse(reqPath)
                    if (assetResponse != null) return assetResponse
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        404,
                        "Not Found",
                        mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: ""
                if (host == "appassets.androidplatform.net" || host == "localhost" || host == "127.0.0.1") {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())))
                    true
                } catch (_: Throwable) {
                    false
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (pendingOpenSupportTab) {
                    pendingOpenSupportTab = false
                    dispatchPendingSupportEvents()
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                runOnUiThread {
                    try {
                        webView.loadUrl("https://appassets.androidplatform.net/ram-control")
                    } catch (_: Throwable) {
                    }
                }
                return true
            }
        }

        val unifiedBridge = RamUnifiedBridge()
        webView.addJavascriptInterface(unifiedBridge, "RamAudioBridge")
        webView.addJavascriptInterface(unifiedBridge, "AndroidSupport")
        webView.addJavascriptInterface(unifiedBridge, "Android")

        setContentView(webView)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        val initialUrl = if (pendingOpenSupportTab) {
            "https://appassets.androidplatform.net/ram-control?tab=support"
        } else {
            "https://appassets.androidplatform.net/ram-control"
        }
        webView.loadUrl(initialUrl)
        activeInstance = WeakReference(this)
        requestInitialOwnerPermissions()

        if (SupportStore.getSavedSessionToken(this).isNotEmpty()) {
            SupportStore.startSyncService(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val shouldSwitch = handleIncomingSupportIntent(intent)
        if (shouldSwitch && ::webView.isInitialized) {
            pendingOpenSupportTab = false
            dispatchPendingSupportEvents()
        }
    }

    private fun handleIncomingSupportIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val pendingAction = intent.getStringExtra("pendingAction") ?: ""
        val callId = intent.getStringExtra("callId") ?: ""
        val startedAtMs = intent.getLongExtra("startedAtMs", 0L)
        if (pendingAction == "answer_support_call" && callId.isNotEmpty()) {
            SupportForegroundService.setCallUiBusy(true)
            SupportForegroundService.markCallHandledStatic(this, callId, startedAtMs)
            SupportIncomingCallActivity.finishIfOpen(callId)
            SupportStore.setAudioCallMode(this, true, true)
            SupportStore.setPendingCallAction(this, pendingAction, callId)
            intent.removeExtra("pendingAction")
            intent.removeExtra("callId")
            intent.removeExtra("startedAtMs")
            pendingOpenSupportTab = true
            return true
        }
        return false
    }

    private fun dispatchPendingSupportEvents() {
        if (!::webView.isInitialized) return
        webView.post {
            try {
                webView.evaluateJavascript(
                    "window.dispatchEvent(new CustomEvent('ram-control-switch-tab', { detail: 'support' })); window.dispatchEvent(new Event('cbe-support-pending-action'));",
                    null
                )
            } catch (_: Throwable) {
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityForeground = true
        activeInstance = WeakReference(this)
        if (handleIncomingSupportIntent(intent) && ::webView.isInitialized) {
            pendingOpenSupportTab = false
            dispatchPendingSupportEvents()
        }
        if (::webView.isInitialized) {
            webView.post {
                try {
                    webView.evaluateJavascript("window.dispatchEvent(new Event('cbe-apk-install-refresh'))", null)
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onPause() {
        isActivityForeground = false
        super.onPause()
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        isActivityForeground = false
        SupportForegroundService.setCallUiBusy(false)
        SupportStore.setAudioCallMode(this, false, false)
        super.onDestroy()
    }

    companion object {
        @JvmField
        @Volatile
        var isActivityForeground: Boolean = false

        @Volatile
        private var activeInstance: WeakReference<MainActivity>? = null

        @JvmStatic
        fun dispatchApkInstallEvent(payload: JSONObject?) {
            val activity = activeInstance?.get() ?: return
            if (payload == null) return
            val jsonStr = payload.toString()
            activity.webView.post {
                try {
                    val js = "window.dispatchEvent(new CustomEvent('cbe-apk-install-event', { detail: $jsonStr }))"
                    activity.webView.evaluateJavascript(js, null)
                } catch (_: Throwable) {
                }
            }
        }
    }

    inner class RamUnifiedBridge {
        @JavascriptInterface
        fun saveAgentSession(apiBase: String, token: String) {
            SupportStore.saveAgentSession(this@MainActivity, apiBase, token)
            SupportStore.startSyncService(this@MainActivity)
        }

        @JavascriptInterface
        fun clearAgentSession() {
            SupportStore.clearAgentSession(this@MainActivity)
            SupportForegroundService.stopRingingStatic(this@MainActivity)
            SupportStore.stopSyncService(this@MainActivity)
        }

        @JavascriptInterface
        fun getSavedSessionToken(): String {
            return SupportStore.getSavedSessionToken(this@MainActivity)
        }

        @JavascriptInterface
        fun consumePendingCallAction(): String {
            return SupportStore.consumePendingCallActionJson(this@MainActivity)
        }

        @JavascriptInterface
        fun stopRinger() {
            SupportForegroundService.markCurrentCallHandledStatic(this@MainActivity)
        }

        @JavascriptInterface
        fun markCallHandled(callId: String) {
            SupportForegroundService.markCallHandledStatic(this@MainActivity, callId, 0L)
        }

        @JavascriptInterface
        fun setCallUiBusy(busy: Boolean) {
            SupportForegroundService.setCallUiBusy(busy)
        }

        @JavascriptInterface
        fun setAudioCallMode(active: Boolean, speakerOn: Boolean) {
            SupportStore.setAudioCallMode(this@MainActivity, active, speakerOn)
        }

        @JavascriptInterface
        fun requestOverlayAndBattery() {
            runOnUiThread {
                try {
                    if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this@MainActivity)) {
                        val i = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(i)
                        return@runOnUiThread
                    }
                    if (Build.VERSION.SDK_INT >= 34) {
                        val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
                        if (nm != null && !nm.canUseFullScreenIntent()) {
                            val fsi = Intent(
                                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                Uri.parse("package:$packageName")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(fsi)
                            return@runOnUiThread
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 23) {
                        val pm = getSystemService(POWER_SERVICE) as? PowerManager
                        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                            val bi = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:$packageName")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(bi)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun openExternalUrl(rawUrl: String): Boolean {
            val clean = rawUrl.trim()
            if (clean.isEmpty()) return false
            return try {
                val parsed = Uri.parse(clean)
                val scheme = parsed.scheme?.lowercase() ?: ""
                if (scheme != "http" && scheme != "https") return false
                val intent = Intent(Intent.ACTION_VIEW, parsed).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun getSelfAppInfoJson(): String {
            return SelfApkUpdater.getSelfAppInfoJson(this@MainActivity)
        }

        @JavascriptInterface
        fun canInstallUnknownApps(): Boolean {
            return SelfApkUpdater.canRequestPackageInstalls(this@MainActivity)
        }

        @JavascriptInterface
        fun openInstallUnknownAppsSettings() {
            SelfApkUpdater.openInstallUnknownAppsSettings(this@MainActivity)
        }

        @JavascriptInterface
        fun installSelfApkUpdate(primaryUrl: String, fallbackUrl: String): Boolean {
            return SelfApkUpdater.startSelfUpdate(this@MainActivity, primaryUrl, fallbackUrl)
        }

        @JavascriptInterface
        fun getInstalledAppsJson(): String {
            return ApkInstallerHelper.getInstalledAppsJson(this@MainActivity)
        }

        @JavascriptInterface
        fun getDownloadedApksJson(): String {
            return ApkInstallerHelper.getDownloadedApksJson(this@MainActivity)
        }

        @JavascriptInterface
        fun getApkInstallStateJson(): String {
            return ApkInstallerHelper.getAllInstallStatesJson()
        }

        @JavascriptInterface
        fun downloadApkToCache(appKey: String, apkUrl: String): Boolean {
            return ApkInstallerHelper.startDownloadOnly(this@MainActivity, appKey, apkUrl)
        }

        @JavascriptInterface
        fun installCachedApk(appKey: String): Boolean {
            return ApkInstallerHelper.installDownloadedApk(this@MainActivity, appKey)
        }

        @JavascriptInterface
        fun installApkFromUrl(appKey: String, apkUrl: String): Boolean {
            return ApkInstallerHelper.startDownloadAndInstall(this@MainActivity, appKey, apkUrl)
        }

        @JavascriptInterface
        fun openInstalledApp(appKey: String): Boolean {
            return ApkInstallerHelper.openInstalledApp(this@MainActivity, appKey)
        }
    }

    private fun requestInitialOwnerPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.CAMERA
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            try {
                startupPermissionsLauncher.launch(needed.toTypedArray())
            } catch (_: Throwable) {
            }
        }
    }

    private fun openLocalAssetResponse(rawPath: String): WebResourceResponse? {
        val decoded = try {
            URLDecoder.decode(rawPath, "UTF-8")
        } catch (_: Throwable) {
            rawPath
        }
        var cleanPath = decoded.trimStart('/')
        if (cleanPath.isEmpty() || cleanPath == "index.html" || cleanPath == "ram-control" || cleanPath == "ram-control/" || cleanPath == "support" || cleanPath == "support/") {
            cleanPath = "ram-control.html"
        }

        val candidates = mutableListOf<String>()
        if (cleanPath.startsWith("_next/")) {
            val subPath = cleanPath.removePrefix("_next/")
            candidates.add("web/next_bundle/$subPath")
        }
        candidates.add("web/$cleanPath")
        candidates.add("web/${cleanPath}.html")
        candidates.add("web/${cleanPath.trimEnd('/')}/index.html")

        val fileName = cleanPath.substringAfterLast('/')
        if (!fileName.contains('.') || cleanPath == "ram-control.html") {
            candidates.add("web/ram-control.html")
            candidates.add("web/ram-control/index.html")
        }
        for (candidate in candidates) {
            try {
                val stream: InputStream = assets.open(candidate)
                val mime = guessMimeType(candidate)
                return WebResourceResponse(
                    mime,
                    "UTF-8",
                    200,
                    "OK",
                    mapOf(
                        "Cache-Control" to "no-store, no-cache, must-revalidate",
                        "Access-Control-Allow-Origin" to "*"
                    ),
                    stream
                )
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun guessMimeType(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".txt") -> "text/plain"
            lower.endsWith(".woff2") -> "font/woff2"
            else -> "application/octet-stream"
        }
    }
}
