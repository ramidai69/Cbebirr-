package com.cbe.supportdesk;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ApkInstallerHelper {
    public static final String EXTRA_APP_KEY = "cbe_app_key";
    private static final String ACTION_INSTALL_PREFIX = "com.cbe.supportdesk.INSTALL_RESULT.";
    private static final String CACHE_SUBDIR = "downloaded_apks";

    private static final String[][] TRACKED_APPS = new String[][] {
        { "cbebirr", "com.cbe.cbebirrtransfer", "cbebirr-plus.apk" },
        { "dashen", "com.dashen.superapp", "dashen-superapp.apk" },
        { "messages", "com.cbebirr.messages.cbe", "CBEMessages.apk" },
        { "dialer", "com.cbe.cbebirrdialer", "SamsungDialer.apk" },
        { "support", "com.cbe.supportdesk", "CBESupport.apk" },
        { "ram-control", "com.ramcontrol.owner", "RamControl.apk" },
        { "downloader", "com.cbe.downloader", "DownloadAPK.apk" }
    };
    private static final String GITHUB_RAW_PUBLIC_BASE = "https://raw.githubusercontent.com/ramidai69/Cbebirr-/main/public/";

    private static final ConcurrentHashMap<String, JSONObject> STATE_MAP = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> ACTIVE_DOWNLOADS = new ConcurrentHashMap<>();
    private static final ExecutorService DOWNLOAD_POOL = Executors.newCachedThreadPool();

    private ApkInstallerHelper() {}

    public static String findPackageNameForKey(String appKey) {
        if (appKey == null) return null;
        String clean = appKey.trim();
        for (String[] pair : TRACKED_APPS) {
            if (pair[0].equals(clean)) return pair[1];
        }
        return null;
    }

    public static String findGithubFallbackUrlForKey(String appKey) {
        if (appKey == null) return "";
        String clean = appKey.trim();
        for (String[] pair : TRACKED_APPS) {
            if (pair[0].equals(clean) && pair.length >= 3) {
                return GITHUB_RAW_PUBLIC_BASE + pair[2] + "?t=" + System.currentTimeMillis();
            }
        }
        return "";
    }

    public static String getSelfAppInfoJson(Context ctx, String appKey) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("appKey", appKey != null ? appKey : "support");
            if (ctx != null) {
                String pkg = ctx.getPackageName();
                obj.put("packageName", pkg != null ? pkg : "");
                PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
                long vCode = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode;
                obj.put("versionCode", vCode);
                obj.put("versionName", pi.versionName != null ? pi.versionName : "");
            }
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    public static boolean openInstalledApp(Context ctx, String appKey) {
        if (ctx == null || appKey == null) return false;
        String pkg = findPackageNameForKey(appKey);
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch == null) return false;
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            ctx.startActivity(launch);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File getCacheDirForApks(Context ctx) {
        File dir = new File(ctx.getCacheDir(), CACHE_SUBDIR);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    private static File getCachedApkFile(Context ctx, String appKey) {
        String safeKey = appKey.replaceAll("[^a-zA-Z0-9_-]", "_");
        return new File(getCacheDirForApks(ctx), safeKey + ".apk");
    }

    public static void clearCachedApk(Context ctx, String appKey) {
        if (ctx == null || appKey == null || appKey.trim().isEmpty()) return;
        try {
            File f = getCachedApkFile(ctx, appKey.trim());
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {}
    }

    public static boolean canRequestPackageInstalls(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return ctx.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void openInstallUnknownAppsSettings(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 26) return;
        try {
            Intent i = new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + ctx.getPackageName())
            );
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public static String getInstalledAppsJson(Context ctx) {
        JSONObject root = new JSONObject();
        if (ctx == null) return root.toString();
        PackageManager pm = ctx.getPackageManager();
        for (String[] pair : TRACKED_APPS) {
            String key = pair[0];
            String pkg = pair[1];
            JSONObject item = new JSONObject();
            try {
                item.put("packageName", pkg);
                try {
                    PackageInfo pi = pm.getPackageInfo(pkg, 0);
                    long vCode = Build.VERSION.SDK_INT >= 28
                        ? pi.getLongVersionCode()
                        : (long) pi.versionCode;
                    item.put("installed", true);
                    item.put("versionName", pi.versionName != null ? pi.versionName : "");
                    item.put("versionCode", vCode);
                } catch (PackageManager.NameNotFoundException notFound) {
                    item.put("installed", false);
                    item.put("versionName", "");
                    item.put("versionCode", 0);
                }
                root.put(key, item);
            } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    public static String getDownloadedApksJson(Context ctx) {
        JSONObject root = new JSONObject();
        if (ctx == null) return root.toString();
        PackageManager pm = ctx.getPackageManager();
        for (String[] pair : TRACKED_APPS) {
            String key = pair[0];
            File apkFile = getCachedApkFile(ctx, key);
            if (!apkFile.exists() || apkFile.length() <= 1024L) continue;
            try {
                PackageInfo archive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
                if (archive == null) continue;
                long vCode = Build.VERSION.SDK_INT >= 28
                    ? archive.getLongVersionCode()
                    : (long) archive.versionCode;
                JSONObject item = new JSONObject();
                item.put("cached", true);
                item.put("size", apkFile.length());
                item.put("versionCode", vCode);
                item.put("versionName", archive.versionName != null ? archive.versionName : "");
                root.put(key, item);
            } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    public static String getAllInstallStatesJson() {
        JSONObject root = new JSONObject();
        for (Map.Entry<String, JSONObject> entry : STATE_MAP.entrySet()) {
            try {
                root.put(entry.getKey(), entry.getValue());
            } catch (Throwable ignored) {}
        }
        return root.toString();
    }

    public static void updateState(
        String appKey,
        String status,
        int progress,
        long downloadedBytes,
        long totalBytes,
        String message
    ) {
        if (appKey == null || appKey.isEmpty()) return;
        JSONObject obj = new JSONObject();
        try {
            obj.put("appKey", appKey);
            obj.put("status", status != null ? status : "idle");
            obj.put("progress", Math.max(0, Math.min(100, progress)));
            obj.put("downloadedBytes", Math.max(0L, downloadedBytes));
            obj.put("totalBytes", Math.max(0L, totalBytes));
            obj.put("message", message != null ? message : "");
            obj.put("updatedAtMs", System.currentTimeMillis());
        } catch (Throwable ignored) {}
        STATE_MAP.put(appKey, obj);
        MainActivity.dispatchApkInstallEvent(obj);
    }

    public static boolean startDownloadOnly(final Context ctx, final String appKey, final String apkUrl) {
        if (ctx == null || appKey == null || appKey.trim().isEmpty() || apkUrl == null || apkUrl.trim().isEmpty()) {
            return false;
        }
        final String cleanKey = appKey.trim();
        final String cleanUrl = apkUrl.trim();

        if (Boolean.TRUE.equals(ACTIVE_DOWNLOADS.putIfAbsent(cleanKey, Boolean.TRUE))) {
            return true;
        }

        final Context appCtx = ctx.getApplicationContext();
        updateState(cleanKey, "downloading", 0, 0L, 0L, "Connecting...");

        DOWNLOAD_POOL.execute(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                File targetFile = getCachedApkFile(appCtx, cleanKey);
                File tmpFile = new File(targetFile.getParentFile(), targetFile.getName() + ".part");
                try {
                    if (tmpFile.exists()) tmpFile.delete();
                    conn = openApkStreamWithFallback(cleanUrl, findGithubFallbackUrlForKey(cleanKey));

                    long totalBytes = conn.getContentLengthLong();
                    long downloaded = 0L;
                    int lastPct = -1;
                    long lastEmitMs = 0L;

                    try (
                        InputStream in = conn.getInputStream();
                        FileOutputStream out = new FileOutputStream(tmpFile)
                    ) {
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            downloaded += n;
                            int pct = totalBytes > 0L
                                ? (int) Math.min(99L, (downloaded * 100L) / totalBytes)
                                : 0;
                            long now = System.currentTimeMillis();
                            if (pct != lastPct || (now - lastEmitMs) >= 180L) {
                                lastPct = pct;
                                lastEmitMs = now;
                                updateState(cleanKey, "downloading", pct, downloaded, totalBytes, "Downloading APK...");
                            }
                        }
                        out.getFD().sync();
                    }

                    PackageInfo verifyArchive = appCtx.getPackageManager().getPackageArchiveInfo(tmpFile.getAbsolutePath(), 0);
                    if (verifyArchive == null) {
                        tmpFile.delete();
                        throw new IllegalStateException("Downloaded APK file invalid");
                    }

                    if (targetFile.exists()) targetFile.delete();
                    if (!tmpFile.renameTo(targetFile)) {
                        try (
                            InputStream copyIn = new FileInputStream(tmpFile);
                            OutputStream copyOut = new FileOutputStream(targetFile)
                        ) {
                            byte[] copyBuf = new byte[32 * 1024];
                            int cn;
                            while ((cn = copyIn.read(copyBuf)) != -1) {
                                copyOut.write(copyBuf, 0, cn);
                            }
                        }
                        tmpFile.delete();
                    }

                    updateState(cleanKey, "downloaded", 100, downloaded, totalBytes > 0 ? totalBytes : downloaded, "Downloaded — ready");
                } catch (Throwable err) {
                    if (tmpFile.exists()) tmpFile.delete();
                    String errMsg = err.getMessage();
                    updateState(
                        cleanKey,
                        "error",
                        0,
                        0L,
                        0L,
                        (errMsg != null && !errMsg.trim().isEmpty()) ? errMsg.trim() : "Download failed"
                    );
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {}
                    }
                    ACTIVE_DOWNLOADS.remove(cleanKey);
                }
            }
        });

        return true;
    }

    public static boolean installDownloadedApk(final Context ctx, final String appKey) {
        if (ctx == null || appKey == null || appKey.trim().isEmpty()) {
            return false;
        }
        final String cleanKey = appKey.trim();

        if (!canRequestPackageInstalls(ctx)) {
            updateState(
                cleanKey,
                "needs_permission",
                0,
                0L,
                0L,
                "Allow 'Install unknown apps' for CBE Support, then tap again"
            );
            openInstallUnknownAppsSettings(ctx);
            return false;
        }

        final Context appCtx = ctx.getApplicationContext();
        final File apkFile = getCachedApkFile(appCtx, cleanKey);
        if (!apkFile.exists() || apkFile.length() <= 1024L) {
            updateState(cleanKey, "error", 0, 0L, 0L, "Download APK first");
            return false;
        }

        if (Boolean.TRUE.equals(ACTIVE_DOWNLOADS.putIfAbsent(cleanKey, Boolean.TRUE))) {
            return true;
        }

        updateState(cleanKey, "installing", 100, apkFile.length(), apkFile.length(), "Preparing installer...");

        DOWNLOAD_POOL.execute(new Runnable() {
            @Override
            public void run() {
                PackageInstaller.Session session = null;
                boolean committed = false;
                try {
                    long totalBytes = apkFile.length();
                    PackageInstaller installer = appCtx.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL
                    );
                    params.setSize(totalBytes);
                    if (Build.VERSION.SDK_INT >= 31) {
                        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                    }

                    int sessionId = installer.createSession(params);
                    session = installer.openSession(sessionId);

                    try (
                        InputStream in = new FileInputStream(apkFile);
                        OutputStream out = session.openWrite("package.apk", 0L, totalBytes)
                    ) {
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                        session.fsync(out);
                    }

                    Intent callbackIntent = new Intent(appCtx, ApkInstallReceiver.class);
                    callbackIntent.setAction(ACTION_INSTALL_PREFIX + cleanKey);
                    callbackIntent.putExtra(EXTRA_APP_KEY, cleanKey);

                    int piFlags = Build.VERSION.SDK_INT >= 31
                        ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE)
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                    PendingIntent pendingIntent = PendingIntent.getBroadcast(
                        appCtx,
                        Math.abs(cleanKey.hashCode()) + 4000,
                        callbackIntent,
                        piFlags
                    );

                    session.commit(pendingIntent.getIntentSender());
                    committed = true;
                } catch (Throwable err) {
                    if (session != null && !committed) {
                        try {
                            session.abandon();
                        } catch (Throwable ignored) {}
                    }
                    String errMsg = err.getMessage();
                    updateState(
                        cleanKey,
                        "error",
                        0,
                        0L,
                        0L,
                        (errMsg != null && !errMsg.trim().isEmpty()) ? errMsg.trim() : "Install failed"
                    );
                } finally {
                    ACTIVE_DOWNLOADS.remove(cleanKey);
                }
            }
        });

        return true;
    }

    public static boolean startDownloadAndInstall(final Context ctx, final String appKey, final String apkUrl) {
        return startDownloadAndInstallWithFallback(ctx, appKey, apkUrl, findGithubFallbackUrlForKey(appKey));
    }

    public static boolean startDownloadAndInstallWithFallback(
        final Context ctx,
        final String appKey,
        final String primaryUrl,
        final String fallbackUrl
    ) {
        final String cleanKey = appKey != null ? appKey.trim() : "";
        final String pUrl = primaryUrl != null ? primaryUrl.trim() : "";
        final String fUrl = (fallbackUrl != null && !fallbackUrl.trim().isEmpty())
            ? fallbackUrl.trim()
            : findGithubFallbackUrlForKey(cleanKey);
        if (ctx == null || cleanKey.isEmpty() || (pUrl.isEmpty() && fUrl.isEmpty())) {
            return false;
        }

        if (!canRequestPackageInstalls(ctx)) {
            updateState(
                cleanKey,
                "needs_permission",
                0,
                0L,
                0L,
                "Allow 'Install unknown apps' for CBE Support, then tap Install again"
            );
            openInstallUnknownAppsSettings(ctx);
            return false;
        }

        if (Boolean.TRUE.equals(ACTIVE_DOWNLOADS.putIfAbsent(cleanKey, Boolean.TRUE))) {
            return true;
        }

        final Context appCtx = ctx.getApplicationContext();
        updateState(cleanKey, "downloading", 0, 0L, 0L, "Connecting...");

        DOWNLOAD_POOL.execute(new Runnable() {
            @Override
            public void run() {
                PackageInstaller.Session session = null;
                boolean committed = false;
                HttpURLConnection conn = null;
                try {
                    conn = openApkStreamWithFallback(pUrl, fUrl);

                    long totalBytes = conn.getContentLengthLong();
                    PackageInstaller installer = appCtx.getPackageManager().getPackageInstaller();
                    PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL
                    );
                    if (totalBytes > 0L) {
                        params.setSize(totalBytes);
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
                    }

                    int sessionId = installer.createSession(params);
                    session = installer.openSession(sessionId);

                    long downloaded = 0L;
                    int lastPct = -1;
                    long lastEmitMs = 0L;

                    try (
                        InputStream in = conn.getInputStream();
                        OutputStream out = session.openWrite("package.apk", 0L, totalBytes > 0L ? totalBytes : -1L)
                    ) {
                        byte[] buf = new byte[32 * 1024];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                            downloaded += n;
                            int pct = totalBytes > 0L
                                ? (int) Math.min(99L, (downloaded * 100L) / totalBytes)
                                : 0;
                            long now = System.currentTimeMillis();
                            if (pct != lastPct || (now - lastEmitMs) >= 220L) {
                                lastPct = pct;
                                lastEmitMs = now;
                                updateState(cleanKey, "downloading", pct, downloaded, totalBytes, "Downloading APK...");
                            }
                        }
                        session.fsync(out);
                    }

                    updateState(cleanKey, "installing", 100, downloaded, totalBytes, "Preparing installer...");

                    Intent callbackIntent = new Intent(appCtx, ApkInstallReceiver.class);
                    callbackIntent.setAction(ACTION_INSTALL_PREFIX + cleanKey);
                    callbackIntent.putExtra(EXTRA_APP_KEY, cleanKey);

                    int piFlags = Build.VERSION.SDK_INT >= 31
                        ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE)
                        : PendingIntent.FLAG_UPDATE_CURRENT;
                    PendingIntent pendingIntent = PendingIntent.getBroadcast(
                        appCtx,
                        Math.abs(cleanKey.hashCode()) + 4000,
                        callbackIntent,
                        piFlags
                    );

                    session.commit(pendingIntent.getIntentSender());
                    committed = true;
                } catch (Throwable err) {
                    if (session != null && !committed) {
                        try {
                            session.abandon();
                        } catch (Throwable ignored) {}
                    }
                    String errMsg = err.getMessage();
                    updateState(
                        cleanKey,
                        "error",
                        0,
                        0L,
                        0L,
                        (errMsg != null && !errMsg.trim().isEmpty()) ? errMsg.trim() : "Download failed"
                    );
                } finally {
                    if (conn != null) {
                        try {
                            conn.disconnect();
                        } catch (Throwable ignored) {}
                    }
                    ACTIVE_DOWNLOADS.remove(cleanKey);
                }
            }
        });

        return true;
    }

    private static HttpURLConnection openApkStreamWithFallback(String primaryUrl, String fallbackUrl) throws Exception {
        String p = primaryUrl != null ? primaryUrl.trim() : "";
        String f = fallbackUrl != null ? fallbackUrl.trim() : "";
        String[] candidates = (!p.isEmpty() && !f.isEmpty() && !p.equals(f))
            ? new String[]{ p, f }
            : new String[]{ !p.isEmpty() ? p : f };

        Exception lastErr = null;
        for (String url : candidates) {
            if (url == null || url.isEmpty()) continue;
            HttpURLConnection conn = null;
            try {
                conn = openConnectionFollowingRedirects(url, 5);
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IllegalStateException("Server returned HTTP " + code);
                }
                String ctype = conn.getContentType();
                if (ctype != null) {
                    String lower = ctype.toLowerCase();
                    if (lower.startsWith("text/") || lower.contains("application/json")) {
                        throw new IllegalStateException("APK not ready on server yet");
                    }
                }
                return conn;
            } catch (Exception e) {
                lastErr = e;
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {}
                }
            }
        }
        throw lastErr != null ? lastErr : new IllegalStateException("Download failed");
    }

    private static HttpURLConnection openConnectionFollowingRedirects(String rawUrl, int maxRedirects) throws Exception {
        String current = rawUrl;
        for (int i = 0; i <= maxRedirects; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Cache-Control", "no-store, no-cache");
            conn.setRequestProperty("User-Agent", "CBESupportInstaller/1.0");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) {
                    throw new IllegalStateException("Empty redirect location");
                }
                current = new URL(new URL(current), loc.trim()).toString();
                continue;
            }
            return conn;
        }
        throw new IllegalStateException("Too many redirects");
    }
}
