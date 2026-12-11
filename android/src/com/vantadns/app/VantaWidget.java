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
        // Widgets drawn by older versions still send this broadcast. Starting services or
        // activities from it is not allowed on modern Android, so just redraw the widget: its
        // button then opens ToggleActivity, which can.
        if (ACTION_TOGGLE.equals(intent.getAction())) refresh(ctx);
    }

    /** Shared by the widget; turning on needs disclosure consent and one-time VPN consent from the app. */
    /** Redraws every widget instance and pokes the Quick Settings tile. */
    static void refresh(Context ctx) {
        try {
            TileService.requestListeningState(ctx, new ComponentName(ctx, ToggleTile.class));
        } catch (RuntimeException ignored) { }
        AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
        int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, VantaWidget.class));
        if (ids.length == 0) return;
        boolean on = BlockerService.running, hot = BlockerService.thermalPaused;
        String eco = Power.reason();
        RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget);
        String state = hot ? "●  PAUSED · PHONE HOT"
                : !on ? "●  OFF"
                : BlockerService.strictActive ? "●  PROTECTED · STRICT"
                : eco != null ? "●  PROTECTED · ECO"
                : "●  PROTECTED";
        v.setTextViewText(R.id.w_state, state);
        v.setTextColor(R.id.w_state, hot ? 0xFFD4D4D8 : on ? 0xFFFFFFFF : 0xFF8A8F98);
        long today = Stats.todayBlocked(ctx), week = Stats.weekBlocked(ctx);
        v.setTextViewText(R.id.w_count, String.format("%,d", today));
        String top = Stats.topCompany(ctx);
        v.setTextViewText(R.id.w_sub, (!on && !hot && week == 0)
                ? "Tap button to start blocking"
                : compact(week) + " this week" + (top != null ? " · top: " + top : ""));
        v.setTextViewText(R.id.w_toggle, hot ? "HOT" : on ? "ON" : "OFF");
        v.setTextColor(R.id.w_toggle, hot ? 0xFFD4D4D8 : on ? 0xFFFFFFFF : 0xFF8A8F98);
        v.setInt(R.id.w_toggle, "setBackgroundResource",
                hot ? R.drawable.widget_btn_paused : on ? R.drawable.widget_btn_on : R.drawable.widget_btn_off);
        // Toggle through an activity: a widget broadcast may not start services or activities
        // from the background on Android 10+/12+.
        Intent toggle = new Intent(ctx, ToggleActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        v.setOnClickPendingIntent(R.id.w_toggle, PendingIntent.getActivity(ctx, 0, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(ctx, 1,
                new Intent(ctx, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        mgr.updateAppWidget(ids, v);
    }

    /** 8100 -> "8.1k". */
    private static String compact(long n) {
        if (n >= 1_000_000) return String.format("%.1fM", n / 1e6);
        if (n >= 1_000) return String.format("%.1fk", n / 1e3);
        return Long.toString(n);
    }
}
