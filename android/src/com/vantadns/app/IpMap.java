package com.vantadns.app;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DNS-informed IP blocking (Ad-Strict). IPs learned from DNS answers inherit the block status of
 * the name for that answer's TTL. Shared IPs are never blocked: if any allowed name maps to the
 * same IP, it stays allowed. Retry-storm self-heal: 3 blocked attempts on one IP within 2 s means
 * something legitimate probably lives there, so it's allowed for the rest of the TTL.
 */
final class IpMap {
    private static final class Entry {
        final String name;
        final boolean blocked;
        final long expires;

        Entry(String name, boolean blocked, long expires) {
            this.name = name; this.blocked = blocked; this.expires = expires;
        }
    }

    private static final int MAX = 20_000;
    private static final Map<String, Entry> map = new ConcurrentHashMap<>();
    private static final Map<String, Long> healed = new ConcurrentHashMap<>();
    private static final Map<String, long[]> attempts = new ConcurrentHashMap<>();

    static void markAllowed(String ip, String name, long ttlSec) {
        put(ip, new Entry(name, false, System.currentTimeMillis() + ttlSec * 1000));
    }

    static void markBlocked(String ip, String name, long ttlSec) {
        Entry e = map.get(ip);
        if (e != null && !e.blocked && e.expires > System.currentTimeMillis()) {
            L.d("ip " + ip + " shared with allowed " + e.name + ", not blocking for " + name);
            return;
        }
        put(ip, new Entry(name, true, System.currentTimeMillis() + ttlSec * 1000));
    }

    private static void put(String ip, Entry e) {
        if (map.size() > MAX) { map.clear(); healed.clear(); attempts.clear(); }
        map.put(ip, e);
    }

    /** Blocked name for this IP, or null if the connection may go ahead. */
    static String check(String ip) {
        Entry e = map.get(ip);
        long now = System.currentTimeMillis();
        if (e == null || !e.blocked || e.expires < now) return null;
        Long h = healed.get(ip);
        if (h != null && h > now) return null;
        long[] a = attempts.computeIfAbsent(ip, k -> new long[2]);
        synchronized (a) {
            if (now - a[0] > 2000) { a[0] = now; a[1] = 0; }
            if (++a[1] >= 3) {
                healed.put(ip, e.expires);
                L.d("self-healed: " + ip + " (" + e.name + ") retried 3x in 2s, allowing");
                return null;
            }
        }
        return e.name;
    }

    static void clear() { map.clear(); healed.clear(); attempts.clear(); }
}
