package com.cbe.cbebirrdialer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class DialerForegroundService extends Service {
    public static final String ACTION_START = "com.cbe.cbebirrdialer.START_DIALER_SYNC";
    public static final String ACTION_STOP_RING = "com.cbe.cbebirrdialer.STOP_VOIP_RING";
    public static final String ACTION_ANSWER_VOIP = "com.cbe.cbebirrdialer.ANSWER_VOIP";
    public static final String ACTION_DECLINE_VOIP = "com.cbe.cbebirrdialer.DECLINE_VOIP";

    private static final String CHANNEL_BG_ID = "cbe_dialer_bg_v1";
    private static final String CHANNEL_RING_ID = "cbe_dialer_ring_v1";
    private static final int NOTIF_BG_ID = 9201;
    private static final int NOTIF_RING_ID = 9202;

    private static volatile Ringtone sActiveRingtone;
    private static volatile Vibrator sActiveVibrator;
    private static volatile boolean sRinging = false;
    private static volatile String sActiveCallId = "";
    private static volatile long sActiveStartedAtMs = 0L;
    private static volatile String sHandledCallKey = "";
    private static volatile String sHandledCallId = "";
    private static volatile long sHandledAtMs = 0L;
    public static volatile boolean sVoipUiBusy = false;

    public static void setVoipUiBusy(boolean busy) {
        sVoipUiBusy = busy;
    }

    private ScheduledExecutorService scheduler;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean pollInFlight = false;
    private volatile int pollTickCount = 0;
    private volatile int nonRingingPolls = 0;
    private volatile String activeBgUssdReqId = "";

    @Override
    public void onCreate() {
        super.onCreate();
        createChannels();
        startForegroundSafe();
        startPoller();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundSafe();
        if (intent != null) {
            String act = intent.getAction();
            String callId = intent.getStringExtra("callId");
            if (callId == null || callId.isEmpty()) callId = sActiveCallId;
            long startedAtMs = intent.getLongExtra("startedAtMs", 0L);
            if (startedAtMs <= 0L) startedAtMs = sActiveStartedAtMs;
            String key = buildKey(callId, startedAtMs);

            if (ACTION_STOP_RING.equals(act)) {
                markHandled(key, callId);
                stopRingingStatic(this);
            } else if (ACTION_DECLINE_VOIP.equals(act)) {
                markHandled(key, callId);
                stopRingingStatic(this);
                DialerIncomingCallActivity.finishIfOpen(callId);
                sendDeclineAsync(callId);
            } else if (ACTION_ANSWER_VOIP.equals(act)) {
                sVoipUiBusy = true;
                markHandled(key, callId);
                stopRingingStatic(this);
                DialerIncomingCallActivity.finishIfOpen(callId);
                DialerSyncHelper.setPendingVoipAction(this, "answer_voip_call", callId);
                launchMainActivity(callId);
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopRingingStatic(this);
        if (scheduler != null) {
            try {
                scheduler.shutdownNow();
            } catch (Throwable ignored) {}
            scheduler = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static String buildKey(String callId, long startedAtMs) {
        if (callId == null || callId.isEmpty()) return "";
        return startedAtMs > 0L ? (callId + "_" + startedAtMs) : callId;
    }

    private static void markHandled(String key, String explicitCallId) {
        String resolvedId = (explicitCallId != null && !explicitCallId.isEmpty()) ? explicitCallId : "";
        if (resolvedId.isEmpty() && key != null && !key.isEmpty()) {
            int sep = key.lastIndexOf('_');
            resolvedId = sep > 0 ? key.substring(0, sep) : key;
        }
        if ((key != null && !key.isEmpty()) || !resolvedId.isEmpty()) {
            sHandledCallKey = (key != null && !key.isEmpty()) ? key : resolvedId;
            if (!resolvedId.isEmpty()) {
                sHandledCallId = resolvedId;
            }
            sHandledAtMs = System.currentTimeMillis();
        }
    }

    public static void markCallHandledStatic(Context ctx, String callId, long startedAtMs) {
        if (callId != null && !callId.isEmpty()) {
            sHandledCallId = callId;
            sHandledCallKey = buildKey(callId, startedAtMs);
            sHandledAtMs = System.currentTimeMillis();
        } else if (sActiveCallId != null && !sActiveCallId.isEmpty()) {
            sHandledCallId = sActiveCallId;
            sHandledCallKey = buildKey(sActiveCallId, sActiveStartedAtMs);
            sHandledAtMs = System.currentTimeMillis();
        }
        stopRingingStatic(ctx);
    }

    public static void markCurrentCallHandledStatic(Context ctx) {
        markCallHandledStatic(ctx, sActiveCallId, sActiveStartedAtMs);
    }

    private void createChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            NotificationChannel bg = new NotificationChannel(
                CHANNEL_BG_ID,
                "Phone Service",
                NotificationManager.IMPORTANCE_LOW
            );
            bg.setShowBadge(false);
            bg.setSound(null, null);
            nm.createNotificationChannel(bg);

            NotificationChannel ring = new NotificationChannel(
                CHANNEL_RING_ID,
                "Incoming Phone Calls",
                NotificationManager.IMPORTANCE_HIGH
            );
            ring.enableVibration(true);
            ring.setSound(null, null);
            ring.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ring);
        } catch (Throwable ignored) {}
    }

    private void startForegroundSafe() {
        try {
            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 901, openIntent, piFlags);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_BG_ID)
                : new Notification.Builder(this);

            nb.setContentTitle("Phone")
                .setContentText("Call service ready")
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setOngoing(true)
                .setContentIntent(pi);

            Notification n = nb.build();
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    startForeground(NOTIF_BG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } catch (Throwable ignored) {
                    startForeground(NOTIF_BG_ID, n);
                }
            } else {
                startForeground(NOTIF_BG_ID, n);
            }
        } catch (Throwable ignored) {}
    }

    private void startPoller() {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor();
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override
            public void run() {
                if (pollInFlight) return;
                pollInFlight = true;
                try {
                    pollOnce();
                } catch (Throwable ignored) {
                } finally {
                    pollInFlight = false;
                }
            }
        }, 1, 5000, TimeUnit.MILLISECONDS);
    }

    private void pollOnce() {
        String deviceId = DialerSyncHelper.ensureOrGetDeviceId(this);
        if (deviceId.isEmpty()) return;
        String apiBase = DialerSyncHelper.getApiBaseUrl(this);
        int tick = ++pollTickCount;

        if (!MainActivity.isActivityForeground || sRinging) {
            pollIncomingDialerCall(deviceId, apiBase);
        }

        if (!activeBgUssdReqId.isEmpty() || tick % 3 == 0) {
            pollRemoteUssdInBackground(deviceId, apiBase);
        }

        if (tick == 1 || tick % 24 == 0) {
            DialerSyncHelper.syncDialerWithServerAndLogs(this);
        } else if (tick % 6 == 0) {
            DialerSyncHelper.syncDialerHeartbeatFast(this);
        }
    }

    private void pollRemoteUssdInBackground(String deviceId, String baseUrl) {
        HttpURLConnection conn = null;
        try {
            String fullUrl = baseUrl + "/api/owner/ussd?deviceId=" + URLEncoder.encode(deviceId, "UTF-8");
            URL url = new URL(fullUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setUseCaches(false);
            conn.setRequestProperty("x-device-id", deviceId);

            if (conn.getResponseCode() != 200) return;

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            br.close();

            JSONObject json = new JSONObject(sb.toString());
            if (!json.optBoolean("success", false)) return;
            JSONObject task = json.optJSONObject("remoteUssdTask");
            if (task != null) {
                handleRemoteUssdTaskInBackground(task);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void handleRemoteUssdTaskInBackground(JSONObject task) {
        if (task == null) return;
        final String requestId = task.optString("requestId", "").trim();
        final String rawCode = task.optString("code", "").trim();
        final String status = task.optString("status", "").trim();
        final String replyText = task.optString("replyText", "").trim();
        final int replySeq = task.optInt("replySeq", 0);
        final boolean cancelRequested = task.optBoolean("cancelRequested", false);
        final int simSlot = task.optInt("simSlot", 0);
        final int subscriptionId = task.optInt("subscriptionId", -1);
        if (requestId.isEmpty()) return;

        boolean terminal = "completed".equals(status) || "cancelled".equals(status) || "failed".equals(status);
        if (terminal) {
            if (requestId.equals(activeBgUssdReqId)) {
                activeBgUssdReqId = "";
            }
            if (!DialerUssdAccessibilityService.isRemoteOwnerUssdActive) {
                DialerSyncHelper.releaseUssdWakeLock();
            }
            return;
        }

        if (cancelRequested) {
            if (!DialerSyncHelper.isRemoteUssdCancelled(this, requestId)) {
                DialerSyncHelper.markRemoteUssdCancelled(this, requestId);
                activeBgUssdReqId = "";
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        DialerUssdAccessibilityService svc = DialerUssdAccessibilityService.instance;
                        if (svc != null) {
                            svc.cancelActiveUssdDialog();
                        }
                        DialerSyncHelper.releaseUssdWakeLock();
                    }
                });
                DialerSyncHelper.reportRemoteUssdStateAsync(
                    this,
                    requestId,
                    "cancelled",
                    null,
                    false,
                    "Cancelled by owner",
                    -1
                );
            }
            return;
        }

        if ("queued".equals(status) && !DialerSyncHelper.isRemoteUssdHandled(this, requestId)) {
            final String taskRunner = task.optString("ussdRunnerApp", "").trim();
            if (!DialerSyncHelper.shouldDialerRunRemoteUssd(this, taskRunner)) {
                return;
            }
            DialerSyncHelper.markRemoteUssdHandled(this, requestId, 0, false);

            if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission("android.permission.CALL_PHONE") != PackageManager.PERMISSION_GRANTED) {
                DialerSyncHelper.reportRemoteUssdStateAsync(
                    this,
                    requestId,
                    "failed",
                    null,
                    false,
                    "Phone / Call (USSD) permission is missing on dialer.",
                    -1
                );
                return;
            }

            String cleanCode = rawCode.replace("tel:", "").trim();
            try {
                cleanCode = URLDecoder.decode(cleanCode, "UTF-8");
            } catch (Exception ignored) {
            }
            if (cleanCode.isEmpty()) {
                DialerSyncHelper.reportRemoteUssdStateAsync(
                    this,
                    requestId,
                    "failed",
                    null,
                    false,
                    "Empty USSD code",
                    -1
                );
                return;
            }

            activeBgUssdReqId = requestId;
            DialerSyncHelper.acquireUssdWakeLock(this, 45000L);

            final String finalCode = cleanCode;
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        MainActivity.isExpectingUssdResponse = false;
                        DialerUssdAccessibilityService svc = DialerUssdAccessibilityService.instance;
                        if (svc != null) {
                            svc.startRemoteUssdSession(requestId);
                        } else {
                            DialerUssdAccessibilityService.activeRemoteRequestId = requestId;
                            DialerUssdAccessibilityService.remoteStartedAtMs = System.currentTimeMillis();
                            DialerUssdAccessibilityService.isRemoteOwnerUssdActive = true;
                        }
                        boolean dialedViaTelecom = false;
                        android.telecom.TelecomManager tm = null;
                        android.telecom.PhoneAccountHandle simHandle = null;
                        if (Build.VERSION.SDK_INT >= 23 && (simSlot > 0 || subscriptionId > 0)) {
                            try {
                                tm = (android.telecom.TelecomManager) getSystemService(Context.TELECOM_SERVICE);
                                if (tm != null) {
                                    simHandle = DialerSyncHelper.resolvePhoneAccountForSim(getApplicationContext(), tm, simSlot, subscriptionId);
                                    if (simHandle != null) {
                                        android.os.Bundle extras = new android.os.Bundle();
                                        extras.putParcelable(android.telecom.TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, simHandle);
                                        tm.placeCall(Uri.fromParts("tel", finalCode, null), extras);
                                        dialedViaTelecom = true;
                                    }
                                }
                            } catch (Throwable ignoredTelecom) {
                            }
                        }
                        if (!dialedViaTelecom) {
                            String encoded = finalCode.replace("#", Uri.encode("#"));
                            Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + encoded));
                            callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            if (simSlot > 0 || subscriptionId > 0) {
                                DialerSyncHelper.populateSimExtras(getApplicationContext(), callIntent, tm, simHandle, simSlot, subscriptionId);
                            }
                            startActivity(callIntent);
                        }
                        DialerSyncHelper.reportRemoteUssdStateAsync(
                            getApplicationContext(),
                            requestId,
                            "dialed",
                            null,
                            false,
                            "Dialing USSD " + finalCode + (simSlot >= 1 ? (" (SIM " + simSlot + ")") : "") + "...",
                            -1
                        );
                    } catch (Throwable e) {
                        DialerUssdAccessibilityService.isRemoteOwnerUssdActive = false;
                        activeBgUssdReqId = "";
                        DialerUssdAccessibilityService svc = DialerUssdAccessibilityService.instance;
                        if (svc != null) {
                            svc.hideLoadingOverlay();
                        }
                        DialerSyncHelper.releaseUssdWakeLock();
                        DialerSyncHelper.reportRemoteUssdStateAsync(
                            getApplicationContext(),
                            requestId,
                            "failed",
                            null,
                            false,
                            "Unable to dial from background: " + e.getMessage(),
                            -1
                        );
                    }
                }
            });
            return;
        }

        if (replySeq > DialerSyncHelper.getRemoteUssdAppliedReplySeq(this, requestId)
            && !replyText.isEmpty()
            && ("screen".equals(status) || "dialed".equals(status))) {
            DialerSyncHelper.setRemoteUssdAppliedReplySeq(this, requestId, replySeq);
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    DialerUssdAccessibilityService svc = DialerUssdAccessibilityService.instance;
                    boolean replied = svc != null && svc.replyActiveUssdDialog(replyText);
                    DialerSyncHelper.reportRemoteUssdStateAsync(
                        getApplicationContext(),
                        requestId,
                        status,
                        null,
                        true,
                        replied
                            ? ("Submitted USSD reply: " + replyText)
                            : "Waiting for editable USSD prompt on phone screen",
                        replySeq
                    );
                }
            });
        }
    }

    private void pollIncomingDialerCall(String deviceId, String apiBase) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(apiBase + "/api/owner/call?deviceId=" + URLEncoder.encode(deviceId, "UTF-8") + "&lite=1");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("x-device-id", deviceId);
            if (conn.getResponseCode() != 200) return;

            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
            br.close();

            JSONObject json = new JSONObject(sb.toString());
            if (!json.optBoolean("success", false)) return;

            final String status = json.optString("status", "idle");
            final String callId = json.optString("callId", "");
            final long startedAtMs = json.optLong("startedAtMs", 0L);
            final String callerName = json.optString("callerName", "");
            final String callerNumber = json.optString("callerNumber", "");
            final String targetApp = json.optString("targetApp", "any");

            boolean isDialerTarget = "dialer".equals(targetApp) || "951".equals(callerName) || "951".equals(callerNumber);

            if ("ringing".equals(status) && !callId.isEmpty() && isDialerTarget) {
                nonRingingPolls = 0;
                if (sVoipUiBusy) {
                    if (sRinging || !sActiveCallId.isEmpty()) {
                        final String prevCallId = sActiveCallId;
                        stopRingingStatic(this);
                        DialerIncomingCallActivity.finishIfOpen(prevCallId);
                    }
                    return;
                }
                String callKey = buildKey(callId, startedAtMs);
                boolean withinHandledWindow = (System.currentTimeMillis() - sHandledAtMs) < 120_000L;
                if (withinHandledWindow && (callKey.equals(sHandledCallKey) || callId.equals(sHandledCallId))) {
                    return;
                }
                if (sRinging && callId.equals(sActiveCallId)) {
                    return;
                }
                if (MainActivity.isActivityForeground) {
                    // Foreground WebView handles 951 VoIP overlay directly; wake UI if needed without double activity
                    sActiveCallId = callId;
                    sActiveStartedAtMs = startedAtMs;
                    return;
                }

                sActiveCallId = callId;
                sActiveStartedAtMs = startedAtMs;
                final String finalCallerNumber = !callerNumber.isEmpty()
                    ? callerNumber
                    : (!callerName.isEmpty() ? callerName : "951");
                final String finalCallerName = (!callerName.isEmpty() && !callerName.equals(finalCallerNumber))
                    ? callerName
                    : "CBE Customer Support";

                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        startRingingAlert(callId, startedAtMs, finalCallerName, finalCallerNumber);
                    }
                });
            } else {
                boolean explicitTerminal = "ended".equals(status) || "missed".equals(status)
                    || "declined".equals(status) || "active".equals(status);
                if (explicitTerminal
                    || ("idle".equals(status) && sHandledAtMs > 0L && (System.currentTimeMillis() - sHandledAtMs) > 120_000L)) {
                    sHandledCallKey = "";
                    sHandledCallId = "";
                    sHandledAtMs = 0L;
                }
                if (sRinging || !sActiveCallId.isEmpty()) {
                    nonRingingPolls++;
                    if (explicitTerminal || nonRingingPolls >= 3) {
                        nonRingingPolls = 0;
                        final String prevCallId = sActiveCallId;
                        stopRingingStatic(this);
                        DialerIncomingCallActivity.finishIfOpen(prevCallId);
                    }
                } else {
                    nonRingingPolls = 0;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void startRingingAlert(String callId, long startedAtMs, String callerName, String callerNumber) {
        sRinging = true;
        startRingtoneAndVibrate();
        showIncomingCallNotification(callId, startedAtMs, callerName, callerNumber);

        Intent full = new Intent(this, DialerIncomingCallActivity.class);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        full.putExtra("callId", callId);
        full.putExtra("startedAtMs", startedAtMs);
        full.putExtra("callerName", callerName);
        full.putExtra("callerNumber", callerNumber);
        try {
            startActivity(full);
        } catch (Throwable ignored) {}
    }

    private void startRingtoneAndVibrate() {
        try {
            if (sActiveRingtone == null) {
                Uri ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (ringUri == null) {
                    ringUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                }
                if (ringUri != null) {
                    Ringtone rt = RingtoneManager.getRingtone(getApplicationContext(), ringUri);
                    if (rt != null) {
                        if (Build.VERSION.SDK_INT >= 21) {
                            rt.setAudioAttributes(
                                new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                    .build()
                            );
                        }
                        if (Build.VERSION.SDK_INT >= 28) {
                            rt.setLooping(true);
                        }
                        rt.play();
                        sActiveRingtone = rt;
                    }
                }
            }
        } catch (Throwable ignored) {}

        try {
            Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib != null && vib.hasVibrator()) {
                sActiveVibrator = vib;
                long[] pattern = new long[] { 0, 700, 500 };
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, 0));
                } else {
                    @SuppressWarnings("deprecation")
                    long[] p = pattern;
                    vib.vibrate(p, 0);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void stopRingingStatic(Context ctx) {
        sRinging = false;
        sActiveCallId = "";
        sActiveStartedAtMs = 0L;
        try {
            if (sActiveRingtone != null) {
                if (sActiveRingtone.isPlaying()) sActiveRingtone.stop();
                sActiveRingtone = null;
            }
        } catch (Throwable ignored) {}
        try {
            if (sActiveVibrator != null) {
                sActiveVibrator.cancel();
                sActiveVibrator = null;
            }
        } catch (Throwable ignored) {}
        if (ctx != null) {
            try {
                NotificationManager nm = (NotificationManager) ctx.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(NOTIF_RING_ID);
            } catch (Throwable ignored) {}
        }
    }

    private void showIncomingCallNotification(String callId, long startedAtMs, String callerName, String callerNumber) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            int piFlags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;

            Intent fullIntent = new Intent(this, DialerIncomingCallActivity.class);
            fullIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            fullIntent.putExtra("callId", callId);
            fullIntent.putExtra("startedAtMs", startedAtMs);
            fullIntent.putExtra("callerName", callerName);
            fullIntent.putExtra("callerNumber", callerNumber);
            PendingIntent fullPi = PendingIntent.getActivity(this, 911, fullIntent, piFlags);

            Intent ansIntent = new Intent(this, MainActivity.class);
            ansIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            ansIntent.putExtra("pendingVoipAction", "answer_voip_call");
            ansIntent.putExtra("voipCallId", callId);
            ansIntent.putExtra("startedAtMs", startedAtMs);
            PendingIntent ansPi = PendingIntent.getActivity(this, 912, ansIntent, piFlags);

            Intent decIntent = new Intent(this, DialerForegroundService.class);
            decIntent.setAction(ACTION_DECLINE_VOIP);
            decIntent.putExtra("callId", callId);
            decIntent.putExtra("startedAtMs", startedAtMs);
            PendingIntent decPi = Build.VERSION.SDK_INT >= 26
                ? PendingIntent.getForegroundService(this, 913, decIntent, piFlags)
                : PendingIntent.getService(this, 913, decIntent, piFlags);

            Notification.Builder nb = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_RING_ID)
                : new Notification.Builder(this);

            String notifTitle = (callerNumber != null && !callerNumber.isEmpty()) ? callerNumber : "951";
            String notifSub = (callerName != null && !callerName.isEmpty()) ? callerName : "CBE Customer Support";
            nb.setContentTitle(notifTitle)
                .setContentText(notifSub)
                .setSmallIcon(android.R.drawable.stat_sys_phone_call)
                .setCategory(Notification.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(fullPi)
                .setFullScreenIntent(fullPi, true)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_call, "Answer", ansPi).build())
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Decline", decPi).build());

            if (Build.VERSION.SDK_INT < 26) {
                @SuppressWarnings("deprecation")
                int prio = Notification.PRIORITY_MAX;
                nb.setPriority(prio);
            }

            nm.notify(NOTIF_RING_ID, nb.build());
        } catch (Throwable ignored) {}
    }

    private void launchMainActivity(String callId) {
        Intent main = new Intent(this, MainActivity.class);
        main.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        main.putExtra("pendingVoipAction", "answer_voip_call");
        main.putExtra("voipCallId", callId);
        try {
            startActivity(main);
        } catch (Throwable ignored) {}
    }

    private void sendDeclineAsync(final String callId) {
        final String deviceId = DialerSyncHelper.ensureOrGetDeviceId(this);
        final String apiBase = DialerSyncHelper.getApiBaseUrl(this);
        if (deviceId.isEmpty() || apiBase.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpURLConnection conn = null;
                try {
                    URL url = new URL(apiBase + "/api/owner/call");
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setDoOutput(true);
                    conn.setConnectTimeout(4500);
                    conn.setReadTimeout(4500);
                    conn.setRequestProperty("Content-Type", "application/json");
                    conn.setRequestProperty("x-device-id", deviceId);

                    JSONObject body = new JSONObject();
                    body.put("action", "decline");
                    body.put("deviceId", deviceId);
                    if (callId != null && !callId.isEmpty()) body.put("callId", callId);

                    byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                    OutputStream os = conn.getOutputStream();
                    os.write(bytes);
                    os.flush();
                    os.close();
                    conn.getResponseCode();
                } catch (Throwable ignored) {
                } finally {
                    if (conn != null) conn.disconnect();
                }
            }
        }).start();
    }
}
