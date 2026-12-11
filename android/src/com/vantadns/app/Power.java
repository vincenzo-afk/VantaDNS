package com.vantadns.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.PowerManager;

/**
 * Battery and heat awareness, event-driven only (no polling):
 * - eco mode (battery saver, low battery, phone getting hot, or chosen by the user) turns off
 *   decoys, prefetch, warm-up and parallel resolver requests;
 * - at critical temperature protection pauses itself and resumes once the phone has cooled.
 */
final class Power {
    interface Listener { void onPowerChanged(); }

    private static volatile int thermal; // PowerManager.THERMAL_STATUS_*
    private static volatile boolean powerSave, batteryLow, forcedEco;
    private static Listener listener;
    private static BroadcastReceiver receiver;
    private static PowerManager.OnThermalStatusChangedListener thermalListener;

    static boolean eco() { return forcedEco || powerSave || batteryLow || thermal >= PowerManager.THERMAL_STATUS_SEVERE; }

    static boolean critical() { return thermal >= PowerManager.THERMAL_STATUS_CRITICAL; }

    /** Hysteresis: only resume after cooling down to "moderate" or below. */
    static boolean cooled() { return thermal <= PowerManager.THERMAL_STATUS_MODERATE; }

    static String reason() {
        if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) return "phone is hot";
        if (powerSave) return "battery saver";
        if (batteryLow) return "battery low";
        if (forcedEco) return "eco mode";
        return null;
    }

    static void setForcedEco(boolean on) { forcedEco = on; }

    static synchronized void start(Context ctx, Listener l) {
        stop(ctx);
        listener = l;
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        powerSave = pm != null && pm.isPowerSaveMode();
        if (pm != null && Build.VERSION.SDK_INT >= 29) {
            thermal = pm.getCurrentThermalStatus();
            thermalListener = status -> { thermal = status; notifyListener(); };
            pm.addThermalStatusListener(ctx.getMainExecutor(), thermalListener);
        }
        Intent battery = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null) {
            int level = battery.getIntExtra("level", 100), scale = battery.getIntExtra("scale", 100);
            batteryLow = scale > 0 && level * 100 / scale <= 15;
        }
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                String a = i.getAction();
                if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(a)) powerSave = pm != null && pm.isPowerSaveMode();
                else if (Intent.ACTION_BATTERY_LOW.equals(a)) batteryLow = true;
                else if (Intent.ACTION_BATTERY_OKAY.equals(a)) batteryLow = false;
                notifyListener();
            }
        };
        IntentFilter f = new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_LOW);
        f.addAction(Intent.ACTION_BATTERY_OKAY);
        // System broadcasts only; NOT_EXPORTED so no other app can spoof a power state.
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else ctx.registerReceiver(receiver, f);
    }

    static synchronized void stop(Context ctx) {
        if (receiver != null) try { ctx.unregisterReceiver(receiver); } catch (Exception ignored) { }
        receiver = null;
        if (thermalListener != null && Build.VERSION.SDK_INT >= 29) {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) pm.removeThermalStatusListener(thermalListener);
        }
        thermalListener = null;
        listener = null;
    }

    private static void notifyListener() {
        L.i("power state: thermal=" + thermal + " powerSave=" + powerSave + " batteryLow=" + batteryLow
                + " forcedEco=" + forcedEco + " -> eco=" + eco() + " critical=" + critical());
        Listener l = listener;
        if (l != null) l.onPowerChanged();
    }
}
