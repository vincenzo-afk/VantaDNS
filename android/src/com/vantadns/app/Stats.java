package com.vantadns.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Weekly/monthly block counters and per-company tallies. Counts only, never domains or times,
 * flushed to prefs every ~30 s so they survive restarts.
 */
final class Stats {
    /** Rough average size of an ad/tracker request we skipped (scripts, pixels, creatives). */
    static final long AVG_BLOCKED_BYTES = 25 * 1024;

    /** Tracker company by domain suffix. Small on purpose: covers the companies people know. */
    private static final String[][] COMPANIES = {
            {"Google", "doubleclick.net", "googlesyndication.com", "google-analytics.com", "googleadservices.com",
                    "googletagmanager.com", "googletagservices.com", "app-measurement.com", "admob.com",
                    "adservice.google.com", "pagead2.googlesyndication.com", "firebase-settings.crashlytics.com",
                    "crashlytics.com", "2mdn.net", "imasdk.googleapis.com"},
            {"Meta", "facebook.com", "facebook.net", "fbcdn.net", "fbsbx.com", "instagram.com", "whatsapp.net"},
            {"Amazon", "amazon-adsystem.com", "assoc-amazon.com", "aax.amazon-adsystem.com"},
            {"Microsoft", "clarity.ms", "ads.microsoft.com", "bat.bing.com", "vortex.data.microsoft.com",
                    "telemetry.microsoft.com", "app-center.ms"},
            {"ByteDance", "tiktok.com", "tiktokv.com", "byteoversea.com", "pangle.io", "pangleglobal.com",
                    "ibytedtos.com", "bytedance.com"},
            {"X / Twitter", "ads-twitter.com", "ads-api.twitter.com", "analytics.twitter.com"},
            {"Snap", "sc-analytics.appspot.com", "tr.snapchat.com", "app-analytics.snapchat.com"},
            {"Unity", "unityads.unity3d.com", "unity3d.com"},
            {"AppLovin", "applovin.com", "applvn.com"},
            {"ironSource", "ironsrc.com", "ironsrc.mobi", "supersonicads.com"},
            {"Criteo", "criteo.com", "criteo.net"},
            {"Taboola", "taboola.com"},
            {"Outbrain", "outbrain.com"},
            {"Adobe", "omtrdc.net", "demdex.net", "2o7.net", "everesttech.net"},
            {"Yandex", "mc.yandex.ru", "an.yandex.ru", "appmetrica.yandex.net"},
            {"AppsFlyer", "appsflyer.com", "appsflyersdk.com"},
            {"Adjust", "adjust.com", "adjust.io"},
            {"Branch", "branch.io", "app.link"},
            {"Xiaomi", "ad.xiaomi.com", "tracking.miui.com", "data.mistat.xiaomi.com", "sdkconfig.ad.xiaomi.com"},
            {"Samsung", "samsungads.com", "ads.samsung.com"},
            {"Huawei", "ads.huawei.com", "metrics.data.hicloud.com"},
            {"Vungle", "vungle.com"},
            {"InMobi", "inmobi.com"},
            {"Mintegral", "mintegral.com", "rayjump.com"},
    };
    private static final Map<String, String> BY_SUFFIX = new HashMap<>();
    static {
        for (String[] c : COMPANIES) for (int i = 1; i < c.length; i++) BY_SUFFIX.put(c[i], c[0]);
    }

    private static final AtomicLong pending = new AtomicLong();
    private static final Map<String, AtomicLong> pendingCompanies = new ConcurrentHashMap<>();

    static String companyOf(String domain) {
        for (int i = 0; i >= 0; ) {
            String c = BY_SUFFIX.get(i == 0 ? domain : domain.substring(i));
            if (c != null) return c;
            int dot = domain.indexOf('.', i);
            i = dot < 0 ? -1 : dot + 1;
        }
        String[] t = Trackers.info(domain); // fingerprinting/telemetry/cloaked-tracker owners
        return t != null ? t[1] : null;
    }

    static void recordBlocked(String domain) {
        pending.incrementAndGet();
        String c = companyOf(domain);
        if (c != null) pendingCompanies.computeIfAbsent(c, k -> new AtomicLong()).incrementAndGet();
    }

    private static String monthKey() { return new SimpleDateFormat("yyyyMM", Locale.US).format(new Date()); }

    /** Adds pending counts to the stored week/month totals. Cheap; safe to call often. */
    static synchronized void flush(Context ctx) {
        long n = pending.getAndSet(0);
        Map<String, Long> add = new HashMap<>();
        for (Map.Entry<String, AtomicLong> e : pendingCompanies.entrySet()) {
            long v = e.getValue().getAndSet(0);
            if (v > 0) add.put(e.getKey(), v);
        }
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        SharedPreferences.Editor ed = sp.edit();
        String month = monthKey();
        long mo = month.equals(sp.getString("mo_key", "")) ? sp.getLong("mo_blocked", 0) : 0;
        String day = dayKey();
        long today = day.equals(sp.getString("day_key", "")) ? sp.getLong("day_blocked", 0) : 0;
        ed.putString("day_key", day).putLong("day_blocked", today + n);
        if (sp.getLong("wk_start", 0) == 0) ed.putLong("wk_start", System.currentTimeMillis());
        if (n == 0 && add.isEmpty()) { ed.apply(); return; }
        Map<String, Long> co = parse(sp.getString("wk_companies", ""));
        for (Map.Entry<String, Long> e : add.entrySet()) co.merge(e.getKey(), e.getValue(), Long::sum);
        ed.putString("mo_key", month).putLong("mo_blocked", mo + n)
                .putLong("wk_blocked", sp.getLong("wk_blocked", 0) + n)
                .putString("wk_companies", format(co))
                .apply();
    }

    static long weekBlocked(Context ctx) {
        return ctx.getSharedPreferences("vanta", 0).getLong("wk_blocked", 0) + pending.get();
    }

    private static String dayKey() { return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()); }

    static long todayBlocked(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        long stored = dayKey().equals(sp.getString("day_key", "")) ? sp.getLong("day_blocked", 0) : 0;
        return stored + pending.get();
    }

    static String topCompany(Context ctx) {
        List<Map.Entry<String, Long>> co = weekCompanies(ctx);
        return co.isEmpty() ? null : co.get(0).getKey();
    }

    static long monthBlocked(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        long stored = monthKey().equals(sp.getString("mo_key", "")) ? sp.getLong("mo_blocked", 0) : 0;
        return stored + pending.get();
    }

    /** This week's companies, most-blocked first. */
    static List<Map.Entry<String, Long>> weekCompanies(Context ctx) {
        Map<String, Long> co = parse(ctx.getSharedPreferences("vanta", 0).getString("wk_companies", ""));
        for (Map.Entry<String, AtomicLong> e : pendingCompanies.entrySet())
            co.merge(e.getKey(), e.getValue().get(), Long::sum);
        List<Map.Entry<String, Long>> list = new ArrayList<>(co.entrySet());
        list.removeIf(e -> e.getValue() == 0);
        list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        return list;
    }

    static void resetWeek(Context ctx) {
        ctx.getSharedPreferences("vanta", 0).edit().putLong("wk_blocked", 0).putString("wk_companies", "")
                .putLong("wk_start", System.currentTimeMillis()).apply();
    }

    static String formatBytes(long b) {
        if (b >= 1L << 30) return String.format(Locale.US, "%.1f GB", b / (double) (1L << 30));
        if (b >= 1L << 20) return String.format(Locale.US, "%.0f MB", b / (double) (1L << 20));
        return String.format(Locale.US, "%d KB", b >> 10);
    }

    private static Map<String, Long> parse(String s) {
        Map<String, Long> m = new HashMap<>();
        for (String part : s.split(";")) {
            int eq = part.lastIndexOf('=');
            if (eq > 0) try { m.put(part.substring(0, eq), Long.parseLong(part.substring(eq + 1))); }
            catch (NumberFormatException ignored) { }
        }
        return m;
    }

    private static String format(Map<String, Long> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Long> e : m.entrySet()) sb.append(e.getKey()).append('=').append(e.getValue()).append(';');
        return sb.toString();
    }
}
