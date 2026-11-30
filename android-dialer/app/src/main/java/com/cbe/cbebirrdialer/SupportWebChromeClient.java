package com.cbe.cbebirrdialer;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import java.util.ArrayList;
import java.util.List;

public class SupportWebChromeClient extends WebChromeClient {
    public static final int REQ_WEB_MEDIA_PERMS = 0x2b31;
    private static volatile PermissionRequest pendingPermissionRequest = null;

    public SupportWebChromeClient() {
        super();
    }

    private static boolean isTrustedOrigin(Uri origin) {
        if (origin == null) return true;
        String host = origin.getHost();
        if (host == null || host.isEmpty()) return true;
        return "appassets.androidplatform.net".equalsIgnoreCase(host)
            || "localhost".equalsIgnoreCase(host)
            || "127.0.0.1".equalsIgnoreCase(host)
            || host.endsWith(".vercel.app")
            || host.endsWith(".run.app");
    }

    private static void grantMatchingResources(Activity act, PermissionRequest request) {
        if (request == null) return;
        String[] reqRes = request.getResources();
        if (reqRes == null || reqRes.length == 0) {
            request.deny();
            return;
        }
        List<String> granted = new ArrayList<>();
        for (String r : reqRes) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)) {
                if (Build.VERSION.SDK_INT < 23 || act == null
                    || act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    granted.add(r);
                }
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                if (Build.VERSION.SDK_INT < 23 || act == null
                    || act.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    granted.add(r);
                }
            } else {
                granted.add(r);
            }
        }
        if (granted.isEmpty()) {
            request.deny();
        } else {
            request.grant(granted.toArray(new String[0]));
        }
    }

    @Override
    public void onPermissionRequest(final PermissionRequest request) {
        if (request == null) return;
        try {
            if (!isTrustedOrigin(request.getOrigin())) {
                request.deny();
                return;
            }
            final Activity act = MainActivity.currentInstance;
            if (act == null) {
                request.grant(request.getResources());
                return;
            }
            final List<String> missingPerms = new ArrayList<>();
            String[] resources = request.getResources();
            if (Build.VERSION.SDK_INT >= 23 && resources != null) {
                for (String r : resources) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)
                        && act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        && !missingPerms.contains(Manifest.permission.RECORD_AUDIO)) {
                        missingPerms.add(Manifest.permission.RECORD_AUDIO);
                    } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)
                        && act.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
                        && !missingPerms.contains(Manifest.permission.CAMERA)) {
                        missingPerms.add(Manifest.permission.CAMERA);
                    }
                }
            }
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (!missingPerms.isEmpty() && Build.VERSION.SDK_INT >= 23) {
                            if (pendingPermissionRequest != null && pendingPermissionRequest != request) {
                                try {
                                    pendingPermissionRequest.deny();
                                } catch (Throwable ignored) {}
                            }
                            pendingPermissionRequest = request;
                            act.requestPermissions(missingPerms.toArray(new String[0]), REQ_WEB_MEDIA_PERMS);
                        } else {
                            grantMatchingResources(act, request);
                        }
                    } catch (Throwable ignored) {
                        try {
                            request.deny();
                        } catch (Throwable ignored2) {}
                    }
                }
            });
        } catch (Throwable ignored) {
            try {
                request.deny();
            } catch (Throwable ignored2) {
            }
        }
    }

    public static void onHostRequestPermissionsResult(Activity act, int requestCode) {
        if (requestCode != REQ_WEB_MEDIA_PERMS) return;
        PermissionRequest req = pendingPermissionRequest;
        pendingPermissionRequest = null;
        if (req == null) return;
        try {
            grantMatchingResources(act, req);
        } catch (Throwable ignored) {
            try {
                req.deny();
            } catch (Throwable ignored2) {}
        }
    }

    public static void configureWebSettings(WebSettings settings) {
        if (settings != null) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
    }

    public static String mapWebAssetPath(String assetPath) {
        if (assetPath != null && assetPath.startsWith("web/_next/")) {
            return "web/next_bundle/" + assetPath.substring(10);
        }
        return assetPath;
    }
}
