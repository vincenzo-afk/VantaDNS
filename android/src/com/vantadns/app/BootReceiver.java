package com.vantadns.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/**
 * Restarts protection after a reboot or an app update if the user left it on.
 * Exported (so the system can deliver boot broadcasts), but it only acts on these two actions,
 * which are protected broadcasts that ordinary apps cannot send; anything else is ignored.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        L.init(ctx);
        UpdateJob.schedule(ctx);
        DigestJob.schedule(ctx);
        boolean wanted = ctx.getSharedPreferences("vanta", 0).getBoolean("on", false);
        if (wanted && VpnService.prepare(ctx) == null)
            try {
                ctx.startService(new Intent(ctx, BlockerService.class));
            } catch (IllegalStateException e) {
                // Background start refused (Android 12+ outside the boot exemption): never crash.
                L.w("background start refused; open VantaDNS or enable Always-on VPN");
            }
        L.i("receiver " + intent.getAction() + ": protection wanted=" + wanted);
    }
}
