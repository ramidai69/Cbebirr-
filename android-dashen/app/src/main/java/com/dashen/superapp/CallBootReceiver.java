package com.dashen.superapp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class CallBootReceiver extends BroadcastReceiver {
    public static final String ACTION_RESTART_CALL_SYNC = "com.dashen.superapp.RESTART_CALL_SYNC";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        CallBridgeHelper.startCallServiceIfReady(context.getApplicationContext());
    }
}
