package com.nayem.dynamicnotch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** Restart the island after reboot / app update (if user enabled it). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            String a = intent.getAction();
            if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                    && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
            if (Ui.prefs(context).getBoolean("islandEnabled", true)
                    && Settings.canDrawOverlays(context)) {
                IslandOverlayService.start(context);
            }
        } catch (Exception ignored) {}
    }
}
