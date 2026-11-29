package com.ronremote.session_management;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.google.firebase.auth.FirebaseAuth;
import com.ronremote.security.CompatUtils;

/**
 * Automatically restarts HostKeepAliveService after device boot when Auto-Start Background
 * is enabled and the owner account is signed in.
 */
public class BootCompletedReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        boolean isBoot = Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);

        if (!isBoot) return;
        if (!SessionManager.getInstance().isAutoStartBackgroundEnabled()) return;
        if (FirebaseAuth.getInstance().getCurrentUser() == null) return;

        try {
            CompatUtils.startForegroundServiceCompat(context, HostKeepAliveService.createStartIntent(context));
        } catch (Exception ignored) {
        }
    }
}
