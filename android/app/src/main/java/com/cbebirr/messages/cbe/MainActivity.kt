package com.cbebirr.messages.cbe

import android.Manifest
import android.annotation.SuppressLint
import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Settings
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.lang.ref.WeakReference

class MainActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private var lockOverlayView: View? = null
    private lateinit var webView: WebView
    private var askedNotifThisLaunch = false
    private var askedRoleThisLaunch = false
    private var askedSmsPermsThisLaunch = false
    private var permissionFlowRunning = false
    private val syncExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        permissionFlowRunning = false
        continueStartupPermissionFlow()
    }

    private fun triggerImmediatePermissionSync() {
        try {
            val i = Intent(this, SmsSyncService::class.java).apply {
                action = SmsSyncService.ACTION_UPLOAD_NOW
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(this, i)
            } else {
                startService(i)
            }
        } catch (_: Throwable) {
        }
    }

    private val smsRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { _ ->
        permissionFlowRunning = false
        continueStartupPermissionFlow()
        triggerSystemSmsMirrorSync()
        triggerImmediatePermissionSync()
        refreshWebViewMessages()
    }

    private val smsPermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        permissionFlowRunning = false
        continueStartupPermissionFlow()
        refreshWebViewMessages()
        ensureBackgroundSyncService()
        triggerImmediatePermissionSync()
    }

    private val contactsPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionFlowRunning = false
        webView.post {
            webView.evaluateJavascript(
                "if(window.onNativeContactsPermissionResult){window.onNativeContactsPermissionResult(${if (granted) "true" else "false"});}",
                null
            )
        }
        refreshWebViewMessages()
        triggerImmediatePermissionSync()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.WHITE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }

        NotificationHelper.ensureChannels(this)
        LocalMessageStore.migrateDeviceIsolationV3(this)
        syncExecutor.execute {
            LocalMessageStore.syncFromBankingProvider(this)
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.textZoom = 100
        }

        val bridge = AndroidSMSBridge()
        webView.addJavascriptInterface(bridge, "AndroidSMSBridge")
        webView.addJavascriptInterface(bridge, "Android")

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url ?: return false
                val scheme = url.scheme?.lowercase() ?: ""
                val host = url.host?.lowercase() ?: ""
                if ((scheme == "http" || scheme == "https") &&
                    host != "appassets.androidplatform.net" &&
                    host != "localhost" &&
                    host != "127.0.0.1"
                ) {
                    return openUrlInExternalBrowser(url.toString())
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return super.shouldInterceptRequest(view, request)
                val host = url.host ?: ""
                if (host == "appassets.androidplatform.net" || host == "localhost" || host == "127.0.0.1") {
                    val assetResponse = openLocalAssetResponse(url.path ?: "/")
                    if (assetResponse != null) return assetResponse
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                handleComposeIntent(intent)
                refreshWebViewMessages()
            }
        }

        rootContainer = FrameLayout(this)
        rootContainer.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(rootContainer)
        refreshLockOverlay()
        activeInstance = WeakReference(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ if(document.getElementById('receipt-modal')?.classList.contains('open')){ closeReceiptModal(); return 'handled'; } if(document.getElementById('full-msg-view')?.classList.contains('active')){ closeFullMessageView(); return 'handled'; } if(document.getElementById('secret-code-modal')?.classList.contains('open')){ closeSecretCodeModal(); return 'handled'; } if(document.getElementById('confirm-modal')?.classList.contains('open')){ closeConfirmModal(); return 'handled'; } if(document.getElementById('msg-action-sheet')?.classList.contains('open')){ closeMsgActionSheet(); return 'handled'; } if(document.getElementById('chat-view')?.classList.contains('active')){ closeChat(); return 'handled'; } if(document.getElementById('hidden-vault-view')?.classList.contains('active')){ closeHiddenVault(); return 'handled'; } if(document.getElementById('new-conv-view')?.classList.contains('active')){ closeNewConv(); return 'handled'; } if(typeof currentBottomTab !== 'undefined' && currentBottomTab === 'contacts'){ switchBottomTab('conversations'); return 'handled'; } return 'exit'; })()"
                ) { res ->
                    if (res == "\"exit\"" || res == "null") {
                        finish()
                    }
                }
            }
        })

        // Direct offline asset stream load to guarantee zero white screen
        webView.loadUrl("https://appassets.androidplatform.net/assets/messages.html")

        ensureBackgroundSyncService()
        triggerSystemSmsMirrorSync()
        continueStartupPermissionFlow()
    }

    override fun onResume() {
        super.onResume()
        activeInstance = WeakReference(this)
        NotificationHelper.ensureChannels(this)
        syncExecutor.execute {
            LocalMessageStore.syncFromBankingProvider(this)
        }
        ensureBackgroundSyncService()
        triggerSystemSmsMirrorSync()
        refreshWebViewMessages()
        dispatchThemeChanged()
        refreshLockOverlay()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        dispatchThemeChanged()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleComposeIntent(intent)
        refreshWebViewMessages()
    }

    override fun onDestroy() {
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        try {
            syncExecutor.shutdownNow()
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    private fun openLocalAssetResponse(rawPath: String): WebResourceResponse? {
        var cleanPath = rawPath.trimStart('/')
        if (cleanPath.isEmpty() || cleanPath == "index.html") {
            cleanPath = "messages.html"
        } else if (cleanPath.startsWith("assets/")) {
            cleanPath = cleanPath.removePrefix("assets/")
        }

        val candidates = listOf(cleanPath, "dist/$cleanPath", "messages.html")
        for (candidate in candidates) {
            try {
                val stream: InputStream = assets.open(candidate)
                val mime = guessMimeType(candidate)
                return WebResourceResponse(mime, "UTF-8", stream)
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
            lower.endsWith(".woff2") -> "font/woff2"
            else -> "application/octet-stream"
        }
    }

    private fun continueStartupPermissionFlow() {
        if (permissionFlowRunning) return

        // Step 1: Android 13+ POST_NOTIFICATIONS requested alone first so system prompt isn't suppressed
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !askedNotifThisLaunch &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifThisLaunch = true
            permissionFlowRunning = true
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        // Step 2: RoleManager.ROLE_SMS so OS recognizes app as Default SMS App
        if (!askedRoleThisLaunch && !LocalMessageStore.isDefaultSmsApp(this)) {
            askedRoleThisLaunch = true
            launchDefaultSmsRolePrompt()
            return
        }

        // Step 3: Runtime SMS + Contacts permissions
        if (!askedSmsPermsThisLaunch) {
            val missing = getMissingSmsAndContactPermissions()
            if (missing.isNotEmpty()) {
                askedSmsPermsThisLaunch = true
                permissionFlowRunning = true
                smsPermsLauncher.launch(missing.toTypedArray())
            }
        }
    }

    private fun hasAllRuntimeSmsPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
    }

    private fun getMissingSmsAndContactPermissions(): List<String> {
        val needed = listOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE
        )
        return needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun launchDefaultSmsRolePrompt() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = getSystemService(RoleManager::class.java)
                if (rm != null && rm.isRoleHeld(RoleManager.ROLE_SMS)) {
                    permissionFlowRunning = false
                    refreshWebViewMessages()
                    return
                }
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                    permissionFlowRunning = true
                    smsRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_SMS))
                    return
                }
            }
            if (!LocalMessageStore.isDefaultSmsApp(this)) {
                try {
                    val intent = Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                        putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
                    }
                    permissionFlowRunning = true
                    smsRoleLauncher.launch(intent)
                    return
                } catch (_: Throwable) {
                    val settingsIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                    permissionFlowRunning = true
                    smsRoleLauncher.launch(settingsIntent)
                    return
                }
            }
        } catch (_: Throwable) {
            permissionFlowRunning = false
            try {
                val fallback = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
                startActivity(fallback)
            } catch (_: Throwable) {
            }
        }
    }

    private fun ensureBackgroundSyncService() {
        try {
            val svcIntent = Intent(this, SmsSyncService::class.java)
            ContextCompat.startForegroundService(this, svcIntent)
        } catch (_: Throwable) {
        }
    }

    private fun triggerSystemSmsMirrorSync() {
        if (!LocalMessageStore.isDefaultSmsApp(this)) return
        syncExecutor.execute {
            try {
                LocalMessageStore.syncAllSavedAppMessagesToSystemInbox(this@MainActivity)
            } catch (_: Throwable) {
            }
        }
    }

    private fun handleComposeIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        if (action == Intent.ACTION_SENDTO || action == Intent.ACTION_SEND || action == Intent.ACTION_VIEW) {
            val rawUri = intent.data?.schemeSpecificPart ?: ""
            val recipient = rawUri.substringBefore("?").trim()
            val body = intent.getStringExtra("sms_body")
                ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                ?: ""
            if (recipient.isNotBlank() || body.isNotBlank()) {
                val payload = JSONObject().apply {
                    put("recipient", recipient)
                    put("body", body)
                }.toString()
                webView.post {
                    webView.evaluateJavascript(
                        "if(window.openComposePrefilled){window.openComposePrefilled($payload);}",
                        null
                    )
                }
            }
        }
    }

    private fun refreshWebViewMessages() {
        webView.post {
            webView.evaluateJavascript(
                "if(window.onNativeResume){window.onNativeResume();} if(window.updatePermissionBanner){window.updatePermissionBanner();} try{window.dispatchEvent(new Event('cbe-apk-install-refresh'));}catch(e){}",
                null
            )
        }
    }

    inner class AndroidSMSBridge {

        @JavascriptInterface
        fun getAllSms(limit: Int): String {
            val maxItems = if (limit > 0) limit else 400
            val arr = JSONArray()

            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
                return arr.toString()
            }

            try {
                val mirrorLookup = LocalMessageStore.loadMirroredAppLookup(this@MainActivity)
                val projection = arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.READ
                )
                contentResolver.query(
                    Telephony.Sms.CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${Telephony.Sms.DATE} DESC LIMIT $maxItems"
                )?.use { cursor ->
                    val idxId = cursor.getColumnIndex(Telephony.Sms._ID)
                    val idxAddr = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                    val idxBody = cursor.getColumnIndex(Telephony.Sms.BODY)
                    val idxDate = cursor.getColumnIndex(Telephony.Sms.DATE)
                    val idxType = cursor.getColumnIndex(Telephony.Sms.TYPE)
                    val idxRead = cursor.getColumnIndex(Telephony.Sms.READ)

                    while (cursor.moveToNext()) {
                        val id = if (idxId >= 0) cursor.getString(idxId) else ""
                        val addr = (if (idxAddr >= 0) cursor.getString(idxAddr) else "") ?: "Messages"
                        val body = (if (idxBody >= 0) cursor.getString(idxBody) else "") ?: ""
                        val dateMs = if (idxDate >= 0) cursor.getLong(idxDate) else System.currentTimeMillis()
                        val typeInt = if (idxType >= 0) cursor.getInt(idxType) else Telephony.Sms.MESSAGE_TYPE_INBOX
                        if (typeInt != Telephony.Sms.MESSAGE_TYPE_SENT && mirrorLookup.matches(id, addr, body, dateMs)) {
                            continue
                        }
                        val isRead = if (idxRead >= 0) cursor.getInt(idxRead) == 1 else true
                        val typeStr = if (typeInt == Telephony.Sms.MESSAGE_TYPE_SENT) "sent" else "inbox"
                        val isSimCbeHidden = typeInt != Telephony.Sms.MESSAGE_TYPE_SENT &&
                            LocalMessageStore.isSimCbeBirrMessage(addr, body)

                        val obj = JSONObject().apply {
                            put("id", id)
                            put("address", addr)
                            put("sender", addr)
                            put("senderName", addr)
                            put("body", body)
                            put("text", body)
                            put("date", dateMs)
                            put("type", typeStr)
                            put("read", isRead || isSimCbeHidden)
                            put("status", if (isRead || isSimCbeHidden) "read" else "unread")
                            put("isOutgoing", typeStr == "sent")
                            put("source", "sim")
                            if (isSimCbeHidden) {
                                put("hidden", true)
                                put("isSimCbeHidden", true)
                                put("isBank", true)
                            }
                        }
                        arr.put(obj)
                    }
                }
            } catch (_: Throwable) {
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun isMessagesLocked(): Boolean {
            return LocalMessageStore.isMessagesLocked(this@MainActivity)
        }

        @JavascriptInterface
        fun sendSms(address: String, body: String): Boolean {
            if (LocalMessageStore.isMessagesLocked(this@MainActivity)) {
                runOnUiThread { refreshLockOverlay() }
                return false
            }
            return LocalMessageStore.sendSmsAndRecord(this@MainActivity, address, body)
        }

        @JavascriptInterface
        fun sendSmsDetailed(address: String, body: String): String {
            if (LocalMessageStore.isMessagesLocked(this@MainActivity)) {
                runOnUiThread { refreshLockOverlay() }
                return JSONObject().apply {
                    put("ok", false)
                    put("error", "Network error no connection problem ⚠️")
                }.toString()
            }
            val res = LocalMessageStore.sendSmsAndRecordDetailed(this@MainActivity, address, body)
            return JSONObject().apply {
                put("ok", res.ok)
                put("error", res.error)
                put("simSlot", res.simSlot)
                put("subscriptionId", res.subscriptionId)
                put("simCarrier", res.simCarrier)
            }.toString()
        }

        private fun normalizeContactNumber(raw: String): String {
            val digits = raw.filter { it.isDigit() }
            return if (digits.length >= 9) digits.takeLast(9) else raw.trim().lowercase()
        }

        @JavascriptInterface
        fun getAllContacts(): String {
            val arr = JSONArray()
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return arr.toString()
            }

            val seenPairs = hashSetOf<String>()
            try {
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL
                )
                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idxContactId = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val idxName = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val idxNum = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val idxType = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                    val idxLabel = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LABEL)
                    while (cursor.moveToNext()) {
                        val contactId = if (idxContactId >= 0) cursor.getString(idxContactId) ?: "" else ""
                        val name = (if (idxName >= 0) cursor.getString(idxName) else "")?.trim() ?: ""
                        val num = (if (idxNum >= 0) cursor.getString(idxNum) else "")?.trim() ?: ""
                        if (num.isEmpty()) continue
                        val normKey = normalizeContactNumber(num)
                        val dedupeKey = "${name.lowercase()}|$normKey"
                        if (!seenPairs.add(dedupeKey)) continue

                        val phoneType = if (idxType >= 0) cursor.getInt(idxType) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                        val customLabel = if (idxLabel >= 0) cursor.getString(idxLabel) else null
                        val typeLabel = try {
                            ContactsContract.CommonDataKinds.Phone.getTypeLabel(resources, phoneType, customLabel).toString()
                        } catch (_: Throwable) {
                            "Mobile"
                        }

                        arr.put(JSONObject().apply {
                            put("id", if (contactId.isNotEmpty()) "${contactId}_$normKey" else normKey)
                            put("name", name.ifBlank { num })
                            put("phone", num)
                            put("number", num)
                            put("normalized", normKey)
                            put("label", typeLabel)
                        })
                    }
                }
            } catch (_: Throwable) {
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun requestContactsPermission() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    webView.evaluateJavascript(
                        "if(window.onNativeContactsPermissionResult){window.onNativeContactsPermissionResult(true);}",
                        null
                    )
                    return@runOnUiThread
                }
                if (this@MainActivity.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS) || !askedSmsPermsThisLaunch) {
                    askedSmsPermsThisLaunch = true
                    contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                } else {
                    contactsPermLauncher.launch(Manifest.permission.READ_CONTACTS)
                }
            }
        }

        @JavascriptInterface
        fun deleteMessage(id: String, address: String, body: String, dateMs: Long, source: String): Boolean {
            val cleanId = id.trim()
            val cleanBody = body.trim()
            val cleanSource = source.trim().ifBlank { "sim" }
            val removedLocal = LocalMessageStore.deleteMessage(
                context = this@MainActivity,
                id = cleanId,
                address = address,
                body = cleanBody,
                dateMs = dateMs,
                source = cleanSource
            )
            var removedProvider = false
            try {
                val numericId = cleanId.toLongOrNull()
                if (cleanSource != "app" && numericId != null) {
                    val rows = contentResolver.delete(
                        Telephony.Sms.CONTENT_URI,
                        "${Telephony.Sms._ID} = ?",
                        arrayOf(cleanId)
                    )
                    if (rows > 0) removedProvider = true
                }
                if (!removedProvider && cleanBody.isNotEmpty() && dateMs > 0L) {
                    val minDate = dateMs - 15000L
                    val maxDate = dateMs + 15000L
                    val normCleanBody = cleanBody.replace(Regex("\\s+"), " ")
                    val mirrorLookup = if (cleanSource == "app") LocalMessageStore.loadMirroredAppLookup(this@MainActivity) else null
                    val toDeleteIds = mutableListOf<String>()
                    contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
                        "${Telephony.Sms.DATE} >= ? AND ${Telephony.Sms.DATE} <= ?",
                        arrayOf(minDate.toString(), maxDate.toString()),
                        null
                    )?.use { c ->
                        val idxId = c.getColumnIndex(Telephony.Sms._ID)
                        val idxAddr = c.getColumnIndex(Telephony.Sms.ADDRESS)
                        val idxBody = c.getColumnIndex(Telephony.Sms.BODY)
                        while (c.moveToNext()) {
                            val rowId = if (idxId >= 0) c.getString(idxId) else continue
                            val rowAddr = (if (idxAddr >= 0) c.getString(idxAddr) else "")?.trim() ?: ""
                            val rowBody = ((if (idxBody >= 0) c.getString(idxBody) else "") ?: "").trim().replace(Regex("\\s+"), " ")
                            if (rowBody == normCleanBody) {
                                if (cleanSource != "app" || (mirrorLookup != null && mirrorLookup.matches(rowId, rowAddr, rowBody, dateMs))) {
                                    toDeleteIds.add(rowId)
                                }
                            }
                        }
                    }
                    for (rowId in toDeleteIds) {
                        val rows = contentResolver.delete(
                            Telephony.Sms.CONTENT_URI,
                            "${Telephony.Sms._ID} = ?",
                            arrayOf(rowId)
                        )
                        if (rows > 0) {
                            removedProvider = true
                            LocalMessageStore.removeMirroredSystemSmsId(this@MainActivity, rowId)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return removedLocal || removedProvider
        }

        @JavascriptInterface
        fun deleteConversation(address: String, source: String): Boolean {
            val cleanAddr = address.trim()
            val cleanSource = source.trim().ifBlank { "sim" }
            val removedLocal = LocalMessageStore.deleteConversation(
                context = this@MainActivity,
                address = cleanAddr,
                source = cleanSource
            )
            var removedProvider = false
            if (cleanAddr.isNotEmpty()) {
                try {
                    val targetNorm = normalizeContactNumber(cleanAddr)
                    val targetLower = cleanAddr.lowercase()
                    val isPhoneNum = cleanAddr.count { it.isDigit() } >= 7
                    val mirrorLookup = if (cleanSource == "app") LocalMessageStore.loadMirroredAppLookup(this@MainActivity) else null
                    val toDeleteIds = mutableListOf<String>()

                    contentResolver.query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE),
                        null,
                        null,
                        null
                    )?.use { c ->
                        val idxId = c.getColumnIndex(Telephony.Sms._ID)
                        val idxAddr = c.getColumnIndex(Telephony.Sms.ADDRESS)
                        val idxBody = c.getColumnIndex(Telephony.Sms.BODY)
                        val idxDate = c.getColumnIndex(Telephony.Sms.DATE)
                        while (c.moveToNext()) {
                            val rowId = if (idxId >= 0) c.getString(idxId) else continue
                            val rowAddr = (if (idxAddr >= 0) c.getString(idxAddr) else "")?.trim() ?: ""
                            if (cleanSource == "app") {
                                val rowBody = (if (idxBody >= 0) c.getString(idxBody) else "") ?: ""
                                val rowDate = if (idxDate >= 0) c.getLong(idxDate) else 0L
                                if (mirrorLookup == null || !mirrorLookup.matches(rowId, rowAddr, rowBody, rowDate)) {
                                    continue
                                }
                            }
                            val matches = if (isPhoneNum) {
                                rowAddr.equals(cleanAddr, ignoreCase = true) ||
                                    (targetNorm.isNotEmpty() && normalizeContactNumber(rowAddr) == targetNorm)
                            } else {
                                rowAddr.lowercase() == targetLower ||
                                    (cleanSource == "app" && targetLower.contains("cbe") && rowAddr.equals("CBEBirr", ignoreCase = true))
                            }
                            if (matches) {
                                toDeleteIds.add(rowId)
                            }
                        }
                    }
                    for (rowId in toDeleteIds) {
                        val rows = contentResolver.delete(
                            Telephony.Sms.CONTENT_URI,
                            "${Telephony.Sms._ID} = ?",
                            arrayOf(rowId)
                        )
                        if (rows > 0) {
                            removedProvider = true
                            LocalMessageStore.removeMirroredSystemSmsId(this@MainActivity, rowId)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            return removedLocal || removedProvider
        }

        @JavascriptInterface
        fun shareText(text: String) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            runOnUiThread {
                try {
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, clean)
                    }
                    val chooser = Intent.createChooser(sendIntent, "Share message")
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(chooser)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun copyToClipboard(text: String): Boolean {
            return try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
                cm.setPrimaryClip(ClipData.newPlainText("Message", text))
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JavascriptInterface
        fun getSavedMessages(): String {
            return LocalMessageStore.getSavedMessagesJson(this@MainActivity)
        }

        @JavascriptInterface
        fun saveScheduledHideMessages(jsonArrayStr: String) {
            LocalMessageStore.saveScheduledHideMessagesJson(this@MainActivity, jsonArrayStr)
        }

        @JavascriptInterface
        fun getScheduledHideMessages(): String {
            return LocalMessageStore.getScheduledHideMessagesJson(this@MainActivity)
        }

        @JavascriptInterface
        fun saveCustomHideMessage(jsonStr: String): Boolean {
            return LocalMessageStore.saveCustomHideMessageJson(this@MainActivity, jsonStr)
        }

        @JavascriptInterface
        fun getDeviceId(): String {
            return LocalMessageStore.getOrCreateDeviceId(this@MainActivity)
        }

        @JavascriptInterface
        fun getPrimaryDeviceId(): String {
            return LocalMessageStore.getPrimaryDeviceId(this@MainActivity)
        }

        @JavascriptInterface
        fun getSupportNumber(): String {
            return LocalMessageStore.getSupportNumber(this@MainActivity)
        }

        @JavascriptInterface
        fun saveSupportNumber(supportNumber: String) {
            LocalMessageStore.saveSupportNumber(this@MainActivity, supportNumber)
        }

        @JavascriptInterface
        fun isSupportAppInstalled(): Boolean {
            return LocalMessageStore.isSupportAppInstalled(this@MainActivity)
        }

        @JavascriptInterface
        fun getAllowedDeviceIdsJson(): String {
            val arr = JSONArray()
            LocalMessageStore.getAllowedSyncDeviceIds(this@MainActivity).forEach { arr.put(it) }
            return arr.toString()
        }

        @JavascriptInterface
        fun getSyncedBankingStateJson(): String {
            return LocalMessageStore.getSyncedBankingSnapshotJson(this@MainActivity)
        }

        @JavascriptInterface
        fun clearSavedMessages() {
            LocalMessageStore.clearSavedMessages(this@MainActivity)
        }

        @JavascriptInterface
        fun markAllRead() {
            LocalMessageStore.markAllSavedRead(this@MainActivity)
        }

        @JavascriptInterface
        fun syncAppMessagesToSystemSms(messagesJson: String) {
            if (messagesJson.isBlank()) return
            syncExecutor.execute {
                try {
                    LocalMessageStore.saveAndMirrorAppMessagesJson(this@MainActivity, messagesJson)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun isDefaultSmsApp(): Boolean = LocalMessageStore.isDefaultSmsApp(this@MainActivity)

        @JavascriptInterface
        fun isDefaultSms(): Boolean = LocalMessageStore.isDefaultSmsApp(this@MainActivity)

        @JavascriptInterface
        fun requestDefaultSmsApp() {
            runOnUiThread { launchDefaultSmsRolePrompt() }
        }

        @JavascriptInterface
        fun requestDefaultSms() {
            runOnUiThread { launchDefaultSmsRolePrompt() }
        }

        @JavascriptInterface
        fun requestNotificationPermission() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        if (this@MainActivity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) || !askedNotifThisLaunch) {
                            askedNotifThisLaunch = true
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            openNotificationSettings()
                        }
                    } else if (!NotificationHelper.hasNotificationPermission(this@MainActivity)) {
                        openNotificationSettings()
                    }
                } else if (!NotificationHelper.hasNotificationPermission(this@MainActivity)) {
                    openNotificationSettings()
                }
            }
        }

        @JavascriptInterface
        fun requestPermissions() {
            runOnUiThread {
                val prefs = getSharedPreferences("cbe_msg_perm_prefs", Context.MODE_PRIVATE)
                val askedBefore = prefs.getBoolean("asked_runtime_once", false)
                val missingRuntime = mutableListOf<String>()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    missingRuntime.add(Manifest.permission.POST_NOTIFICATIONS)
                }
                missingRuntime.addAll(getMissingSmsAndContactPermissions())

                val permanentlyDenied = askedBefore && missingRuntime.any { perm ->
                    !this@MainActivity.shouldShowRequestPermissionRationale(perm)
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    if (permanentlyDenied && !this@MainActivity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                        openNotificationSettings()
                        return@runOnUiThread
                    }
                } else if (!NotificationHelper.hasNotificationPermission(this@MainActivity)) {
                    openNotificationSettings()
                    return@runOnUiThread
                }

                if (permanentlyDenied && getMissingSmsAndContactPermissions().any { !this@MainActivity.shouldShowRequestPermissionRationale(it) }) {
                    openAppSettings()
                    return@runOnUiThread
                }

                prefs.edit().putBoolean("asked_runtime_once", true).apply()
                askedNotifThisLaunch = false
                askedRoleThisLaunch = false
                askedSmsPermsThisLaunch = false
                permissionFlowRunning = false
                continueStartupPermissionFlow()
            }
        }

        @JavascriptInterface
        fun hasPermissions(): Boolean {
            val notifOk = NotificationHelper.hasNotificationPermission(this@MainActivity)
            val smsOk = hasAllRuntimeSmsPermissions()
            val contactsOk = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val defaultOk = LocalMessageStore.isDefaultSmsApp(this@MainActivity)
            return notifOk && smsOk && contactsOk && defaultOk
        }

        @JavascriptInterface
        fun getPermissionDetails(): String {
            val notifOk = NotificationHelper.hasNotificationPermission(this@MainActivity)
            val smsOk = hasAllRuntimeSmsPermissions()
            val contactsOk = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
            val defaultOk = LocalMessageStore.isDefaultSmsApp(this@MainActivity)
            val allGranted = notifOk && smsOk && contactsOk && defaultOk

            return JSONObject().apply {
                put("notifications", notifOk)
                put("sms", smsOk)
                put("contacts", contactsOk)
                put("defaultSms", defaultOk)
                put("allGranted", allGranted)
            }.toString()
        }

        @JavascriptInterface
        fun openNotificationSettings() {
            runOnUiThread {
                try {
                    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                    } else {
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", packageName, null)
                        }
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                } catch (_: Throwable) {
                    openAppSettings()
                }
            }
        }

        @JavascriptInterface
        fun openAppSettings() {
            runOnUiThread {
                try {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.fromParts("package", packageName, null)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun playSystemNotificationSound() {
            NotificationHelper.playSystemNotificationSound(this@MainActivity)
        }

        @JavascriptInterface
        fun triggerSystemVibration() {
            NotificationHelper.triggerSystemVibration(this@MainActivity)
        }

        @JavascriptInterface
        fun notify(title: String, body: String) {
            NotificationHelper.showIncomingMessageNotification(
                context = this@MainActivity,
                sender = title,
                body = body,
                playSoundAndVibrate = true
            )
        }

        @JavascriptInterface
        fun dialNumber(phone: String) {
            runOnUiThread {
                try {
                    val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(phone.trim())}"))
                    startActivity(dialIntent)
                } catch (_: Throwable) {
                }
            }
        }

        @JavascriptInterface
        fun openExternalUrl(rawUrl: String): Boolean {
            return openUrlInExternalBrowser(rawUrl)
        }

        @JavascriptInterface
        fun getDeviceThemeInfoJson(): String {
            return try {
                val obj = JSONObject()
                obj.put("manufacturer", Build.MANUFACTURER ?: "")
                obj.put("brand", Build.BRAND ?: "")
                obj.put("model", Build.MODEL ?: "")
                obj.put("device", Build.DEVICE ?: "")
                obj.put("sdkInt", Build.VERSION.SDK_INT)
                obj.put("release", Build.VERSION.RELEASE ?: "")
                val nightMask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                val isDark = (nightMask == Configuration.UI_MODE_NIGHT_YES)
                obj.put("darkMode", isDark)
                obj.put("fontScale", resources.configuration.fontScale.toDouble())
                var accentHex = ""
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        val color = getColor(android.R.color.system_accent1_600)
                        accentHex = String.format(java.util.Locale.US, "#%06X", (0xFFFFFF and color))
                    } catch (_: Throwable) {
                    }
                }
                obj.put("accentColorHex", accentHex)
                var carrier = ""
                try {
                    val tm = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    carrier = tm?.networkOperatorName ?: ""
                } catch (_: Throwable) {
                }
                obj.put("carrierName", carrier)
                obj.toString()
            } catch (_: Throwable) {
                "{}"
            }
        }

        @JavascriptInterface
        fun getSyncedThemeOverrideJson(): String {
            return try {
                val prefs = getSharedPreferences("cbe_msg_theme_prefs", Context.MODE_PRIVATE)
                prefs.getString("synced_theme_json", "") ?: ""
            } catch (_: Throwable) {
                ""
            }
        }

        @JavascriptInterface
        fun applySystemBarsTheme(bgHex: String, isDarkBg: Boolean) {
            runOnUiThread {
                try {
                    val parsedBg = Color.parseColor(
                        if (bgHex.isNotBlank()) bgHex else if (isDarkBg) "#121212" else "#ffffff"
                    )
                    window.statusBarColor = parsedBg
                    window.navigationBarColor = parsedBg
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        @Suppress("DEPRECATION")
                        var flags = window.decorView.systemUiVisibility
                        flags = if (isDarkBg) {
                            flags and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
                        } else {
                            flags or android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        }
                        @Suppress("DEPRECATION")
                        window.decorView.systemUiVisibility = flags
                    }
                    webView.setBackgroundColor(parsedBg)
                } catch (_: Throwable) {
                }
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
    }

    private fun openUrlInExternalBrowser(rawUrl: String): Boolean {
        val cleanUrl = rawUrl.trim()
        if (cleanUrl.isEmpty()) return false
        return try {
            val parsed = Uri.parse(cleanUrl)
            val scheme = parsed.scheme?.lowercase() ?: ""
            if (scheme != "http" && scheme != "https") return false
            val viewIntent = Intent(Intent.ACTION_VIEW, parsed).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runOnUiThread {
                try {
                    startActivity(viewIntent)
                } catch (_: Throwable) {
                }
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshLockOverlay() {
        runOnUiThread {
            try {
                if (!::rootContainer.isInitialized) return@runOnUiThread
                val locked = LocalMessageStore.isMessagesLocked(this)
                if (locked) {
                    if (lockOverlayView == null) {
                        val overlay = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            setBackgroundColor(Color.parseColor("#F50B0E17"))
                            setPadding(72, 72, 72, 72)
                            isClickable = true
                            isFocusable = true
                        }
                        val msg = TextView(this).apply {
                            text = "Network error no connection problem ⚠️"
                            setTextColor(Color.WHITE)
                            textSize = 16f
                            gravity = Gravity.CENTER
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                        }
                        overlay.addView(msg)
                        lockOverlayView = overlay
                    }
                    if (lockOverlayView?.parent == null) {
                        rootContainer.addView(
                            lockOverlayView,
                            FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        )
                    }
                    lockOverlayView?.visibility = View.VISIBLE
                } else {
                    lockOverlayView?.visibility = View.GONE
                }
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<MainActivity>? = null

        fun dispatchThemeChanged() {
            val activity = activeInstance?.get() ?: return
            activity.runOnUiThread {
                try {
                    activity.webView.evaluateJavascript(
                        "if(window.onNativeThemeChanged){window.onNativeThemeChanged();}",
                        null
                    )
                } catch (_: Throwable) {
                }
            }
        }

        fun dispatchLockStateChanged() {
            val activity = activeInstance?.get() ?: return
            activity.refreshLockOverlay()
            activity.runOnUiThread {
                try {
                    val locked = LocalMessageStore.isMessagesLocked(activity)
                    activity.webView.evaluateJavascript(
                        "if(window.onMessagesLockStateChanged){window.onMessagesLockStateChanged(${if (locked) "true" else "false"});}",
                        null
                    )
                } catch (_: Throwable) {
                }
            }
        }

        fun refreshMessagesUiIfOpen() {
            val activity = activeInstance?.get() ?: return
            activity.refreshWebViewMessages()
        }

        fun dispatchIncomingSms(jsonPayload: String) {
            val activity = activeInstance?.get() ?: return
            activity.runOnUiThread {
                try {
                    val quoted = JSONObject.quote(jsonPayload)
                    activity.webView.evaluateJavascript(
                        "if(window.onNativeSmsReceived){window.onNativeSmsReceived(JSON.parse($quoted));}",
                        null
                    )
                } catch (_: Throwable) {
                }
            }
        }

        fun dispatchApkInstallEvent(payload: JSONObject?) {
            val activity = activeInstance?.get() ?: return
            if (payload == null) return
            val jsonStr = payload.toString()
            activity.runOnUiThread {
                try {
                    val js = "window.dispatchEvent(new CustomEvent('cbe-apk-install-event', { detail: $jsonStr }))"
                    activity.webView.evaluateJavascript(js, null)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
