package com.cbebirr.messages.cbe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

class SelfApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return

        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                SelfApkUpdater.emitState("awaiting_confirm", 100, 0L, 0L, "Confirm Update")
                try {
                    context.startActivity(confirmIntent)
                } catch (_: Throwable) {
                    SelfApkUpdater.emitState("error", 0, 0L, 0L, "Unable to open installer")
                }
            }
            return
        }

        if (status == PackageInstaller.STATUS_SUCCESS) {
            SelfApkUpdater.emitState("installed", 100, 0L, 0L, "Updated")
            return
        }

        val errorLabel = when {
            status == PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled"
            status == PackageInstaller.STATUS_FAILURE_CONFLICT -> "App conflict"
            status == PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough storage"
            !msg.isNullOrBlank() -> msg.trim()
            else -> "Install failed"
        }
        SelfApkUpdater.emitState("error", 0, 0L, 0L, errorLabel)
    }
}
