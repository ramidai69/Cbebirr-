package com.ramcontrol.owner;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

public class ApkInstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;

        String appKey = intent.getStringExtra(ApkInstallerHelper.EXTRA_APP_KEY);
        if (appKey == null || appKey.isEmpty()) return;

        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmIntent;
            if (Build.VERSION.SDK_INT >= 33) {
                confirmIntent = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
            } else {
                @SuppressWarnings("deprecation")
                Intent legacy = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                confirmIntent = legacy;
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ApkInstallerHelper.updateState(
                    appKey,
                    "awaiting_confirm",
                    100,
                    0L,
                    0L,
                    "Confirm Install / Update"
                );
                try {
                    context.startActivity(confirmIntent);
                } catch (Throwable t) {
                    ApkInstallerHelper.updateState(
                        appKey,
                        "error",
                        0,
                        0L,
                        0L,
                        "Unable to open installer prompt: " + t.getMessage()
                    );
                }
            }
            return;
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            ApkInstallerHelper.clearCachedApk(context, appKey);
            ApkInstallerHelper.updateState(
                appKey,
                "installed",
                100,
                0L,
                0L,
                "Installed successfully"
            );
            return;
        }

        String errorLabel;
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            errorLabel = "Installation cancelled";
        } else if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            errorLabel = "App conflict — uninstall previous build first if signing key differs";
        } else if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            errorLabel = "Incompatible APK for this device";
        } else if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
            errorLabel = "Not enough storage space";
        } else if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) {
            errorLabel = "Blocked by Play Protect or system policy";
        } else if (msg != null && !msg.trim().isEmpty()) {
            errorLabel = msg.trim();
        } else {
            errorLabel = "Install failed (code " + status + ")";
        }

        ApkInstallerHelper.updateState(appKey, "error", 0, 0L, 0L, errorLabel);
    }
}
