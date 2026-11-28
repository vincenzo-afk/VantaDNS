package com.vantadns.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/** Restarts protection after reboot if the user left it on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        UpdateJob.schedule(ctx);
        DigestJob.schedule(ctx);
        boolean wanted = ctx.getSharedPreferences("vanta", 0).getBoolean("on", false);
        if (wanted && VpnService.prepare(ctx) == null)
            ctx.startService(new Intent(ctx, BlockerService.class));
    }
}
