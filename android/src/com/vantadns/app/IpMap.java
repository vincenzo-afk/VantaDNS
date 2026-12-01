package com.vantadns.app;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DNS-informed IP blocking (Ad-Strict).
 *
 * Each IP keeps two independent facts with their own expiry: "a blocked name resolved here"
 * and "an allowed name resolved here". Neither overwrites the other.
 *
 * Policy in {@link #check}:
 * - only blocked evidence      -> refuse the connection;
 * - blocked AND allowed (shared CDN/hosting IP) -> not decided at the IP layer; the caller relies
 *   on TLS SNI instead (see StrictProxy), so a shared IP is neither blanket-blocked nor
 *   blanket-allowed;
 * - nothing / expired          -> no IP-level verdict.
 *
 * There is deliberately no "allow after N retries" rule: retries are not evidence of legitimacy.
 * Memory is bounded with LRU eviction that prefers to keep blocked evidence; the map is never
 * wiped wholesale because of growth.
 */
final class IpMap {
    private static final class Entry {
        String blockedName;
        long blockedUntil;
        long allowedUntil;
    }

    static final int MAX = 20_000;

    private static final LinkedHashMap<String, Entry> map = new LinkedHashMap<>(1024, 0.75f, true);

    static synchronized void markAllowed(String ip, long ttlSec) {
        Entry e = entry(ip);
        e.allowedUntil = Math.max(e.allowedUntil, System.currentTimeMillis() + ttlSec * 1000);
    }

    static synchronized void markBlocked(String ip, String name, long ttlSec) {
        Entry e = entry(ip);
        long until = System.currentTimeMillis() + ttlSec * 1000;
        if (until >= e.blockedUntil) { e.blockedUntil = until; e.blockedName = name; }
    }

    /** Blocked name if this IP should be refused, else null (no IP-level block). */
    static synchronized String check(String ip) {
        Entry e = map.get(ip);
        if (e == null) return null;
        long now = System.currentTimeMillis();
        boolean blocked = e.blockedUntil > now, allowed = e.allowedUntil > now;
        if (!blocked && !allowed) { map.remove(ip); return null; }
        return blocked && !allowed ? e.blockedName : null;
    }

    /** True if both a blocked and an allowed name currently resolve to this IP. */
    static synchronized boolean isShared(String ip) {
        Entry e = map.get(ip);
        long now = System.currentTimeMillis();
        return e != null && e.blockedUntil > now && e.allowedUntil > now;
    }

    static synchronized void clear() { map.clear(); }

    static synchronized int size() { return map.size(); }

    private static Entry entry(String ip) {
        Entry e = map.get(ip);
        if (e == null) {
            if (map.size() >= MAX) evict();
            e = new Entry();
            map.put(ip, e);
        }
        return e;
    }

    /** Drops expired entries; if still full, drops the least-recently-used allowed-only entries. */
    private static void evict() {
        long now = System.currentTimeMillis();
        for (Iterator<Map.Entry<String, Entry>> it = map.entrySet().iterator(); it.hasNext(); ) {
            Entry e = it.next().getValue();
            if (e.blockedUntil <= now && e.allowedUntil <= now) it.remove();
        }
        int target = MAX - MAX / 10; // free 10% so eviction is not run on every insert
        for (Iterator<Map.Entry<String, Entry>> it = map.entrySet().iterator(); it.hasNext() && map.size() > target; ) {
            if (it.next().getValue().blockedUntil <= now) it.remove();
        }
        for (Iterator<Map.Entry<String, Entry>> it = map.entrySet().iterator(); it.hasNext() && map.size() > target; ) {
            it.next();
            it.remove(); // only blocked entries left: oldest first
        }
    }
}
