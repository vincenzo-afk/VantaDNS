package com.vantadns.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight DNS tunneling / exfiltration HEURISTIC. Data smuggled out through DNS looks like
 * long, random-looking subdomains, or a flood of unique subdomains under one domain. Each query
 * gets a score from those signals; CDNs that legitimately use hashed names are skipped.
 *
 * This is detection, not a guarantee: a tunnel that uses short or low-entropy labels, a slow
 * rate, or a trusted CDN suffix can stay below the thresholds. Blocking only happens when the
 * user enables it. All state is bounded and is wiped by {@link #reset()} when protection stops.
 */
final class TunnelDetector {
    static final class Alert {
        final long time;
        final String domain, reason, app;

        Alert(String domain, String reason, String app) {
            this.time = System.currentTimeMillis();
            this.domain = domain; this.reason = reason; this.app = app;
        }
    }

    static volatile boolean enabled = true, block;

    private static final String[] TRUSTED = {"googlevideo.com", "gvt1.com", "googleapis.com", "google.com",
            "gstatic.com", "akamaiedge.net", "akamai.net", "akadns.net", "edgekey.net", "edgesuite.net",
            "cloudfront.net", "amazonaws.com", "fastly.net", "cloudflare.net", "azureedge.net", "azure.com",
            "trafficmanager.net", "windows.net", "apple.com", "icloud.com", "fbcdn.net", "whatsapp.net",
            "spotify.com", "scdn.co", "microsoft.com", "office.com", "1e100.net", "cdn77.org", "llnwd.net",
            "e2ro.com", "mcafee.com", "sophosxl.net", "spamhaus.org", "spamcop.net", "in-addr.arpa", "ip6.arpa"};
    private static final int UNIQUE_PER_MINUTE = 40;
    private static final int MAX_TRACKED_BASES = 2_000, MAX_NOTIFIED = 500;

    private static final List<Alert> alerts = new ArrayList<>();
    private static final Set<String> notified = new HashSet<>();
    private static final Map<String, Set<Integer>> uniques = new HashMap<>();
    private static long window;

    /** Returns a human-readable reason if the query looks like tunneling, else null. */
    static String check(String name) {
        if (!enabled || name.startsWith("_")) return null;
        for (String t : TRUSTED) if (name.equals(t) || name.endsWith("." + t)) return null;
        String base = baseDomain(name);
        if (base.length() >= name.length()) return null;
        String sub = name.substring(0, name.length() - base.length() - 1);

        int score = 0;
        List<String> why = new ArrayList<>();
        int longest = 0;
        boolean hexBlob = false;
        for (String l : sub.split("[.]")) {
            longest = Math.max(longest, l.length());
            // Hex-encoded payloads only use 16 symbols, so their entropy looks low; catch them by shape.
            if (l.length() >= 40 && l.matches("[0-9a-f]+")) hexBlob = true;
        }
        if (longest >= 50) { score += 2; why.add("label of " + longest + " chars"); }
        if (hexBlob) { score += 1; why.add("hex-encoded data"); }
        if (sub.length() >= 90) { score += 2; why.add(sub.length() + "-char subdomain"); }
        String flat = sub.replace(".", "");
        if (flat.length() >= 24) {
            double h = entropy(flat);
            if (h >= 4.0) { score += 2; why.add(String.format("random-looking (%.1f bits/char)", h)); }
        }
        int unique = countUnique(base, sub);
        if (unique > UNIQUE_PER_MINUTE) { score += 3; why.add(unique + " unique subdomains/min"); }
        return score >= 3 ? String.join(", ", why) : null;
    }

    private static synchronized int countUnique(String base, String sub) {
        long minute = System.currentTimeMillis() / 60_000;
        if (minute != window) { uniques.clear(); window = minute; } // bounded memory: one minute of data
        if (!uniques.containsKey(base) && uniques.size() >= MAX_TRACKED_BASES) return 0; // cap per minute
        Set<Integer> s = uniques.computeIfAbsent(base, k -> new HashSet<>());
        if (s.size() <= UNIQUE_PER_MINUTE * 2) s.add(sub.hashCode());
        return s.size();
    }

    /** Records an alert; returns true the first time this domain is flagged (worth a notification). */
    static synchronized boolean record(String name, String reason, String app) {
        String base = baseDomain(name);
        alerts.add(0, new Alert(base, reason, app));
        L.w("leak alert: reason=" + reason); L.d("leak alert detail: " + base + " app=" + app);
        if (alerts.size() > 20) alerts.remove(alerts.size() - 1);
        if (notified.size() >= MAX_NOTIFIED) notified.clear(); // bounded; may re-notify, never grows
        return notified.add(base);
    }

    /** Forgets every alert and counter (called when protection stops). */
    static synchronized void reset() {
        alerts.clear();
        notified.clear();
        uniques.clear();
    }

    static synchronized List<Alert> alerts() { return new ArrayList<>(alerts); }

    /** example.com from a.b.example.com; keeps three labels for co.uk-style suffixes. */
    static String baseDomain(String name) {
        String[] p = name.split("[.]");
        if (p.length <= 2) return name;
        int keep = p[p.length - 1].length() == 2 && p[p.length - 2].length() <= 3 ? 3 : 2;
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, p.length - keep); i < p.length; i++) {
            if (sb.length() > 0) sb.append('.');
            sb.append(p[i]);
        }
        return sb.toString();
    }

    /** Shannon entropy in bits per character. */
    static double entropy(String s) {
        int[] counts = new int[128];
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 128) { counts[c]++; n++; }
        }
        double h = 0;
        for (int c : counts) if (c > 0) { double p = c / (double) n; h -= p * Math.log(p) / Math.log(2); }
        return h;
    }
}
