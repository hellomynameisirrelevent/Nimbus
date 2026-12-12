package com.nimbus.dock;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** Puts the dock back after the phone restarts, if it was on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) return;
        if (!"1".equals(Prefs.get(c, "running", "0"))) return;
        if (!Settings.canDrawOverlays(c) || Prefs.key(c).isEmpty()) return;
        try {
            c.startForegroundService(new Intent(c, NimbusService.class));
        } catch (Exception ignored) {
            // Android may not allow it; opening the app starts it again
        }
    }
}
