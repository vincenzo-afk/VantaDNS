package com.vantadns.app;

import android.util.Log;

/**
 * Logcat under tag "VantaDNS". Lifecycle events always log at INFO; per-query decisions log only
 * when enabled with `adb shell setprop log.tag.VantaDNS DEBUG`, so normal use writes nothing per lookup.
 */
final class L {
    static final String TAG = "VantaDNS";
    static volatile boolean verbose;

    static void refresh() { verbose = Log.isLoggable(TAG, Log.DEBUG); }

    static void i(String msg) { Log.i(TAG, msg); }

    static void w(String msg) { Log.w(TAG, msg); }

    static void d(String msg) { if (verbose) Log.d(TAG, msg); }
}
