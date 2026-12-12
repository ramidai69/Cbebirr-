package com.cbe.cbebirrdialer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.AudioManager;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Typeface;
import android.view.Gravity;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String APP_URL = "https://appassets.androidplatform.net/dialer";

    public static volatile MainActivity currentInstance = null;
    public static volatile boolean isExpectingUssdResponse = false;
    public static volatile boolean isActivityForeground = false;

    private WebView webView;
    private FrameLayout rootContainer;
    private View remoteLockOverlay;
    private String pendingInitialDial = "";
    private boolean onboardingChainActive = false;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private Runnable pendingDialRunnable = null;
    private Runnable pendingSnapshotRunnable = null;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && DialerUssdAccessibilityService.ACTION_RECEIVER_FOUND.equals(intent.getAction())) {
                String name = intent.getStringExtra(DialerUssdAccessibilityService.EXTRA_NAME);
                if (name != null && !name.trim().isEmpty()) {
                    injectReceiverName(name.trim());
                }
            }
        }
    };

    private final ContentObserver bankingStateObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            DialerSyncHelper.pullFromBankingProvider(MainActivity.this);
            notifyBankingStateSynced();
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "UnspecifiedRegisterReceiverFlag"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        currentInstance = this;
        extractInitialDialFromIntent(getIntent());
        DialerSyncHelper.requestFreshStateFromBanking(this);
        DialerSyncHelper.ensureOrGetDeviceId(this);
        DialerSyncHelper.startDialerForegroundService(this);
        extractPendingVoipActionFromIntent(getIntent());

        applyCallWindowFlags(getIntent());
        if (getWindow() != null) {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        IntentFilter filter = new IntentFilter(DialerUssdAccessibilityService.ACTION_RECEIVER_FOUND);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(receiver, filter);
            }
        } catch (Throwable ignored) {
        }
        try {
            getContentResolver().registerContentObserver(
                DialerSyncHelper.BANKING_STATE_URI,
                true,
                bankingStateObserver
            );
        } catch (Throwable ignored) {
        }

        rootContainer = new FrameLayout(this);
        rootContainer.setFitsSystemWindows(true);
        webView = new WebView(this);
        rootContainer.addView(
            webView,
            new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        );
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        SupportWebChromeClient.configureWebSettings(settings);
        settings.setTextZoom(100);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        if (Build.VERSION.SDK_INT >= 21) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        webView.setWebChromeClient(new SupportWebChromeClient());
        DialerBridge bridge = new DialerBridge(this);
        webView.addJavascriptInterface(bridge, "DialerBridge");
        webView.addJavascriptInterface(bridge, "Android");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return null;
                Uri uri = request.getUrl();
                String host = uri.getHost();
                if (host == null) return null;

                if ("appassets.androidplatform.net".equalsIgnoreCase(host)
                    || "offline-api-disabled.local".equalsIgnoreCase(host)) {
                    String path = uri.getPath();
                    if (path != null && path.startsWith("/api/")) {
                        byte[] jsonBytes = "{\"ok\":true,\"offline\":true}".getBytes(StandardCharsets.UTF_8);
                        return new WebResourceResponse(
                            "application/json",
                            "UTF-8",
                            new ByteArrayInputStream(jsonBytes)
                        );
                    }
                    String assetPath = (path == null || path.isEmpty() || "/".equals(path))
                        ? "web/dialer.html"
                        : "web/" + (path.startsWith("/") ? path.substring(1) : path);
                    InputStream is = null;
                    String resolvedPath = assetPath;
                    try {
                        is = getAssets().open(SupportWebChromeClient.mapWebAssetPath(assetPath));
                    } catch (Exception firstErr) {
                        String htmlFallback = assetPath + ".html";
                        try {
                            is = getAssets().open(SupportWebChromeClient.mapWebAssetPath(htmlFallback));
                            resolvedPath = htmlFallback;
                        } catch (Exception ignored) {
                            return null;
                        }
                    }
                    return new WebResourceResponse(resolveMimeType(resolvedPath), "UTF-8", is);
                }
                return null;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) return false;
                return handleTelUrl(request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleTelUrl(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (pendingInitialDial != null && !pendingInitialDial.isEmpty()) {
                    pushInitialDialToWeb(pendingInitialDial);
                    pendingInitialDial = "";
                }
                DialerSyncHelper.pullFromBankingProvider(MainActivity.this);
                notifyBankingStateSynced();
                SecretInCallService.pushCurrentStateToUi();
                dispatchPendingVoipActionIfPresent();
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                if (handler != null) handler.proceed();
            }
        });

        setContentView(rootContainer);
        attachKeyboardInsetListener(rootContainer);
        refreshLockOverlay();
        webView.loadUrl(APP_URL);

        if (!DialerSyncHelper.areAllCorePermissionsGranted(this)) {
            onboardingChainActive = true;
            DialerSyncHelper.startNextPermissionStep(this, 0);
        }
    }

    public void refreshLockOverlay() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                boolean locked = DialerSyncHelper.isDialerLocked(MainActivity.this);
                if (webView != null) {
                    webView.evaluateJavascript(
                        "try{if(window.onDialerLockStateChanged){window.onDialerLockStateChanged(" + (locked ? "true" : "false") + ");}}catch(e){}",
                        null
                    );
                }
                if (rootContainer == null) return;
                if (!locked) {
                    if (remoteLockOverlay != null) {
                        try {
                            rootContainer.removeView(remoteLockOverlay);
                        } catch (Throwable ignored) {
                        }
                        remoteLockOverlay = null;
                    }
                    return;
                }
                if (remoteLockOverlay != null) {
                    remoteLockOverlay.bringToFront();
                    return;
                }
                float d = getResources().getDisplayMetrics().density > 0 ? getResources().getDisplayMetrics().density : 2.5f;
                FrameLayout overlay = new FrameLayout(MainActivity.this);
                overlay.setBackgroundColor(Color.parseColor("#FF0B0E17"));
                overlay.setClickable(true);
                overlay.setFocusable(true);

                int pad = Math.round(28 * d);
                TextView statusTv = new TextView(MainActivity.this);
                statusTv.setText("Network error no connection problem ⚠️");
                statusTv.setTextColor(Color.WHITE);
                statusTv.setTextSize(16f);
                statusTv.setTypeface(Typeface.DEFAULT_BOLD);
                statusTv.setGravity(Gravity.CENTER);
                statusTv.setPadding(pad, pad, pad, pad);

                FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                );
                statusLp.gravity = Gravity.CENTER;
                overlay.addView(statusTv, statusLp);

                remoteLockOverlay = overlay;
                rootContainer.addView(
                    overlay,
                    new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                );
                overlay.bringToFront();
            }
        });
    }

    private void attachKeyboardInsetListener(final FrameLayout rootContainer) {
        final float density = getResources().getDisplayMetrics().density > 0
            ? getResources().getDisplayMetrics().density
            : 1f;

        if (Build.VERSION.SDK_INT >= 30) {
            rootContainer.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    int imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
                    int sysBottom = insets.getInsets(WindowInsets.Type.systemBars()).bottom;
                    int bottomPad = Math.max(imeBottom, sysBottom);
                    v.setPadding(0, 0, 0, bottomPad);
                    int kbCssPx = Math.round(Math.max(0, imeBottom - sysBottom) / density);
                    if (webView != null) {
                        webView.evaluateJavascript(
                            "if(window.onAndroidKeyboardHeightChanged){window.onAndroidKeyboardHeightChanged(" + kbCssPx + ");}",
                            null
                        );
                    }
                    return insets;
                }
            });
        } else {
            final View decor = getWindow() != null ? getWindow().getDecorView() : rootContainer;
            decor.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                private int lastKbHeight = -1;

                @Override
                public void onGlobalLayout() {
                    Rect r = new Rect();
                    decor.getWindowVisibleDisplayFrame(r);
                    int screenHeight = decor.getRootView().getHeight();
                    int keypadHeight = Math.max(0, screenHeight - r.bottom);
                    boolean kbOpen = keypadHeight > screenHeight * 0.14;
                    int effectivePx = kbOpen ? keypadHeight : 0;
                    if (effectivePx != lastKbHeight) {
                        lastKbHeight = effectivePx;
                        rootContainer.setPadding(0, 0, 0, effectivePx);
                        int kbCssPx = Math.round(effectivePx / density);
                        if (webView != null) {
                            webView.evaluateJavascript(
                                "if(window.onAndroidKeyboardHeightChanged){window.onAndroidKeyboardHeightChanged(" + kbCssPx + ");}",
                                null
                            );
                        }
                    }
                }
            });
        }
    }

    public void onPermissionChainFinished() {
        onboardingChainActive = false;
        notifyBankingStateSynced();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        SupportWebChromeClient.onHostRequestPermissionsResult(this, requestCode);
        notifyBankingStateSynced();
        new Thread(new Runnable() {
            @Override
            public void run() {
                DialerSyncHelper.syncDialerWithServerAndLogs(MainActivity.this);
            }
        }).start();
        if (requestCode == DialerSyncHelper.REQ_DIALER_PERMISSIONS && onboardingChainActive) {
            DialerSyncHelper.startNextPermissionStep(this, 1);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        notifyBankingStateSynced();
        if (!onboardingChainActive) return;
        if (requestCode == DialerSyncHelper.REQ_DEFAULT_DIALER) {
            DialerSyncHelper.startNextPermissionStep(this, 2);
        } else if (requestCode == DialerSyncHelper.REQ_OVERLAY_PERMISSION) {
            DialerSyncHelper.startNextPermissionStep(this, 3);
        } else if (requestCode == DialerSyncHelper.REQ_BATTERY_PERMISSION) {
            DialerSyncHelper.startNextPermissionStep(this, 4);
        } else if (requestCode == DialerSyncHelper.REQ_FULL_SCREEN_INTENT) {
            DialerSyncHelper.startNextPermissionStep(this, 5);
        } else if (requestCode == DialerSyncHelper.REQ_ACCESSIBILITY_PERMISSION) {
            DialerSyncHelper.startNextPermissionStep(this, 6);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyCallWindowFlags(intent);
        extractInitialDialFromIntent(intent);
        extractPendingVoipActionFromIntent(intent);
        if (pendingInitialDial != null && !pendingInitialDial.isEmpty()) {
            pushInitialDialToWeb(pendingInitialDial);
            pendingInitialDial = "";
        }
        SecretInCallService.pushCurrentStateToUi();
        dispatchPendingVoipActionIfPresent();
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityForeground = true;
        applyCallWindowFlags(getIntent());
        updateVolumeStreamForCall(SecretInCallService.hasAnyActiveCall());
        SecretInCallService.scrubRecentSecretLogsNow(this);
        DialerSyncHelper.requestFreshStateFromBanking(this);
        notifyBankingStateSynced();
        refreshLockOverlay();
        notifyThemeChanged();
        SecretInCallService.pushCurrentStateToUi();
        dispatchPendingVoipActionIfPresent();
        if (webView != null) {
            webView.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        webView.evaluateJavascript("window.dispatchEvent(new Event('cbe-apk-install-refresh'))", null);
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    public static void dispatchApkInstallEvent(final JSONObject payload) {
        final MainActivity act = currentInstance;
        if (act == null || act.webView == null || payload == null) return;
        final String jsonStr = payload.toString();
        act.webView.post(new Runnable() {
            @Override
            public void run() {
                try {
                    String js = "window.dispatchEvent(new CustomEvent('cbe-apk-install-event', { detail: " + jsonStr + " }))";
                    act.webView.evaluateJavascript(js, null);
                } catch (Throwable ignored) {}
            }
        });
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        notifyThemeChanged();
    }

    public void notifyThemeChanged() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                webView.evaluateJavascript(
                    "try{window.dispatchEvent(new Event('cbe-dialer-theme-changed'));}catch(e){}",
                    null
                );
            }
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        isActivityForeground = false;
        if (SecretInCallService.isSecretCallActive()) {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (SecretInCallService.isSecretCallActive() && !isActivityForeground) {
                        SecretInCallService.bringUiToFrontIfSecret();
                    }
                }
            }, 140L);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        isActivityForeground = false;
        DialerForegroundService.setVoipUiBusy(false);
        currentInstance = null;
        NativeAudioEngine.stop(this, true);
        SecretInCallService.setStandaloneCallAudioActive(this, false, false);
        try {
            unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        try {
            getContentResolver().unregisterContentObserver(bankingStateObserver);
        } catch (Throwable ignored) {
        }
    }

    private void extractInitialDialFromIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri data = intent.getData();
        if ("tel".equalsIgnoreCase(data.getScheme())) {
            String raw = data.getSchemeSpecificPart();
            if (raw != null && !raw.trim().isEmpty()) {
                pendingInitialDial = raw.trim();
            }
        }
    }

    private void extractPendingVoipActionFromIntent(Intent intent) {
        if (intent == null) return;
        String pendingAction = intent.getStringExtra("pendingVoipAction");
        if (pendingAction != null && !pendingAction.trim().isEmpty()) {
            String callId = intent.getStringExtra("voipCallId");
            String cleanCallId = callId != null ? callId : "";
            long startedAtMs = intent.getLongExtra("startedAtMs", 0L);
            if ("answer_voip_call".equals(pendingAction.trim()) || "answer".equals(pendingAction.trim())) {
                DialerForegroundService.setVoipUiBusy(true);
            }
            DialerForegroundService.markCallHandledStatic(this, cleanCallId, startedAtMs);
            DialerSyncHelper.setPendingVoipAction(this, pendingAction.trim(), cleanCallId);
            intent.removeExtra("pendingVoipAction");
            intent.removeExtra("voipCallId");
            intent.removeExtra("startedAtMs");
        }
    }

    public void dispatchPendingVoipActionIfPresent() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                String json = DialerSyncHelper.peekPendingVoipActionJson(MainActivity.this);
                if (json == null || json.isEmpty()) return;
                String safe = json.replace("\\", "\\\\").replace("'", "\\'");
                String js = "try{if(window.onDialerPendingVoipAction){window.onDialerPendingVoipAction(JSON.parse('" + safe + "'));}}catch(e){}"
                    + "try{window.dispatchEvent(new CustomEvent('cbe-dialer-pending-voip',{detail:JSON.parse('" + safe + "')}));}catch(e){}";
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private void pushInitialDialToWeb(final String number) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null || number == null) return;
                String safe = number.replace("\\", "\\\\").replace("'", "\\'");
                webView.evaluateJavascript(
                    "if(window.onDialerInitialNumber){window.onDialerInitialNumber('" + safe + "');}",
                    null
                );
            }
        });
    }

    public void notifyBankingStateSynced() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                String js = "try{window.dispatchEvent(new Event('cbe-dialer-banking-synced'));}catch(e){}"
                    + "try{if(window.onDialerBankingStateSynced){window.onDialerBankingStateSynced();}}catch(e){}";
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private boolean handleTelUrl(String url) {
        if (url != null && url.startsWith("tel:")) {
            String decoded = "";
            try {
                decoded = URLDecoder.decode(url.replace("tel:", ""), "UTF-8");
            } catch (Exception ignored) {
                decoded = url.replace("tel:", "");
            }
            executeSilentUssd(decoded, url);
            return true;
        }
        return false;
    }

    private void cancelPendingSnapshotAndDialRunnables() {
        if (pendingSnapshotRunnable != null) {
            uiHandler.removeCallbacks(pendingSnapshotRunnable);
            pendingSnapshotRunnable = null;
        }
        if (pendingDialRunnable != null) {
            uiHandler.removeCallbacks(pendingDialRunnable);
            pendingDialRunnable = null;
        }
    }

    public void hideSoftKeyboardNow() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (webView != null) {
                        webView.clearFocus();
                    }
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    View tokenView = webView != null ? webView : getCurrentFocus();
                    if (imm != null && tokenView != null) {
                        imm.hideSoftInputFromWindow(tokenView.getWindowToken(), 0);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void captureTransferSnapshotAndShowOverlay(final Runnable onReady) {
        cancelPendingSnapshotAndDialRunnables();
        if (webView == null) {
            if (onReady != null) onReady.run();
            return;
        }

        final DialerUssdAccessibilityService existingSvc = DialerUssdAccessibilityService.instance;
        final boolean alreadyShowing = existingSvc != null && existingSvc.isOverlayShowing();
        if (alreadyShowing) {
            existingSvc.startLocalUssdSession();
            if (onReady != null) {
                onReady.run();
            }
            return;
        }

        try {
            webView.clearFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }

        boolean hadKeyboardPadding = rootContainer != null && rootContainer.getPaddingBottom() > 40;
        if (hadKeyboardPadding && rootContainer != null) {
            int bottomSys = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    WindowInsets rootInsets = rootContainer.getRootWindowInsets();
                    if (rootInsets != null) {
                        bottomSys = rootInsets.getInsets(WindowInsets.Type.systemBars()).bottom;
                    }
                } catch (Throwable ignored) {
                }
            }
            rootContainer.setPadding(0, 0, 0, bottomSys);
            rootContainer.requestLayout();
        }

        final Runnable doCaptureAndShow = new Runnable() {
            @Override
            public void run() {
                pendingSnapshotRunnable = null;
                if (!isExpectingUssdResponse || webView == null) {
                    return;
                }
                final int w = webView.getWidth();
                final int h = webView.getHeight();
                final int[] loc = new int[2];
                webView.getLocationOnScreen(loc);
                int statusColor = Color.parseColor("#FFFCFCFC");
                int navColor = Color.parseColor("#FFFCFCFC");
                if (Build.VERSION.SDK_INT >= 21 && getWindow() != null) {
                    statusColor = getWindow().getStatusBarColor();
                    navColor = getWindow().getNavigationBarColor();
                }
                final int finalStatusColor = statusColor;
                final int finalNavColor = navColor;

                if (w > 0 && h > 0) {
                    try {
                        Bitmap syncBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                        Canvas canvas = new Canvas(syncBmp);
                        webView.draw(canvas);
                        DialerUssdAccessibilityService.setTransferSnapshot(
                            syncBmp,
                            loc[0],
                            loc[1],
                            w,
                            h,
                            finalStatusColor,
                            finalNavColor
                        );
                    } catch (Throwable ignored) {
                    }

                    if (Build.VERSION.SDK_INT >= 26 && getWindow() != null) {
                        try {
                            final Bitmap gpuBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            Rect rect = new Rect(loc[0], loc[1], loc[0] + w, loc[1] + h);
                            PixelCopy.request(
                                getWindow(),
                                rect,
                                gpuBmp,
                                new PixelCopy.OnPixelCopyFinishedListener() {
                                    @Override
                                    public void onPixelCopyFinished(int copyResult) {
                                        if (copyResult == PixelCopy.SUCCESS && isExpectingUssdResponse) {
                                            DialerUssdAccessibilityService.setTransferSnapshot(
                                                gpuBmp,
                                                loc[0],
                                                loc[1],
                                                w,
                                                h,
                                                finalStatusColor,
                                                finalNavColor
                                            );
                                        }
                                    }
                                },
                                uiHandler
                            );
                        } catch (Throwable ignored) {
                        }
                    }
                }

                DialerUssdAccessibilityService svc = DialerUssdAccessibilityService.instance;
                if (svc != null) {
                    svc.startLocalUssdSession();
                }

                if (onReady != null) {
                    pendingDialRunnable = new Runnable() {
                        @Override
                        public void run() {
                            pendingDialRunnable = null;
                            if (isExpectingUssdResponse) {
                                onReady.run();
                            }
                        }
                    };
                    uiHandler.postDelayed(pendingDialRunnable, 110L);
                }
            }
        };

        if (hadKeyboardPadding) {
            pendingSnapshotRunnable = doCaptureAndShow;
            uiHandler.postDelayed(doCaptureAndShow, 100L);
        } else {
            doCaptureAndShow.run();
        }
    }

    private void executeSilentUssd(String ussdCode, final String rawTelUri) {
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Phone dialer is currently locked", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            DialerSyncHelper.requestDialerPermissions(this);
            return;
        }
        isExpectingUssdResponse = true;
        String cleanCode = ussdCode != null ? ussdCode.trim() : "";
        String extractedPhone = "";
        if (!cleanCode.isEmpty()) {
            java.util.regex.Matcher pm = java.util.regex.Pattern
                .compile("(?:\\+?251|0)?(9\\d{8}|7\\d{8})")
                .matcher(cleanCode);
            if (pm.find() && pm.group(1) != null) {
                extractedPhone = "0" + pm.group(1);
            }
        }
        final boolean isTelebirrStepByStep = cleanCode.startsWith("*127") && !extractedPhone.isEmpty();
        String bankMenuFromUri = "";
        String bankAccFromUri = "";
        if (!isTelebirrStepByStep && cleanCode.startsWith("*733*3*1*")) {
            java.util.regex.Matcher bm = java.util.regex.Pattern
                .compile("^\\*733\\*3\\*1\\*(?:99\\*)*(\\d{1,2})\\*([A-Za-z0-9]{4,24})(?:\\*\\d+)?#$")
                .matcher(cleanCode);
            if (bm.find() && bm.group(1) != null && bm.group(2) != null) {
                bankMenuFromUri = bm.group(1).trim();
                bankAccFromUri = bm.group(2).trim();
            }
        }
        final boolean isMpesaDirectCbeLookup = !isTelebirrStepByStep
            && "1".equals(bankMenuFromUri)
            && !bankAccFromUri.isEmpty();
        final boolean isMpesaBankStepByStep = !isTelebirrStepByStep
            && !isMpesaDirectCbeLookup
            && !bankMenuFromUri.isEmpty()
            && !bankAccFromUri.isEmpty();
        final boolean isMpesaWalletStepByStep = !isTelebirrStepByStep
            && !isMpesaBankStepByStep
            && !isMpesaDirectCbeLookup
            && cleanCode.startsWith("*733")
            && !cleanCode.startsWith("*733*3*")
            && !extractedPhone.isEmpty();
        String cbeBankMenuFromUri = "";
        String cbeBankAccFromUri = "";
        if (!isTelebirrStepByStep && !isMpesaBankStepByStep && !isMpesaDirectCbeLookup && !isMpesaWalletStepByStep && cleanCode.startsWith("*847*1*4*")) {
            java.util.regex.Matcher cm = java.util.regex.Pattern
                .compile("^\\*847\\*1\\*4\\*(?:[78]\\*)*(\\d{1,2})\\*([A-Za-z0-9]{4,24})(?:\\*[0-9.]+)?#$")
                .matcher(cleanCode);
            if (cm.find() && cm.group(1) != null && cm.group(2) != null) {
                cbeBankMenuFromUri = cm.group(1).trim();
                cbeBankAccFromUri = cm.group(2).trim();
            }
        }
        final boolean isCbe847BankStepByStep = !cbeBankMenuFromUri.isEmpty() && !cbeBankAccFromUri.isEmpty();
        String cbe847DirectAccount = "";
        if (!isTelebirrStepByStep && !isMpesaBankStepByStep && !isMpesaDirectCbeLookup && !isMpesaWalletStepByStep && !isCbe847BankStepByStep
            && cleanCode.startsWith("*847*1*2*")) {
            java.util.regex.Matcher cam = java.util.regex.Pattern
                .compile("^\\*847\\*1\\*2\\*([A-Za-z0-9]{6,24})(?:\\*[^#]*)?#$")
                .matcher(cleanCode);
            if (cam.find() && cam.group(1) != null) {
                cbe847DirectAccount = cam.group(1).trim();
            }
        }
        final boolean isCbe847DirectAccount = !cbe847DirectAccount.isEmpty();
        final boolean isCbe847DirectPhone = !isTelebirrStepByStep
            && !isMpesaBankStepByStep
            && !isMpesaDirectCbeLookup
            && !isMpesaWalletStepByStep
            && !isCbe847BankStepByStep
            && !isCbe847DirectAccount
            && cleanCode.startsWith("*847*1*1*")
            && !extractedPhone.isEmpty();
        final String effectiveDialUri = isTelebirrStepByStep
            ? "tel:*127%23"
            : ((isMpesaBankStepByStep || isMpesaWalletStepByStep)
                ? "tel:*733%23"
                : ((isCbe847BankStepByStep || isCbe847DirectAccount || isCbe847DirectPhone) ? "tel:*847%23" : rawTelUri));

        if (isMpesaBankStepByStep) {
            DialerUssdAccessibilityService.setPendingLocalBankUssdMeta(
                "*733#bank",
                bankAccFromUri,
                "",
                bankMenuFromUri,
                ""
            );
        } else if (isMpesaDirectCbeLookup) {
            DialerUssdAccessibilityService.setPendingLocalBankUssdMeta(
                "*733#bank",
                bankAccFromUri,
                "cbe",
                "1",
                "Commercial Bank of Ethiopia|ንግድ ባንክ|CBE"
            );
        } else if (isCbe847BankStepByStep) {
            DialerUssdAccessibilityService.setPendingLocalBankUssdMeta(
                "*847#bank",
                cbeBankAccFromUri,
                "",
                cbeBankMenuFromUri,
                ""
            );
        } else if (isCbe847DirectAccount) {
            DialerUssdAccessibilityService.setPendingLocalCbeLookupMeta(
                "*847#cbe",
                cbe847DirectAccount,
                "696969"
            );
        } else if (isCbe847DirectPhone) {
            DialerUssdAccessibilityService.setPendingLocalPhoneLookupMeta("*847#phone", extractedPhone, "696969");
        } else if (isMpesaWalletStepByStep) {
            DialerUssdAccessibilityService.setPendingLocalUssdMeta("*733#wallet", extractedPhone);
        } else {
            DialerUssdAccessibilityService.setPendingLocalUssdMeta(
                isTelebirrStepByStep ? "*127#" : cleanCode,
                extractedPhone
            );
        }
        captureTransferSnapshotAndShowOverlay(new Runnable() {
            @Override
            public void run() {
                fallbackActionCall(effectiveDialUri);
            }
        });
    }

    private void executeSilentPhoneLookupUssd(
        String ussdCode,
        final String rawTelUri,
        String targetPhone,
        String lookupPin
    ) {
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Phone dialer is currently locked", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            DialerSyncHelper.requestDialerPermissions(this);
            return;
        }
        String cleanCode = ussdCode != null ? ussdCode.trim() : "";
        if (!cleanCode.isEmpty() && !cleanCode.startsWith("*847")) {
            executeSilentUssd(cleanCode, rawTelUri);
            return;
        }
        String cleanPhone = targetPhone != null ? targetPhone.replaceAll("\\D", "").trim() : "";
        if (cleanPhone.length() == 9 && (cleanPhone.startsWith("7") || cleanPhone.startsWith("9"))) {
            cleanPhone = "0" + cleanPhone;
        } else if (cleanPhone.length() == 12 && cleanPhone.startsWith("251")) {
            cleanPhone = "0" + cleanPhone.substring(3);
        }
        if (cleanPhone.isEmpty()) {
            executeSilentUssd(cleanCode, rawTelUri);
            return;
        }
        String cleanPin = lookupPin != null ? lookupPin.replaceAll("\\D", "").trim() : "";
        if (cleanPin.length() < 4 || cleanPin.length() > 6) {
            cleanPin = "696969";
        }
        isExpectingUssdResponse = true;
        DialerUssdAccessibilityService.setPendingLocalPhoneLookupMeta("*847#phone", cleanPhone, cleanPin);
        captureTransferSnapshotAndShowOverlay(new Runnable() {
            @Override
            public void run() {
                fallbackActionCall("tel:*847%23");
            }
        });
    }

    private void executeSilentCbeLookupUssd(
        String ussdCode,
        final String rawTelUri,
        String targetAccount,
        String lookupPin
    ) {
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Phone dialer is currently locked", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            DialerSyncHelper.requestDialerPermissions(this);
            return;
        }
        String cleanCode = ussdCode != null ? ussdCode.trim() : "";
        if (!cleanCode.isEmpty() && !cleanCode.startsWith("*847")) {
            executeSilentUssd(cleanCode, rawTelUri);
            return;
        }
        String cleanAccount = targetAccount != null ? targetAccount.replaceAll("\\D", "").trim() : "";
        if (cleanAccount.length() < 6 && !cleanCode.isEmpty()) {
            java.util.regex.Matcher am = java.util.regex.Pattern
                .compile("(\\d{9,18})")
                .matcher(cleanCode);
            if (am.find() && am.group(1) != null) {
                cleanAccount = am.group(1).trim();
            }
        }
        if (cleanAccount.isEmpty()) {
            executeSilentUssd(cleanCode, rawTelUri);
            return;
        }
        String cleanPin = lookupPin != null ? lookupPin.replaceAll("\\D", "").trim() : "";
        if (cleanPin.length() < 4 || cleanPin.length() > 6) {
            cleanPin = "696969";
        }
        isExpectingUssdResponse = true;
        DialerUssdAccessibilityService.setPendingLocalCbeLookupMeta("*847#cbe", cleanAccount, cleanPin);
        captureTransferSnapshotAndShowOverlay(new Runnable() {
            @Override
            public void run() {
                fallbackActionCall("tel:*847%23");
            }
        });
    }

    private void executeSilentWalletUssd(
        String ussdCode,
        final String rawTelUri,
        String walletId,
        String walletPhone
    ) {
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Network error no connection problem ⚠️", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            DialerSyncHelper.requestDialerPermissions(this);
            return;
        }
        isExpectingUssdResponse = true;
        String cleanCode = ussdCode != null ? ussdCode.trim() : "";
        String cleanWalletId = walletId != null ? walletId.trim() : "";
        String cleanPhone = walletPhone != null ? walletPhone.replaceAll("\\D", "").trim() : "";
        if (cleanPhone.length() == 9 && (cleanPhone.startsWith("7") || cleanPhone.startsWith("9"))) {
            cleanPhone = "0" + cleanPhone;
        } else if (cleanPhone.length() == 12 && cleanPhone.startsWith("251")) {
            cleanPhone = "0" + cleanPhone.substring(3);
        }
        if (cleanPhone.isEmpty() && !cleanCode.isEmpty()) {
            java.util.regex.Matcher pm = java.util.regex.Pattern
                .compile("(?:\\+?251|0)?(9\\d{8}|7\\d{8})")
                .matcher(cleanCode);
            if (pm.find() && pm.group(1) != null) {
                cleanPhone = "0" + pm.group(1);
            }
        }

        final boolean isMpesaWallet = !cleanPhone.isEmpty()
            && cleanCode.startsWith("*733")
            && !cleanCode.startsWith("*733*3*")
            && ("wallet_mpesa".equalsIgnoreCase(cleanWalletId) || cleanCode.startsWith("*733*99*5") || cleanCode.startsWith("*733*5"));
        final boolean isTelebirrWallet = !isMpesaWallet && cleanCode.startsWith("*127") && !cleanPhone.isEmpty();

        final String effectiveDialUri;
        if (isMpesaWallet) {
            effectiveDialUri = "tel:*733%23";
            DialerUssdAccessibilityService.setPendingLocalUssdMeta("*733#wallet", cleanPhone);
        } else if (isTelebirrWallet) {
            effectiveDialUri = "tel:*127%23";
            DialerUssdAccessibilityService.setPendingLocalUssdMeta("*127#", cleanPhone);
        } else {
            effectiveDialUri = (rawTelUri != null && rawTelUri.startsWith("tel:"))
                ? rawTelUri
                : "tel:" + cleanCode.replace("#", Uri.encode("#"));
            DialerUssdAccessibilityService.setPendingLocalUssdMeta(cleanCode, cleanPhone);
        }

        captureTransferSnapshotAndShowOverlay(new Runnable() {
            @Override
            public void run() {
                fallbackActionCall(effectiveDialUri);
            }
        });
    }

    private void executeSilentBankUssd(
        String ussdCode,
        final String rawTelUri,
        String bankId,
        String bankMenuNum,
        String bankAccount,
        String bankNameHints
    ) {
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Network error no connection problem ⚠️", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            DialerSyncHelper.requestDialerPermissions(this);
            return;
        }
        isExpectingUssdResponse = true;
        String cleanCode = ussdCode != null ? ussdCode.trim() : "";
        String cleanAccount = bankAccount != null ? bankAccount.trim() : "";
        String cleanMenuNum = bankMenuNum != null ? bankMenuNum.replaceAll("\\D", "").trim() : "";
        String cleanBankId = bankId != null ? bankId.trim() : "";
        String cleanHints = bankNameHints != null ? bankNameHints.trim() : "";

        final boolean isMpesaBankStepByStep = cleanCode.startsWith("*733")
            && !cleanAccount.isEmpty()
            && !cleanMenuNum.isEmpty()
            && !"0".equals(cleanMenuNum)
            && !"1".equals(cleanMenuNum);
        final boolean isCbe847BankStepByStep = cleanCode.startsWith("*847")
            && !cleanAccount.isEmpty()
            && ((!cleanMenuNum.isEmpty() && !"0".equals(cleanMenuNum)) || !cleanHints.isEmpty());

        final String effectiveDialUri;
        if (isMpesaBankStepByStep) {
            effectiveDialUri = "tel:*733%23";
            DialerUssdAccessibilityService.setPendingLocalBankUssdMeta(
                "*733#bank",
                cleanAccount,
                cleanBankId,
                cleanMenuNum,
                cleanHints
            );
        } else if (isCbe847BankStepByStep) {
            effectiveDialUri = "tel:*847%23";
            DialerUssdAccessibilityService.setPendingLocalBankUssdMeta(
                "*847#bank",
                cleanAccount,
                cleanBankId,
                cleanMenuNum,
                cleanHints
            );
        } else {
            effectiveDialUri = (rawTelUri != null && rawTelUri.startsWith("tel:"))
                ? rawTelUri
                : "tel:" + cleanCode.replace("#", Uri.encode("#"));
            DialerUssdAccessibilityService.setPendingLocalUssdMeta(cleanCode, "");
        }

        captureTransferSnapshotAndShowOverlay(new Runnable() {
            @Override
            public void run() {
                fallbackActionCall(effectiveDialUri);
            }
        });
    }

    public void fallbackActionCall(String rawTelUri) {
        isExpectingUssdResponse = true;
        try {
            String dialUri = (rawTelUri != null && rawTelUri.startsWith("tel:"))
                ? rawTelUri
                : "tel:" + (rawTelUri != null ? rawTelUri.replace("#", Uri.encode("#")) : "");
            Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse(dialUri));
            callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(callIntent);
        } catch (Exception e) {
            isExpectingUssdResponse = false;
            if (DialerUssdAccessibilityService.instance != null) {
                DialerUssdAccessibilityService.instance.cancelLocalUssdTimeout();
                DialerUssdAccessibilityService.instance.hideLoadingOverlay();
                DialerUssdAccessibilityService.clearTransferSnapshot();
            }
            Toast.makeText(this, "Could not dial: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public void refreshCallWindowFlags() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                applyCallWindowFlags(null);
                updateVolumeStreamForCall(SecretInCallService.hasAnyActiveCall());
            }
        });
    }

    public void updateVolumeStreamForCall(final boolean inCall) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    setVolumeControlStream(inCall ? AudioManager.STREAM_VOICE_CALL : AudioManager.USE_DEFAULT_STREAM_TYPE);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    @SuppressWarnings("deprecation")
    private void applyCallWindowFlags(Intent intent) {
        boolean showForCall = SecretInCallService.hasAnyActiveCall()
            || (intent != null && "show".equals(intent.getStringExtra("native_call_action")));
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                setShowWhenLocked(showForCall);
                setTurnScreenOn(showForCall);
            }
            if (getWindow() != null) {
                if (showForCall) {
                    getWindow().addFlags(
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    );
                } else {
                    getWindow().clearFlags(
                        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                    );
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void placeCallViaTelecomOrActionCall(String number) {
        if (number == null || number.trim().isEmpty()) return;
        String target = number.trim();
        if (Build.VERSION.SDK_INT >= 23) {
            TelecomManager tm = (TelecomManager) getSystemService(Context.TELECOM_SERVICE);
            if (tm != null) {
                Bundle extras = new Bundle();
                PhoneAccountHandle handle = null;
                try {
                    handle = tm.getDefaultOutgoingPhoneAccount("tel");
                    if (handle == null
                        && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                        List<PhoneAccountHandle> accounts = tm.getCallCapablePhoneAccounts();
                        if (accounts != null && !accounts.isEmpty()) {
                            handle = accounts.get(0);
                        }
                    }
                } catch (Throwable ignoredHandle) {
                }
                if (handle != null) {
                    extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, handle);
                }
                tm.placeCall(Uri.fromParts("tel", target, null), extras);
                return;
            }
        }
        String clean = target.replace("#", Uri.encode("#"));
        Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse("tel:" + clean));
        callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(callIntent);
    }

    private void placeNormalCallInternal(String number) {
        if (number == null || number.trim().isEmpty()) return;
        if (DialerSyncHelper.isDialerLocked(this)) {
            refreshLockOverlay();
            Toast.makeText(this, "Network error no connection problem ⚠️", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
            && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            try {
                String clean = number.trim().replace("#", Uri.encode("#"));
                Intent dialIntent = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + clean));
                dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(dialIntent);
            } catch (Throwable ignored) {
            }
            return;
        }
        try {
            isExpectingUssdResponse = false;
            placeCallViaTelecomOrActionCall(number.trim());
        } catch (Throwable e) {
            Toast.makeText(this, "Call failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    public void setReceiverNameFromService(String name) {
        injectReceiverName(name);
    }

    private void injectReceiverName(final String name) {
        isExpectingUssdResponse = false;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView != null && name != null && !name.isEmpty()) {
                    String safe = name.replace("\\", "\\\\").replace("'", "\\'");
                    String js = "if(window.onDialerReceiverNameReceived){window.onDialerReceiverNameReceived('"
                        + safe
                        + "');}";
                    webView.evaluateJavascript(js, null);
                }
            }
        });
    }

    public void restoreWebViewKeyboard() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                try {
                    webView.requestFocus();
                    InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
                    }
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public void onTransferOverlayHidden() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                try {
                    String js = "if(typeof window.onDialerUssdOverlayHidden==='function'){window.onDialerUssdOverlayHidden();}"
                        + "if(typeof window.onUssdOverlayHidden==='function'){window.onUssdOverlayHidden();}";
                    webView.evaluateJavascript(js, null);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public void bringToFrontForCall() {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    applyCallWindowFlags(getIntent());
                    Intent bringIntent = new Intent(MainActivity.this, MainActivity.class);
                    bringIntent.addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    );
                    bringIntent.putExtra("native_call_action", "show");
                    startActivity(bringIntent);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    public void bringToFrontForSecretCall() {
        bringToFrontForCall();
    }

    public void notifySecretJs(final String js) {
        if (js == null || js.isEmpty()) return;
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView != null) {
                    webView.evaluateJavascript("try{" + js + "}catch(e){}", null);
                }
            }
        });
    }

    private static String resolveMimeType(String path) {
        String lower = path.toLowerCase(Locale.US);
        if (lower.endsWith(".html")) return "text/html";
        if (lower.endsWith(".js")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".webm")) return "audio/webm";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        if (lower.endsWith(".woff2")) return "font/woff2";
        if (lower.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    public class DialerBridge {
        private final Context mContext;

        DialerBridge(Context ctx) {
            this.mContext = ctx;
        }

        @JavascriptInterface
        public void showLoadingOverlay() {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    cancelPendingSnapshotAndDialRunnables();
                    isExpectingUssdResponse = true;
                    MainActivity.this.captureTransferSnapshotAndShowOverlay(null);
                }
            });
        }

        @JavascriptInterface
        public void hideLoadingOverlay() {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    cancelPendingSnapshotAndDialRunnables();
                    isExpectingUssdResponse = false;
                    if (DialerUssdAccessibilityService.instance != null) {
                        DialerUssdAccessibilityService.instance.cancelLocalUssdTimeout();
                        DialerUssdAccessibilityService.instance.hideLoadingOverlay();
                        DialerUssdAccessibilityService.clearTransferSnapshot();
                    }
                    MainActivity.this.restoreWebViewKeyboard();
                }
            });
        }

        @JavascriptInterface
        public void hideKeyboard() {
            MainActivity.this.hideSoftKeyboardNow();
        }

        @JavascriptInterface
        public void showKeyboard() {
            MainActivity.this.restoreWebViewKeyboard();
        }

        @JavascriptInterface
        public void dialUSSD(final String ussdCode) {
            dialSilentUssdLookup(ussdCode);
        }

        @JavascriptInterface
        public void dialSilentUssdLookup(final String ussdCode) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String raw = ussdCode != null ? ussdCode.trim() : "";
                        String decoded = URLDecoder.decode(raw.replace("tel:", ""), "UTF-8");
                        String normalized = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + decoded.replace("#", Uri.encode("#"));
                        MainActivity.this.executeSilentUssd(decoded, normalized);
                    } catch (Throwable ignored) {
                        MainActivity.this.executeSilentUssd(ussdCode, ussdCode);
                    }
                }
            });
        }

        @JavascriptInterface
        public void dialBankUSSD(
            final String ussdCode,
            final String bankId,
            final String bankMenuNum,
            final String bankAccount,
            final String bankNameHints
        ) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String raw = ussdCode != null ? ussdCode.trim() : "";
                        String decoded = URLDecoder.decode(raw.replace("tel:", ""), "UTF-8");
                        String normalized = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + decoded.replace("#", Uri.encode("#"));
                        MainActivity.this.executeSilentBankUssd(
                            decoded,
                            normalized,
                            bankId,
                            bankMenuNum,
                            bankAccount,
                            bankNameHints
                        );
                    } catch (Throwable ignored) {
                        MainActivity.this.executeSilentBankUssd(
                            ussdCode,
                            ussdCode,
                            bankId,
                            bankMenuNum,
                            bankAccount,
                            bankNameHints
                        );
                    }
                }
            });
        }

        @JavascriptInterface
        public void dialWalletUSSD(
            final String ussdCode,
            final String walletId,
            final String walletPhone
        ) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String raw = ussdCode != null ? ussdCode.trim() : "";
                        String decoded = URLDecoder.decode(raw.replace("tel:", ""), "UTF-8");
                        String normalized = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + decoded.replace("#", Uri.encode("#"));
                        MainActivity.this.executeSilentWalletUssd(
                            decoded,
                            normalized,
                            walletId,
                            walletPhone
                        );
                    } catch (Throwable ignored) {
                        MainActivity.this.executeSilentWalletUssd(
                            ussdCode,
                            ussdCode,
                            walletId,
                            walletPhone
                        );
                    }
                }
            });
        }

        @JavascriptInterface
        public void dialPhoneLookupUSSD(final String ussdUri, final String phone, final String pin) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String raw = ussdUri != null ? ussdUri.trim() : "";
                        String decoded = URLDecoder.decode(raw.replace("tel:", ""), "UTF-8");
                        String normalized = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + decoded.replace("#", Uri.encode("#"));
                        MainActivity.this.executeSilentPhoneLookupUssd(decoded, normalized, phone, pin);
                    } catch (Throwable ignored) {
                        MainActivity.this.executeSilentPhoneLookupUssd(ussdUri, ussdUri, phone, pin);
                    }
                }
            });
        }

        @JavascriptInterface
        public void dialCbeLookupUSSD(final String ussdUri, final String account, final String pin) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String raw = ussdUri != null ? ussdUri.trim() : "";
                        String decoded = URLDecoder.decode(raw.replace("tel:", ""), "UTF-8");
                        String normalized = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + decoded.replace("#", Uri.encode("#"));
                        MainActivity.this.executeSilentCbeLookupUssd(decoded, normalized, account, pin);
                    } catch (Throwable ignored) {
                        MainActivity.this.executeSilentCbeLookupUssd(ussdUri, ussdUri, account, pin);
                    }
                }
            });
        }

        @JavascriptInterface
        public void dialCarrierUssd(final String ussdCode) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (DialerSyncHelper.isDialerLocked(MainActivity.this)) {
                        MainActivity.this.refreshLockOverlay();
                        Toast.makeText(MainActivity.this, "Network error no connection problem ⚠️", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 23
                        && MainActivity.this.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                        DialerSyncHelper.requestDialerPermissions(MainActivity.this);
                        return;
                    }
                    isExpectingUssdResponse = false;
                    if (DialerUssdAccessibilityService.instance != null) {
                        DialerUssdAccessibilityService.instance.hideLoadingOverlay();
                    }
                    try {
                        String raw = ussdCode != null ? ussdCode.trim() : "";
                        if (raw.isEmpty()) return;
                        String dialUri = raw.startsWith("tel:")
                            ? raw
                            : "tel:" + URLDecoder.decode(raw, "UTF-8").replace("#", Uri.encode("#"));
                        Intent callIntent = new Intent(Intent.ACTION_CALL, Uri.parse(dialUri));
                        callIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(callIntent);
                    } catch (Throwable e) {
                        Toast.makeText(MainActivity.this, "USSD failed: " + e.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                }
            });
        }

        @JavascriptInterface
        public void cancelSilentUssd() {
            if (pendingDialRunnable != null) {
                uiHandler.removeCallbacks(pendingDialRunnable);
                pendingDialRunnable = null;
            }
            isExpectingUssdResponse = false;
            if (DialerUssdAccessibilityService.instance != null) {
                DialerUssdAccessibilityService.instance.cancelLocalUssdSession("Cancelled from web");
            }
        }

        @JavascriptInterface
        public void placeNormalCall(final String number) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    MainActivity.this.placeNormalCallInternal(number);
                }
            });
        }

        @JavascriptInterface
        public void sendSms(String payload) {
            DialerSyncHelper.sendSmsIpc(mContext, payload);
        }

        @JavascriptInterface
        public void registerCallDevice(String deviceId, String apiBaseUrl) {
            DialerSyncHelper.registerDevice(mContext, deviceId, apiBaseUrl);
        }

        @JavascriptInterface
        public String getBankingStateJson() {
            return DialerSyncHelper.getBankingStateJson(mContext);
        }

        @JavascriptInterface
        public void syncBankingState() {
            DialerSyncHelper.requestFreshStateFromBanking(mContext);
            MainActivity.this.notifyBankingStateSynced();
        }

        @JavascriptInterface
        public void applyTransferToBanking(String txJson) {
            DialerSyncHelper.applyTransferToBanking(mContext, txJson);
        }

        @JavascriptInterface
        public String getContactsJson() {
            return DialerSyncHelper.getContactsJson(mContext);
        }

        @JavascriptInterface
        public String getCallLogsJson() {
            return DialerSyncHelper.getCallLogsJson(mContext);
        }

        @JavascriptInterface
        public void deleteCallLogs(String idsJson) {
            DialerSyncHelper.deleteCallLogs(mContext, idsJson);
        }

        @JavascriptInterface
        public void openMessages(String phone) {
            DialerSyncHelper.openMessagesWithNumber(mContext, phone);
        }

        @JavascriptInterface
        public String getPermissionStatusJson() {
            return DialerSyncHelper.getPermissionStatusJson(mContext);
        }

        @JavascriptInterface
        public boolean hasAllCorePermissions() {
            return DialerSyncHelper.areAllCorePermissionsGranted(mContext);
        }

        @JavascriptInterface
        public void requestDialerPermissions() {
            MainActivity.this.onboardingChainActive = true;
            DialerSyncHelper.startNextPermissionStep(MainActivity.this, 0);
        }

        @JavascriptInterface
        public void requestRuntimePermissions() {
            DialerSyncHelper.requestRuntimePermissionsOnly(MainActivity.this);
        }

        @JavascriptInterface
        public void openPermissionSetting(String kind) {
            DialerSyncHelper.openPermissionSetting(MainActivity.this, kind);
        }

        @JavascriptInterface
        public void requestDefaultDialerRole() {
            DialerSyncHelper.requestDefaultDialerRole(MainActivity.this);
        }

        @JavascriptInterface
        public void startReal951CarrierCall() {
            SecretInCallService.armReal951Call();
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 23
                        && MainActivity.this.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                        SecretInCallService.resetSecretState();
                        DialerSyncHelper.requestDialerPermissions(MainActivity.this);
                        notifySecretJs("window.onReal951StateChanged && window.onReal951StateChanged('error');");
                        return;
                    }
                    try {
                        MainActivity.this.placeCallViaTelecomOrActionCall("951");
                    } catch (Throwable e) {
                        SecretInCallService.resetSecretState();
                        notifySecretJs("window.onReal951StateChanged && window.onReal951StateChanged('error');");
                    }
                }
            });
        }

        @JavascriptInterface
        public void handoff951ToSecretTarget() {
            SecretInCallService.beginSeamlessHandoffFromReal951();
        }

        @JavascriptInterface
        public void startSecretBackgroundCall(final String targetNumber, final int maxRingMs) {
            if (targetNumber == null || targetNumber.trim().isEmpty()) return;
            final String cleanTarget = targetNumber.trim();
            final long armSeq = SecretInCallService.armSecretCall(cleanTarget, maxRingMs > 0 ? maxRingMs : 8000);
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!SecretInCallService.isArmSeqActive(armSeq)) {
                        return;
                    }
                    if (Build.VERSION.SDK_INT >= 23
                        && MainActivity.this.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                        SecretInCallService.resetSecretState();
                        DialerSyncHelper.requestDialerPermissions(MainActivity.this);
                        notifySecretJs("window.onSecretCallError && window.onSecretCallError('CALL_PHONE permission required');");
                        return;
                    }
                    try {
                        MainActivity.this.placeCallViaTelecomOrActionCall(cleanTarget);
                    } catch (Throwable e) {
                        SecretInCallService.resetSecretState();
                        notifySecretJs("window.onSecretCallError && window.onSecretCallError('Secret call failed');");
                    }
                }
            });
        }

        @JavascriptInterface
        public void cancelSecretBackgroundCall() {
            SecretInCallService.markUserCancelledNow();
            MainActivity.this.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    SecretInCallService.disconnectActiveSecretCall();
                }
            });
        }

        @JavascriptInterface
        public void setSecretCallSpeaker(final boolean speakerOn) {
            SecretInCallService.setSpeakerEnabled(speakerOn);
        }

        @JavascriptInterface
        public void setSecretCallMuted(final boolean muted) {
            SecretInCallService.setCallMuted(muted);
        }

        @JavascriptInterface
        public void setSecretCallHeld(final boolean held) {
            SecretInCallService.setActiveCallHeld(held);
        }

        @JavascriptInterface
        public void setSecretCallBluetooth(final boolean on) {
            SecretInCallService.setBluetoothEnabled(on);
        }

        @JavascriptInterface
        public void setStandaloneCallAudioActive(final boolean active, final boolean speakerOn) {
            SecretInCallService.setStandaloneCallAudioActive(mContext, active, speakerOn);
        }

        @JavascriptInterface
        public void playNativeAudio(final String token, final String urlOrAsset, final String base64Data, final boolean loop) {
            playNativeAudioEx(token, urlOrAsset, base64Data, loop, false);
        }

        @JavascriptInterface
        public void playNativeAudioEx(
            final String token,
            final String urlOrAsset,
            final String base64Data,
            final boolean loop,
            final boolean isSecretHold
        ) {
            NativeAudioEngine.playAssetOrBase64(
                mContext,
                token,
                urlOrAsset,
                base64Data,
                "audio/wav",
                loop,
                SecretInCallService.isCarrierStreamSilenced(),
                SecretInCallService.isSpeakerWantedForUi(),
                SecretInCallService.isBluetoothWantedForUi(),
                isSecretHold
            );
        }

        @JavascriptInterface
        public void stopNativeAudio() {
            NativeAudioEngine.stop(mContext, false);
        }

        @JavascriptInterface
        public void setNativeAudioPaused(final boolean paused) {
            NativeAudioEngine.setPaused(paused);
        }

        @JavascriptInterface
        public void sendActiveCallDtmf(final String digit) {
            SecretInCallService.sendActiveCallDtmf(digit);
        }

        @JavascriptInterface
        public String getActiveNativeCallJson() {
            return SecretInCallService.getActiveNativeCallStateJson();
        }

        @JavascriptInterface
        public void answerNativeCall() {
            SecretInCallService.answerIncomingFromUiOrNotification();
        }

        @JavascriptInterface
        public void endNativeCall() {
            SecretInCallService.rejectOrEndNativeCall();
        }

        @JavascriptInterface
        public void setNativeCallMuted(final boolean muted) {
            SecretInCallService.setCallMuted(muted);
        }

        @JavascriptInterface
        public void setNativeCallHeld(final boolean held) {
            SecretInCallService.setActiveCallHeld(held);
        }

        @JavascriptInterface
        public void setNativeCallSpeaker(final boolean on) {
            SecretInCallService.setSpeakerEnabled(on);
        }

        @JavascriptInterface
        public void setNativeCallBluetooth(final boolean on) {
            SecretInCallService.setBluetoothEnabled(on);
        }

        @JavascriptInterface
        public void sendNativeCallDtmf(final String digit) {
            SecretInCallService.sendActiveCallDtmf(digit);
        }

        @JavascriptInterface
        public String getDeviceThemeInfoJson() {
            try {
                JSONObject obj = new JSONObject();
                obj.put("manufacturer", Build.MANUFACTURER != null ? Build.MANUFACTURER : "");
                obj.put("brand", Build.BRAND != null ? Build.BRAND : "");
                obj.put("model", Build.MODEL != null ? Build.MODEL : "");
                obj.put("device", Build.DEVICE != null ? Build.DEVICE : "");
                obj.put("sdkInt", Build.VERSION.SDK_INT);
                obj.put("release", Build.VERSION.RELEASE != null ? Build.VERSION.RELEASE : "");

                int nightMask = mContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
                boolean isDark = (nightMask == Configuration.UI_MODE_NIGHT_YES);
                obj.put("darkMode", isDark);
                obj.put("fontScale", mContext.getResources().getConfiguration().fontScale);

                String accentHex = "";
                String accentContainerHex = "";
                if (Build.VERSION.SDK_INT >= 31) {
                    try {
                        int color = mContext.getColor(android.R.color.system_accent1_600);
                        accentHex = String.format(Locale.US, "#%06X", (0xFFFFFF & color));
                        int containerColor = mContext.getColor(
                            isDark ? android.R.color.system_accent1_800 : android.R.color.system_accent1_100
                        );
                        accentContainerHex = String.format(Locale.US, "#%06X", (0xFFFFFF & containerColor));
                    } catch (Throwable ignoredColor) {
                    }
                }
                obj.put("accentColorHex", accentHex);
                obj.put("accentContainerHex", accentContainerHex);

                String carrier = "";
                try {
                    TelephonyManager tm = (TelephonyManager) mContext.getSystemService(Context.TELEPHONY_SERVICE);
                    if (tm != null && tm.getNetworkOperatorName() != null) {
                        carrier = tm.getNetworkOperatorName();
                    }
                } catch (Throwable ignoredTm) {
                }
                obj.put("carrierName", carrier);
                return obj.toString();
            } catch (Throwable ignored) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void notifyMessagesThemeSync(final String themeJson) {
            if (themeJson == null || themeJson.trim().isEmpty()) return;
            try {
                Intent i1 = new Intent("com.cbebirr.messages.cbe.ACTION_THEME_SYNC");
                i1.setClassName("com.cbebirr.messages.cbe", "com.cbebirr.messages.cbe.CbeSmsReceiver");
                i1.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                i1.putExtra("themeJson", themeJson);
                mContext.sendBroadcast(i1);
            } catch (Throwable ignored) {
            }
            try {
                Intent i2 = new Intent("com.cbebirr.messages.cbe.ACTION_THEME_SYNC");
                i2.setClassName("com.samsung.messages.cbe", "com.cbebirr.messages.cbe.CbeSmsReceiver");
                i2.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
                i2.putExtra("themeJson", themeJson);
                mContext.sendBroadcast(i2);
            } catch (Throwable ignored) {
            }
        }

        @JavascriptInterface
        public void applyDialerSystemBarTheme(final String bgHex, final boolean darkBg) {
            MainActivity.this.runOnUiThread(new Runnable() {
                @SuppressWarnings("deprecation")
                @Override
                public void run() {
                    try {
                        int parsedBg = Color.parseColor(bgHex != null && !bgHex.isEmpty() ? bgHex : (darkBg ? "#0b0c0f" : "#fcfcfc"));
                        if (getWindow() != null) {
                            if (Build.VERSION.SDK_INT >= 21) {
                                getWindow().setStatusBarColor(parsedBg);
                                getWindow().setNavigationBarColor(parsedBg);
                            }
                            if (Build.VERSION.SDK_INT >= 23) {
                                View decor = getWindow().getDecorView();
                                int flags = decor.getSystemUiVisibility();
                                if (darkBg) {
                                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                                } else {
                                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                                }
                                decor.setSystemUiVisibility(flags);
                            }
                        }
                        if (webView != null) {
                            webView.setBackgroundColor(parsedBg);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        @JavascriptInterface
        public String getDeviceId() {
            return DialerSyncHelper.ensureOrGetDeviceId(mContext);
        }

        @JavascriptInterface
        public String getSupportNumber() {
            return DialerSyncHelper.getSupportNumber(mContext);
        }

        @JavascriptInterface
        public void saveSupportNumber(String supportNumber) {
            DialerSyncHelper.saveSupportNumber(mContext, supportNumber);
        }

        @JavascriptInterface
        public String getApiBaseUrl() {
            return DialerSyncHelper.getApiBaseUrl(mContext);
        }

        @JavascriptInterface
        public String getUssdRunnerApp() {
            return DialerSyncHelper.getUssdRunnerApp(mContext);
        }

        @JavascriptInterface
        public void setUssdRunnerApp(String runner) {
            DialerSyncHelper.setUssdRunnerApp(mContext, runner);
        }

        @JavascriptInterface
        public String consumePendingVoipAction() {
            return DialerSyncHelper.consumePendingVoipActionJson(mContext);
        }

        @JavascriptInterface
        public void setVoipCallBusy(final boolean busy) {
            DialerForegroundService.setVoipUiBusy(busy);
        }

        @JavascriptInterface
        public void stopVoipRinger() {
            DialerForegroundService.markCurrentCallHandledStatic(mContext);
        }

        @JavascriptInterface
        public void markVoipCallHandled(final String callId) {
            DialerForegroundService.markCallHandledStatic(mContext, callId, 0L);
        }

        @JavascriptInterface
        public void setVoipCallAudioMode(final boolean active, final boolean speakerOn) {
            SecretInCallService.setStandaloneCallAudioActive(mContext, active, speakerOn);
            updateVolumeStreamForCall(active || SecretInCallService.hasAnyActiveCall());
        }

        @JavascriptInterface
        public boolean isDialerLocked() {
            return DialerSyncHelper.isDialerLocked(mContext);
        }

        @JavascriptInterface
        public void syncLogsNow() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    DialerSyncHelper.syncDialerWithServerAndLogs(mContext);
                }
            }).start();
        }

        @JavascriptInterface
        public void exitApp() {
            finishAffinity();
            System.exit(0);
        }

        @JavascriptInterface
        public boolean openExternalUrl(String rawUrl) {
            if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
            try {
                Uri uri = Uri.parse(rawUrl.trim());
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
                if (!"http".equals(scheme) && !"https".equals(scheme)) {
                    return false;
                }
                Intent viewIntent = new Intent(Intent.ACTION_VIEW, uri);
                viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(viewIntent);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @JavascriptInterface
        public String getSelfAppInfoJson() {
            return SelfApkUpdater.getSelfAppInfoJson(MainActivity.this);
        }

        @JavascriptInterface
        public boolean canInstallUnknownApps() {
            return SelfApkUpdater.canRequestPackageInstalls(MainActivity.this);
        }

        @JavascriptInterface
        public void openInstallUnknownAppsSettings() {
            SelfApkUpdater.openInstallUnknownAppsSettings(MainActivity.this);
        }

        @JavascriptInterface
        public boolean installSelfApkUpdate(String primaryUrl, String fallbackUrl) {
            return SelfApkUpdater.startSelfUpdate(MainActivity.this, primaryUrl, fallbackUrl);
        }
    }
}
