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

    /**
     * "Mobile Ads (Aggressive)": in-app ad SDK networks, always blocked whatever the lists or
     * categories say (only an explicit user allow rule overrides). Suffix match covers subdomains.
     */
    static final String[] MOBILE_ADS = {
            // AdMob / Google Ads
            "googleads.g.doubleclick.net", "pubads.g.doubleclick.net", "pagead2.googlesyndication.com",
            "admob.com", "googleadservices.com", "app-measurement.com",
            // AppLovin
            "applovin.com", "applvn.com",
            // Unity Ads / ironSource
            "unityads.unity3d.com", "ironsrc.com", "supersonicads.com",
            // Vungle / Liftoff, Chartboost
            "vungle.com", "liftoff.io", "chartboost.com",
            // Pangle (ByteDance), Mintegral, InMobi
            "pangleglobal.com", "pangle.io", "byteoversea.com", "mintegral.com", "inmobi.com",
            // Smaato / Digital Turbine / AdColony
            "smaato.com", "digitalturbine.com", "adcolony.com",
            // Ogury, Fyber, Tapjoy, Moloco
            "ogury.com", "fyber.com", "tapjoy.com", "moloco.com"};
    private static final Set<String> MOBILE_ADS_SET = new HashSet<>(Arrays.asList(MOBILE_ADS));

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
        L.i("blocklist loaded: " + merged.length + " domains (" + extra.size() + " extra list(s) checked)");
    }

    /** Re-reads every list after a category was switched on or off; downloads it if needed. */
    static void setCategory(Context ctx, String key, boolean on) throws Exception {
        L.i("category " + key + " -> " + (on ? "on" : "off"));
        ctx.getSharedPreferences("vanta", 0).edit().putBoolean(key, on).apply();
        if (on && !new File(ctx.getFilesDir(), key + ".gz").exists())
            for (String[] c : CATEGORIES) if (c[0].equals(key)) download(ctx, BASE + c[2], key + ".gz", 50);
        synchronized (Blocklist.class) { reload(ctx); }
        Resolver.clearCache();
    }

    /** Downloads the newest Hagezi Pro++ list (and enabled categories) and merges them in. Returns the new size. */
    static int update(Context ctx) throws Exception {
        L.i("blocklist update: start");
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
        if (!url.startsWith("https://")) throw new Exception("refused non-HTTPS list URL");
        Diag.contact("Blocklists: cdn.jsdelivr.net");
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(false); // the CDN URL is final; never follow elsewhere
        File tmp = new File(ctx.getFilesDir(), file + ".tmp");
        int lines = 0;
        long bytes = 0;
        try {
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream();
                 GZIPOutputStream o = new GZIPOutputStream(new FileOutputStream(tmp), 65536)) {
                StringBuilder sb = new StringBuilder(256);
                byte[] buf = new byte[65536];
                boolean overlong = false;
                for (int n; (n = in.read(buf)) > 0; ) {
                    bytes += n;
                    if (bytes > MAX_LIST_BYTES) throw new Exception("list exceeds size limit");
                    for (int i = 0; i < n; i++) {
                        char ch = (char) (buf[i] & 0xff);
                        if (ch != '\n') {
                            if (sb.length() < MAX_LINE) sb.append(ch); else overlong = true;
                            continue;
                        }
                        if (!overlong && accept(sb, o)) lines++;
                        if (lines > MAX_RULES) throw new Exception("list exceeds rule limit");
                        sb.setLength(0);
                        overlong = false;
                    }
                }
                if (!overlong && accept(sb, o)) lines++;
            }
        } catch (Exception e) {
            tmp.delete();
            throw e;
        } finally {
            c.disconnect();
        }
        if (lines < minLines) { tmp.delete(); L.w("rejected " + file + ": only " + lines + " lines"); throw new Exception("download looks incomplete"); }
        // Hagezi publishes no signatures, so reject updates whose size jumps wildly from the last
        // accepted one: a truncated or tampered list can't silently replace a good one.
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        int prev = sp.getInt("lines_" + file, 0);
        if (prev > 0 && (lines < prev / 2 || lines > prev * 2)) {
            tmp.delete();
            L.w("rejected " + file + ": size " + prev + " -> " + lines);
            throw new Exception(String.format("list size changed %,d -> %,d; kept the old one", prev, lines));
        }
        if (!tmp.renameTo(new File(ctx.getFilesDir(), file))) throw new Exception("could not save list");
        L.i("downloaded " + file + ": " + lines + " domains parsed, swapped in");
        sp.edit().putInt("lines_" + file, lines).apply();
    }

    /** Core domains that a legitimate blocklist never contains (see accept()). */
    static final Set<String> CANARY = new HashSet<>(Arrays.asList(
            "google.com", "www.google.com", "gstatic.com", "googleapis.com", "android.com",
            "apple.com", "icloud.com", "microsoft.com", "windowsupdate.com", "cloudflare.com",
            "wikipedia.org", "github.com", "githubusercontent.com", "mozilla.org", "jsdelivr.net"));

    private static final long MAX_LIST_BYTES = 64L * 1024 * 1024;
    private static final int MAX_RULES = 3_000_000, MAX_LINE = 512;

    /** Normalises one list line; writes it if it is a valid multi-label hostname. */
    private static boolean accept(StringBuilder sb, java.io.OutputStream o) throws java.io.IOException {
        String line = sb.toString().trim().toLowerCase(java.util.Locale.ROOT);
        if (line.isEmpty() || line.charAt(0) == '#') return false;
        if (line.startsWith("*.")) line = line.substring(2);
        if (!validDomain(line)) return false;
        // Integrity canary: no genuine ad/tracker list blocks these. A list that does is broken or
        // tampered with, and is rejected as a whole (the previous good list stays active).
        if (CANARY.contains(line)) throw new java.io.IOException("list blocks core domain " + line + "; rejected");
        o.write((line + "\n").getBytes("US-ASCII"));
        return true;
    }

    /** RFC 1035-style hostname check; needs two or more labels so a list can't block a whole TLD. */
    static boolean validDomain(String d) {
        if (d.length() < 3 || d.length() > 253 || d.indexOf('.') < 0) return false;
        for (String label : d.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63) return false;
            if (label.charAt(0) == '-' || label.charAt(label.length() - 1) == '-') return false;
            for (int i = 0; i < label.length(); i++) {
                char ch = label.charAt(i);
                if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_')) return false;
            }
        }
        return true;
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

    /** Test hook: installs bundled block/allow lists from plain domain names (no Android assets). */
    static void setListsForTest(String[] block, String[] allow) {
        long[] b = new long[block.length], a = new long[allow.length];
        for (int i = 0; i < block.length; i++) b[i] = hash(block[i], 0);
        for (int i = 0; i < allow.length; i++) a[i] = hash(allow[i], 0);
        Arrays.sort(b); Arrays.sort(a);
        hashes = b; allowed = a;
    }

    // ---- user rules -------------------------------------------------------------------------

    static void loadRules(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        userAllow = validRules(sp, "allow");
        userBlock = validRules(sp, "block");
    }

    /** Stored rules, keeping only valid multi-label hostnames (so "com" can never allow all of .com). */
    private static Set<String> validRules(SharedPreferences sp, String key) {
        Set<String> out = new HashSet<>();
        try {
            for (String d : sp.getStringSet(key, new HashSet<>())) if (d != null && validDomain(d)) out.add(d);
        } catch (ClassCastException ignored) {
        }
        return out;
    }

    /** Cycles a domain: listed/blocked -> user-allowed; allowed -> user-blocked; user rule -> removed. */
    static String toggleRule(Context ctx, String domain, boolean currentlyBlocked) {
        domain = domain == null ? "" : domain.trim().toLowerCase(java.util.Locale.ROOT);
        if (!validDomain(domain)) return "No domain rule can be made for this entry";
        Set<String> allow = new HashSet<>(userAllow), block = new HashSet<>(userBlock);
        String result;
        L.i("user rule changed"); L.d("rule change for " + domain);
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
    static boolean isBlocked(String domain) { return why(domain) != null; }

    /** Why a domain is blocked ("mobile-ads", "user rule", "blocklist"), or null if it's allowed. */
    static String why(String domain) {
        Set<String> ua = userAllow, ub = userBlock;
        // First-party collection subdomains (smetrics.brand.com): a candidate that any allow rule
        // further down the suffix walk can still override.
        String blocked = Trackers.firstPartyLabel(domain) ? Trackers.FIRST_PARTY : null;
        for (int i = 0; i >= 0; i = next(domain, i)) {
            String suffix = i == 0 ? domain : domain.substring(i);
            if (ua.contains(suffix)) { L.d("allowed by user rule (" + suffix + "): " + domain); return null; }
            if (blocked == null && MOBILE_ADS_SET.contains(suffix)) blocked = "mobile-ads";
            if (blocked == null && ub.contains(suffix)) blocked = "user rule";
            if (blocked == null) blocked = Trackers.packReason(suffix); // fingerprinting/telemetry/cloaked packs
            long h = hash(domain, i);
            // The bundled allowlist (content domains apps need) only overrides the generic
            // blocklists. User block rules, the mobile-ads list and the tracker packs still win.
            if (Arrays.binarySearch(allowed, h) >= 0 && (blocked == null || "blocklist".equals(blocked))) return null;
            if (blocked == null && Arrays.binarySearch(hashes, h) >= 0) blocked = "blocklist";
        }
        return blocked;
    }

    private static int next(String d, int i) {
        int dot = d.indexOf('.', i);
        return dot < 0 ? -1 : dot + 1;
    }
}
