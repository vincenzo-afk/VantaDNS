package com.vantadns.app;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Blocked domains stored as a sorted array of 64-bit hashes (~2-4 MB RAM), merged from the bundled
 * list and the latest downloaded one, plus the user's own allow/block rules.
 */
final class Blocklist {
    private static final String BASE = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/";
    private static final String ONLINE_FILE = "online-blocklist.gz";

    /** Optional categories: pref key / label / Hagezi list. Downloaded when first enabled. */
    static final String[][] CATEGORIES = {
            {"cat_social", "Block social media", "social-onlydomains.txt"},
            {"cat_gambling", "Block gambling sites", "gambling-onlydomains.txt"}};

    private static volatile long[] hashes = new long[0];
    private static volatile long[] allowed = new long[0];
    private static volatile Set<String> userAllow = new HashSet<>(), userBlock = new HashSet<>();

    static synchronized void load(Context ctx) throws Exception {
        loadRules(ctx);
        if (hashes.length > 0) return;
        reload(ctx);
        try { allowed = read(ctx.getAssets().open("allowlist.txt"), false); } catch (Exception ignored) { }
    }

    private static void reload(Context ctx) throws Exception {
        long[] merged = read(ctx.getAssets().open("blocklist.gz"), true);
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        java.util.List<String> extra = new java.util.ArrayList<>();
        extra.add(ONLINE_FILE);
        for (String[] c : CATEGORIES) if (sp.getBoolean(c[0], false)) extra.add(c[0] + ".gz");
        for (String name : extra) {
            File f = new File(ctx.getFilesDir(), name);
            if (!f.exists()) continue;
            try {
                long[] add = read(new FileInputStream(f), true);
                long[] m = Arrays.copyOf(merged, merged.length + add.length);
                System.arraycopy(add, 0, m, merged.length, add.length);
                Arrays.sort(m);
                merged = dedupe(m);
            } catch (Exception ignored) { }
        }
        hashes = merged;
    }

    /** Re-reads every list after a category was switched on or off; downloads it if needed. */
    static void setCategory(Context ctx, String key, boolean on) throws Exception {
        ctx.getSharedPreferences("vanta", 0).edit().putBoolean(key, on).apply();
        if (on && !new File(ctx.getFilesDir(), key + ".gz").exists())
            for (String[] c : CATEGORIES) if (c[0].equals(key)) download(ctx, BASE + c[2], key + ".gz", 50);
        synchronized (Blocklist.class) { reload(ctx); }
        Resolver.clearCache();
    }

    /** Downloads the newest Hagezi Pro++ list (and enabled categories) and merges them in. Returns the new size. */
    static int update(Context ctx) throws Exception {
        download(ctx, BASE + "pro.plus-onlydomains.txt", ONLINE_FILE, 10000);
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        for (String[] c : CATEGORIES)
            if (sp.getBoolean(c[0], false)) download(ctx, BASE + c[2], c[0] + ".gz", 50);
        synchronized (Blocklist.class) { reload(ctx); }
        sp.edit().putLong("updated", System.currentTimeMillis()).apply();
        return hashes.length;
    }

    /** Streams a domain list into a gzip file in app storage; keeps the old file on failure. */
    private static void download(Context ctx, String url, String file, int minLines) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        File tmp = new File(ctx.getFilesDir(), file + ".tmp");
        int lines = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()), 65536);
             GZIPOutputStream o = new GZIPOutputStream(new FileOutputStream(tmp), 65536)) {
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim().toLowerCase();
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                if (line.startsWith("*.")) line = line.substring(2);
                o.write((line + "\n").getBytes("UTF-8"));
                lines++;
            }
        }
        if (lines < minLines) { tmp.delete(); throw new Exception("download looks incomplete"); }
        // Hagezi publishes no signatures, so reject updates whose size jumps wildly from the last
        // accepted one: a truncated or tampered list can't silently replace a good one.
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        int prev = sp.getInt("lines_" + file, 0);
        if (prev > 0 && (lines < prev / 2 || lines > prev * 2)) {
            tmp.delete();
            throw new Exception(String.format("list size changed %,d -> %,d; kept the old one", prev, lines));
        }
        if (!tmp.renameTo(new File(ctx.getFilesDir(), file))) throw new Exception("could not save list");
        sp.edit().putInt("lines_" + file, lines).apply();
    }

    private static long[] read(InputStream src, boolean gz) throws Exception {
        long[] out = new long[300_000];
        int n = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                gz ? new GZIPInputStream(src, 65536) : src), 65536)) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) continue;
                if (n == out.length) out = Arrays.copyOf(out, n * 2);
                out[n++] = hash(line, 0);
            }
        }
        out = Arrays.copyOf(out, n);
        Arrays.sort(out);
        return out;
    }

    private static long[] dedupe(long[] sorted) {
        int n = 0;
        for (int i = 0; i < sorted.length; i++)
            if (i == 0 || sorted[i] != sorted[i - 1]) sorted[n++] = sorted[i];
        return Arrays.copyOf(sorted, n);
    }

    /** FNV-1a over s[from..]. */
    private static long hash(String s, int from) {
        long h = 0xcbf29ce484222325L;
        for (int i = from; i < s.length(); i++) { h ^= s.charAt(i); h *= 0x100000001b3L; }
        return h;
    }

    static int size() { return hashes.length; }

    // ---- user rules -------------------------------------------------------------------------

    static void loadRules(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        userAllow = new HashSet<>(sp.getStringSet("allow", new HashSet<>()));
        userBlock = new HashSet<>(sp.getStringSet("block", new HashSet<>()));
    }

    /** Cycles a domain: listed/blocked -> user-allowed; allowed -> user-blocked; user rule -> removed. */
    static String toggleRule(Context ctx, String domain, boolean currentlyBlocked) {
        Set<String> allow = new HashSet<>(userAllow), block = new HashSet<>(userBlock);
        String result;
        if (allow.remove(domain)) result = "Removed allow rule for " + domain;
        else if (block.remove(domain)) result = "Removed block rule for " + domain;
        else if (currentlyBlocked) { allow.add(domain); result = "Allowed " + domain; }
        else { block.add(domain); result = "Blocked " + domain; }
        ctx.getSharedPreferences("vanta", 0).edit().putStringSet("allow", allow).putStringSet("block", block).apply();
        userAllow = allow;
        userBlock = block;
        Resolver.clearCache();
        return result;
    }

    static void clearRules(Context ctx) {
        ctx.getSharedPreferences("vanta", 0).edit().remove("allow").remove("block").apply();
        userAllow = new HashSet<>();
        userBlock = new HashSet<>();
        Resolver.clearCache();
    }

    static boolean isUserAllowed(String domain) {
        Set<String> ua = userAllow;
        for (int i = 0; i >= 0; i = next(domain, i)) if (ua.contains(i == 0 ? domain : domain.substring(i))) return true;
        return false;
    }

    static int ruleCount() { return userAllow.size() + userBlock.size(); }

    /** Blocks the domain if it or any parent domain is listed, unless allowlisted. */
    static boolean isBlocked(String domain) {
        Set<String> ua = userAllow, ub = userBlock;
        boolean blocked = false;
        for (int i = 0; i >= 0; i = next(domain, i)) {
            String suffix = i == 0 ? domain : domain.substring(i);
            if (ua.contains(suffix)) return false;
            if (ub.contains(suffix)) blocked = true;
            long h = hash(domain, i);
            if (Arrays.binarySearch(allowed, h) >= 0) return false;
            if (!blocked && Arrays.binarySearch(hashes, h) >= 0) blocked = true;
        }
        return blocked;
    }

    private static int next(String d, int i) {
        int dot = d.indexOf('.', i);
        return dot < 0 ? -1 : dot + 1;
    }
}
