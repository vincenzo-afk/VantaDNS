package com.vantadns.app;

import android.content.Intent;
import android.net.VpnService;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile: one-tap protection on/off from the notification shade. */
public class ToggleTile extends TileService {
    @Override
    public void onStartListening() { update(BlockerService.running); }

    /**
     * Toggles through ToggleActivity: a tile can't start services from the background on
     * Android 12+ (the old direct startService crashed the app).
     */
    @Override
    public void onClick() {
        Intent i = new Intent(this, ToggleActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, i,
                        android.app.PendingIntent.FLAG_IMMUTABLE));
            } else {
                startActivityAndCollapse(i);
            }
            update(!BlockerService.running);
        } catch (RuntimeException e) {
            L.w("tile toggle failed: " + e.getClass().getSimpleName());
        }
    }

    private void update(boolean on) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("VantaDNS");
        t.updateTile();
    }
}
