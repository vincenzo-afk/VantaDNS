package com.vantadns.app;

import android.content.Intent;
import android.net.VpnService;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one-tap protection on/off from the notification shade. */
public class ToggleTile extends TileService {
    @Override
    public void onStartListening() { update(BlockerService.running); }

    @Override
    public void onClick() {
        boolean on = BlockerService.running;
        if (!on && VpnService.prepare(this) != null) {
            // VPN consent has to be granted from the app once.
            startActivityAndCollapse(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        getSharedPreferences("vanta", 0).edit().putBoolean("on", !on).apply();
        Intent i = new Intent(this, BlockerService.class);
        if (on) i.setAction(BlockerService.ACTION_STOP);
        startService(i);
        update(!on);
    }

    private void update(boolean on) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("VantaDNS");
        t.updateTile();
    }
}
