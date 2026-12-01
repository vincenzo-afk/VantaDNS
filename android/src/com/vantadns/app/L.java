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
 * Logcat under tag "VantaDNS". Lifecycle events always log at INFO/WARN and must never contain
 * query names, client addresses or packet contents. Per-query detail goes through {@link #d}, which
 * is compiled in but only active on a debuggable build AND with
 * `adb shell setprop log.tag.VantaDNS DEBUG`; release builds never log or persist DNS history.
 * In that debug mode output is also appended to the app's private files dir (not external storage),
 * because some ROMs (e.g. vivo) drop logcat output from background apps.
 */
final class L {
    static final String TAG = "VantaDNS";
    static volatile boolean verbose;
    private static volatile File file;
    private static final ExecutorService writer = Executors.newSingleThreadExecutor();

    private static volatile boolean debuggable;

    static void refresh() { verbose = debuggable && Log.isLoggable(TAG, Log.DEBUG); }

    static void init(Context ctx) {
        debuggable = (ctx.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        refresh();
        // Remove any log left on external storage by older builds.
        File ext = ctx.getExternalFilesDir(null);
        if (ext != null) new File(ext, "vanta.log").delete();
        File priv = new File(ctx.getFilesDir(), "vanta.log");
        if (!verbose) priv.delete();
        file = verbose ? priv : null;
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
