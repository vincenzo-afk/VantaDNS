package com.vantadns.app;

import android.content.Context;
import android.util.Log;
import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Logcat under tag "VantaDNS". Lifecycle events always log at INFO; per-query decisions log only
 * when enabled with `adb shell setprop log.tag.VantaDNS DEBUG`, so normal use writes nothing per
 * lookup. In that debug mode everything is also appended to
 * /sdcard/Android/data/com.vantadns.app/files/vanta.log, because some ROMs (e.g. vivo) drop
 * logcat output from background apps.
 */
final class L {
    static final String TAG = "VantaDNS";
    static volatile boolean verbose;
    private static volatile File file;
    private static final ExecutorService writer = Executors.newSingleThreadExecutor();

    static void refresh() { verbose = Log.isLoggable(TAG, Log.DEBUG); }

    static void init(Context ctx) {
        refresh();
        File dir = ctx.getExternalFilesDir(null);
        file = verbose && dir != null ? new File(dir, "vanta.log") : null;
    }

    static void i(String msg) { Log.i(TAG, msg); toFile("I", msg); }

    static void w(String msg) { Log.w(TAG, msg); toFile("W", msg); }

    static void d(String msg) { if (verbose) { Log.d(TAG, msg); toFile("D", msg); } }

    private static void toFile(String level, String msg) {
        File f = file;
        if (f == null) return;
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + " " + level + " " + msg + "\n";
        writer.execute(() -> {
            if (f.length() > 2_000_000) f.delete(); // keep the debug log small
            try (FileWriter w = new FileWriter(f, true)) { w.write(line); } catch (Exception ignored) { }
        });
    }
}
