package com.vantadns.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.service.quicksettings.TileService;
import android.widget.RemoteViews;

/** Home-screen widget: shows protection state and this week's count; tap toggles protection. */
public class VantaWidget extends AppWidgetProvider {
    private static final String ACTION_TOGGLE = "com.vantadns.app.TOGGLE";

    @Override
    public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) { refresh(ctx); }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        super.onReceive(ctx, intent);
        if (ACTION_TOGGLE.equals(intent.getAction())) toggle(ctx);
    }

    /** Shared by the widget; turning on needs one-time VPN consent from the app. */
    static void toggle(Context ctx) {
        boolean on = BlockerService.running;
        if (!on && VpnService.prepare(ctx) != null) {
            ctx.startActivity(new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        ctx.getSharedPreferences("vanta", 0).edit().putBoolean("on", !on).apply();
        Intent i = new Intent(ctx, BlockerService.class);
        if (on) i.setAction(BlockerService.ACTION_STOP);
        ctx.startService(i);
    }

    /** Redraws every widget instance and pokes the Quick Settings tile. */
    static void refresh(Context ctx) {
        try {
            TileService.requestListeningState(ctx, new ComponentName(ctx, ToggleTile.class));
        } catch (RuntimeException ignored) { }
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, VantaWidget.class));
        if (ids.length == 0) return;
        boolean on = BlockerService.running;
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);
        v.setTextViewText(R.id.w_state, on ? "Protected" : "Off");
        v.setTextColor(R.id.w_state, on ? 0xFF22C55E : 0xFF8B97AD);
        v.setTextViewText(R.id.w_count, String.format("%,d blocked this week", Stats.weekBlocked(ctx)));
        Intent toggle = new Intent(ctx, VantaWidget.class).setAction(ACTION_TOGGLE);
        v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getBroadcast(ctx, 0, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        mgr.updateAppWidget(ids, v);
    }
}
