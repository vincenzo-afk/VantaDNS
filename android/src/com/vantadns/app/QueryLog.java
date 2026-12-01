package com.vantadns.app;

import java.util.ArrayList;
import java.util.List;

/** In-memory ring buffer of recent lookups for the live log. Never written to disk. */
final class QueryLog {
    static final class Entry {
        final String name;
        final boolean blocked;

        Entry(String name, boolean blocked) { this.name = name; this.blocked = blocked; }
    }

    private static final int MAX = 60;
    private static final Entry[] ring = new Entry[MAX];
    private static int next;
    static volatile long version;

    static synchronized void add(String name, boolean blocked) {
        Entry last = ring[(next + MAX - 1) % MAX];
        if (last != null && last.name.equals(name) && last.blocked == blocked) return; // collapse A/AAAA pairs
        ring[next] = new Entry(name, blocked);
        next = (next + 1) % MAX;
        version++;
    }

    /** Forgets every entry (called when protection stops). */
    static synchronized void clear() {
        java.util.Arrays.fill(ring, null);
        next = 0;
        version++;
    }

    /** Newest first. */
    static synchronized List<Entry> snapshot() {
        List<Entry> out = new ArrayList<>(MAX);
        for (int i = 1; i <= MAX; i++) {
            Entry e = ring[(next - i + MAX) % MAX];
            if (e != null) out.add(e);
        }
        return out;
    }
}
