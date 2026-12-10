package com.cbe.downloader;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static volatile MainActivity activeInstance = null;
    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = this;

        int bgColor = Color.parseColor("#070B14");
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(bgColor);
            getWindow().setNavigationBarColor(bgColor);
        }

        webView = new WebView(this);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        webView.setBackgroundColor(bgColor);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setTextZoom(100);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request != null ? request.getUrl() : null;
                if (url == null) return super.shouldInterceptRequest(view, request);
                String host = url.getHost();
                if ("appassets.androidplatform.net".equals(host) || "localhost".equals(host) || "127.0.0.1".equals(host)) {
                    String reqPath = url.getPath();
                    WebResourceResponse localResp = openLocalAssetResponse(reqPath != null ? reqPath : "/download");
                    if (localResp != null) return localResp;
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Cache-Control", "no-store");
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request != null ? request.getUrl() : null;
                if (url == null) return false;
                String host = url.getHost();
                if ("appassets.androidplatform.net".equals(host) || "localhost".equals(host) || "127.0.0.1".equals(host)) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }
        });

        AndroidDownloaderBridge bridge = new AndroidDownloaderBridge();
        webView.addJavascriptInterface(bridge, "AndroidSupport");
        webView.addJavascriptInterface(bridge, "Android");

        setContentView(webView);
        webView.loadUrl("https://appassets.androidplatform.net/download");
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeInstance = this;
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

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (activeInstance == this) {
            activeInstance = null;
        }
        super.onDestroy();
    }

    public static void dispatchApkInstallEvent(final JSONObject payload) {
        final MainActivity act = activeInstance;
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

    private WebResourceResponse openLocalAssetResponse(String rawPath) {
        String decoded = rawPath;
        try {
            decoded = URLDecoder.decode(rawPath, "UTF-8");
        } catch (Throwable ignored) {}
        String cleanPath = decoded.replaceFirst("^/+", "");
        if (cleanPath.isEmpty() || "index.html".equals(cleanPath) || "download".equals(cleanPath) || "download/".equals(cleanPath)) {
            cleanPath = "download.html";
        }

        List<String> candidates = new ArrayList<>();
        if (cleanPath.startsWith("_next/")) {
            candidates.add("web/next_bundle/" + cleanPath.substring("_next/".length()));
        }
        candidates.add("web/" + cleanPath);
        candidates.add("web/" + cleanPath + ".html");
        candidates.add("web/" + cleanPath.replaceFirst("/+$", "") + "/index.html");

        int lastSlash = cleanPath.lastIndexOf('/');
        String fileName = lastSlash >= 0 ? cleanPath.substring(lastSlash + 1) : cleanPath;
        if (!fileName.contains(".") || "download.html".equals(cleanPath)) {
            candidates.add("web/download.html");
            candidates.add("web/download/index.html");
        }

        for (String candidate : candidates) {
            try {
                InputStream stream = getAssets().open(candidate);
                Map<String, String> headers = new HashMap<>();
                headers.put("Cache-Control", "no-store, no-cache, must-revalidate");
                headers.put("Access-Control-Allow-Origin", "*");
                return new WebResourceResponse(guessMimeType(candidate), "UTF-8", 200, "OK", headers, stream);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private String guessMimeType(String path) {
        String lower = path.toLowerCase();
        if (lower.endsWith(".html") || lower.endsWith(".htm")) return "text/html";
        if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript";
        if (lower.endsWith(".css")) return "text/css";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        if (lower.endsWith(".json")) return "application/json";
        if (lower.endsWith(".txt")) return "text/plain";
        if (lower.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    public class AndroidDownloaderBridge {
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
        public boolean canInstallUnknownApps() {
            return ApkInstallerHelper.canRequestPackageInstalls(MainActivity.this);
        }

        @JavascriptInterface
        public void openInstallUnknownAppsSettings() {
            ApkInstallerHelper.openInstallUnknownAppsSettings(MainActivity.this);
        }

        @JavascriptInterface
        public String getInstalledAppsJson() {
            return ApkInstallerHelper.getInstalledAppsJson(MainActivity.this);
        }

        @JavascriptInterface
        public String getDownloadedApksJson() {
            return ApkInstallerHelper.getDownloadedApksJson(MainActivity.this);
        }

        @JavascriptInterface
        public String getApkInstallStateJson() {
            return ApkInstallerHelper.getAllInstallStatesJson();
        }

        @JavascriptInterface
        public boolean downloadApkToCache(String appKey, String apkUrl) {
            return ApkInstallerHelper.startDownloadOnly(MainActivity.this, appKey, apkUrl);
        }

        @JavascriptInterface
        public boolean installCachedApk(String appKey) {
            return ApkInstallerHelper.installDownloadedApk(MainActivity.this, appKey);
        }

        @JavascriptInterface
        public boolean installApkFromUrl(String appKey, String apkUrl) {
            return ApkInstallerHelper.startDownloadAndInstall(MainActivity.this, appKey, apkUrl);
        }

        @JavascriptInterface
        public boolean openInstalledApp(String appKey) {
            return ApkInstallerHelper.openInstalledApp(MainActivity.this, appKey);
        }

        @JavascriptInterface
        public String getSelfAppInfoJson() {
            return ApkInstallerHelper.getSelfAppInfoJson(MainActivity.this, "downloader");
        }

        @JavascriptInterface
        public boolean installSelfApkUpdate(String primaryUrl, String fallbackUrl) {
            return ApkInstallerHelper.startDownloadAndInstallWithFallback(
                MainActivity.this,
                "downloader",
                primaryUrl,
                fallbackUrl
            );
        }
    }
}
