package com.cbebirr.messages.cbe

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object SelfApkUpdater {
    const val APP_KEY = "messages"
    const val EXTRA_APP_KEY = "cbe_app_key"
    private const val ACTION_INSTALL = "com.cbebirr.messages.cbe.SELF_INSTALL_RESULT"
    private val isBusy = AtomicBoolean(false)
    private val pool = Executors.newSingleThreadExecutor()

    fun getSelfAppInfoJson(ctx: Context?): String {
        val obj = JSONObject()
        try {
            obj.put("appKey", APP_KEY)
            if (ctx != null) {
                val pkg = ctx.packageName ?: ""
                obj.put("packageName", pkg)
                val pi = ctx.packageManager.getPackageInfo(pkg, 0)
                val vCode = if (Build.VERSION.SDK_INT >= 28) {
                    pi.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pi.versionCode.toLong()
                }
                obj.put("versionCode", vCode)
                obj.put("versionName", pi.versionName ?: "")
            }
        } catch (_: Throwable) {
        }
        return obj.toString()
    }

    fun canRequestPackageInstalls(ctx: Context?): Boolean {
        if (ctx == null) return false
        if (Build.VERSION.SDK_INT < 26) return true
        return try {
            ctx.packageManager.canRequestPackageInstalls()
        } catch (_: Throwable) {
            false
        }
    }

    fun openInstallUnknownAppsSettings(ctx: Context?) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) return
        try {
            val i = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.packageName)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(i)
        } catch (_: Throwable) {
        }
    }

    fun emitState(
        status: String?,
        progress: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        message: String?
    ) {
        val obj = JSONObject()
        try {
            obj.put("appKey", APP_KEY)
            obj.put("status", status ?: "idle")
            obj.put("progress", progress.coerceIn(0, 100))
            obj.put("downloadedBytes", downloadedBytes.coerceAtLeast(0L))
            obj.put("totalBytes", totalBytes.coerceAtLeast(0L))
            obj.put("message", message ?: "")
            obj.put("updatedAtMs", System.currentTimeMillis())
        } catch (_: Throwable) {
        }
        MainActivity.dispatchApkInstallEvent(obj)
    }

    fun startSelfUpdate(ctx: Context?, primaryUrl: String?, fallbackUrl: String?): Boolean {
        if (ctx == null) return false
        val pUrl = primaryUrl?.trim() ?: ""
        val fUrl = fallbackUrl?.trim() ?: ""
        if (pUrl.isEmpty() && fUrl.isEmpty()) return false

        if (!canRequestPackageInstalls(ctx)) {
            emitState("needs_permission", 0, 0L, 0L, "Allow 'Install unknown apps' first")
            openInstallUnknownAppsSettings(ctx)
            return false
        }

        if (!isBusy.compareAndSet(false, true)) {
            return true
        }

        val appCtx = ctx.applicationContext
        emitState("downloading", 0, 0L, 0L, "Connecting...")

        pool.execute {
            var session: PackageInstaller.Session? = null
            var committed = false
            var conn: HttpURLConnection? = null
            try {
                conn = openApkStreamWithFallback(pUrl, fUrl)
                val totalBytes = conn.contentLengthLong
                val installer = appCtx.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                if (totalBytes > 0L) {
                    params.setSize(totalBytes)
                }
                if (Build.VERSION.SDK_INT >= 31) {
                    params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }

                val sessionId = installer.createSession(params)
                session = installer.openSession(sessionId)

                var downloaded = 0L
                var lastPct = -1
                var lastEmitMs = 0L

                conn.inputStream.use { input ->
                    session.openWrite("package.apk", 0L, if (totalBytes > 0L) totalBytes else -1L).use { output ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val pct = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceAtMost(99)
                            } else {
                                0
                            }
                            val now = System.currentTimeMillis()
                            if (pct != lastPct || (now - lastEmitMs) >= 220L) {
                                lastPct = pct
                                lastEmitMs = now
                                emitState("downloading", pct, downloaded, totalBytes, "Downloading update...")
                            }
                        }
                        session.fsync(output)
                    }
                }

                emitState("installing", 100, downloaded, totalBytes, "Preparing installer...")

                val callbackIntent = Intent(appCtx, SelfApkInstallReceiver::class.java).apply {
                    action = ACTION_INSTALL
                    putExtra(EXTRA_APP_KEY, APP_KEY)
                }
                val piFlags = if (Build.VERSION.SDK_INT >= 31) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pendingIntent = PendingIntent.getBroadcast(appCtx, 9103, callbackIntent, piFlags)
                session.commit(pendingIntent.intentSender)
                committed = true
            } catch (err: Throwable) {
                if (session != null && !committed) {
                    try {
                        session.abandon()
                    } catch (_: Throwable) {
                    }
                }
                val msg = err.message?.trim()
                emitState(
                    "error",
                    0,
                    0L,
                    0L,
                    if (!msg.isNullOrEmpty()) msg else "Update failed"
                )
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
                isBusy.set(false)
            }
        }
        return true
    }

    private fun openApkStreamWithFallback(primaryUrl: String, fallbackUrl: String): HttpURLConnection {
        val candidates = if (primaryUrl.isNotEmpty() && fallbackUrl.isNotEmpty() && primaryUrl != fallbackUrl) {
            listOf(primaryUrl, fallbackUrl)
        } else {
            listOf(primaryUrl.ifEmpty { fallbackUrl })
        }

        var lastErr: Exception? = null
        for (url in candidates) {
            var conn: HttpURLConnection? = null
            try {
                conn = openConnectionFollowingRedirects(url, 5)
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }
                val ctype = conn.contentType?.lowercase()
                if (ctype != null && (ctype.startsWith("text/") || ctype.contains("application/json"))) {
                    throw IllegalStateException("Invalid APK response")
                }
                return conn
            } catch (e: Exception) {
                lastErr = e
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
        throw lastErr ?: IllegalStateException("Download failed")
    }

    private fun openConnectionFollowingRedirects(rawUrl: String, maxRedirects: Int): HttpURLConnection {
        var current = rawUrl
        for (i in 0..maxRedirects) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                requestMethod = "GET"
                setRequestProperty("Cache-Control", "no-store, no-cache")
                setRequestProperty("User-Agent", "CbeApkUpdater/1.0")
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) {
                    throw IllegalStateException("Empty redirect location")
                }
                current = URL(URL(current), loc.trim()).toString()
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects")
    }
}
