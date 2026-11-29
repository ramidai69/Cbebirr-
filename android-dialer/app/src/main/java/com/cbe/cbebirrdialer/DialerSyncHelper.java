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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telecom.TelecomManager;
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
import java.util.Set;
import java.util.UUID;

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
    public static final String DEFAULT_API_BASE = "https://cbebirr-lovat.vercel.app";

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
                    ed.putString(KEY_API_BASE, apiBase.trim());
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
                obj.put("apiBase", prefs.getString(KEY_API_BASE, DEFAULT_API_BASE));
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

    public static String getApiBaseUrl(Context ctx) {
        if (ctx == null) return DEFAULT_API_BASE;
        try {
            synchronized (LOCK) {
                SharedPreferences prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
                String val = prefs.getString(KEY_API_BASE, DEFAULT_API_BASE);
                String clean = (val != null && !val.trim().isEmpty()) ? val.trim() : DEFAULT_API_BASE;
                while (clean.endsWith("/")) {
                    clean = clean.substring(0, clean.length() - 1);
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

    public static void syncDialerWithServerAndLogs(Context ctx) {
        if (ctx == null) return;
        Context appCtx = ctx.getApplicationContext();
        String deviceId = ensureOrGetDeviceId(appCtx);
        if (deviceId.isEmpty()) return;
        String apiBase = getApiBaseUrl(appCtx);

        boolean callLogPerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
        boolean contactsPerm = Build.VERSION.SDK_INT < 23
            || appCtx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;

        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("deviceId", deviceId);
            String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.trim() : "";
            String mdl = Build.MODEL != null ? Build.MODEL.trim() : "";
            String devName = (mfg + " " + mdl).trim();
            payload.put("deviceName", devName.isEmpty() ? "Android Dialer" : devName);
            payload.put("platform", "android-dialer");
            payload.put("appVersion", "1.0");
            payload.put("hasDialer", true);
            payload.put("callLogPermGranted", callLogPerm);
            payload.put("contactsPermGranted", contactsPerm);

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
                JSONObject resJson = new JSONObject(sb.toString());
                String assignedSupport = resJson.optString("supportNumber", "").trim();
                if (!assignedSupport.isEmpty()) {
                    saveSupportNumber(appCtx, assignedSupport);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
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
                    long effectiveEnd = endMs > 0L ? endMs : (now + 60000L);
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

    public static String getCallLogsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        if (ctx == null) return "[]";
        if (Build.VERSION.SDK_INT >= 23
            && ctx.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return "[]";
        }
        boolean canWriteCallLog = Build.VERSION.SDK_INT < 23
            || ctx.checkSelfPermission(Manifest.permission.WRITE_CALL_LOG) == PackageManager.PERMISSION_GRANTED;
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
                    CallLog.Calls.DURATION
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
