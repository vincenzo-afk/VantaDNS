package com.vantadns.app;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;
import android.os.Bundle;

/**
 * Invisible trampoline used by the Quick Settings tile and the home-screen widget.
 *
 * Android 12+ forbids starting a service from the background (the tile/widget used to call
 * startService directly and crashed with BackgroundServiceStartNotAllowedException), and
 * Android 10+ blocks activity starts from background broadcasts. A user tap that opens an
 * activity is a foreground action, so the service can be started or stopped from here.
 * No UI is shown; the activity finishes immediately.
 */
public class ToggleActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            // "On" means the user wants protection, even while it is paused (phone too hot) or
            // the tunnel is being rebuilt; reading only "running" made Off impossible then.
            boolean on = BlockerService.running || BlockerService.thermalPaused;
            boolean disclosed = getSharedPreferences("vanta", 0).getBoolean("vpn_disclosed", false);
            if (!on && (!disclosed || VpnService.prepare(this) != null)) {
                // First use: the VPN disclosure and Android's consent dialog live in the app.
                startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else {
                getSharedPreferences("vanta", 0).edit().putBoolean("on", !on).apply();
                Intent i = new Intent(this, BlockerService.class);
                if (on) i.setAction(BlockerService.ACTION_STOP);
                startService(i);
            }
        } catch (RuntimeException e) {
            L.w("toggle failed: " + e.getClass().getSimpleName());
        }
        finish();
        overridePendingTransition(0, 0);
    }
}
