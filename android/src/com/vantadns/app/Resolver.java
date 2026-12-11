package com.vantadns.app;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Encrypted resolver: races every upstream of the active profile and keeps the first good answer,
 * then caches it for its TTL so repeat lookups answer in under a millisecond.
 */
final class Resolver {
    static final String[] PROFILES = {"Fast", "Security", "Family"};
    static final String[] PROFILE_INFO = {
            "Cloudflare + Google, encrypted. Lowest latency.",
            "Cloudflare Security + Quad9, encrypted. Also blocks malware & phishing sites.",
            "Cloudflare Family + Quad9, encrypted. Malware, phishing & adult sites blocked."};

    static volatile int profile;
    static volatile boolean bypassGuard = true, prefetch = false, uncloak = true;
    /** Third-party reduction: only the profile's primary provider ever sees lookups (no fallback). */
    static volatile boolean singleUpstream;
    static volatile String lastUpstream = "-";
    static final AtomicLong cacheHits = new AtomicLong(), latencySum = new AtomicLong(), resolved = new AtomicLong();

    private static Upstream[][] upstreams;
    // Bounded but wide: up to 48 upstream exchanges run at once (a feed or video page fires dozens of
    // lookups together). core == max so threads are created immediately instead of only after the
    // queue fills (which limited 3.1 to 4 parallel lookups and made images time out); idle threads
    // die after 30 s. Excess work beyond the queue is dropped, never queued forever.
    private static final ExecutorService racers = newBounded(48, 512);

    /**
     * Background cache refreshes (stale-while-revalidate, prefetch) run on their OWN small pool:
     * a refresh waits for an upstream query that runs on `racers`, so running refreshes on
     * `racers` too could fill it and stall every live lookup for seconds.
     */
    private static final java.util.concurrent.ThreadPoolExecutor refreshers = newRefreshPool();

    private static java.util.concurrent.ThreadPoolExecutor newRefreshPool() {
        java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(
                4, 4, 30, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(64),
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    /** Refreshes one cache entry in the background; a refused refresh never leaves its key stuck. */
    private static void refreshAsync(String key, byte[] q) {
        try {
            refreshers.execute(() -> {
                try { fetch(key, q); } finally { refreshing.remove(key); }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            refreshing.remove(key);
        }
    }

    static java.util.concurrent.ThreadPoolExecutor newBounded(int threads, int queue) {
        java.util.concurrent.ThreadPoolExecutor p = new java.util.concurrent.ThreadPoolExecutor(
                threads, threads, 30, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(queue),
                new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    private static final int CACHE_MAX = 4000;
    // Short on purpose: a stale answer could outlive an upstream (Quad9/Cloudflare) threat verdict.
    private static final long STALE_MS = 5 * 60 * 1000L;
    private static final Set<String> refreshing = ConcurrentHashMap.newKeySet();
    private static final Map<String, long[]> expiry = new LinkedHashMap<>();
    private static final Map<String, byte[]> cache = new LinkedHashMap<String, byte[]>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) {
            if (size() <= CACHE_MAX) return false;
            expiry.remove(e.getKey());
            return true;
        }
    };

    /**
     * Keep more encrypted DoH connections alive per provider (Java's default is 5): a busy page
     * fires dozens of lookups at once, and every extra connection would otherwise need a fresh
     * TLS handshake. Android reads these once, when the first HTTP connection is made, so this
     * runs from the static initialiser of every entry point (activity, service, jobs).
     */
    static void configureHttp() {
        System.setProperty("http.keepAlive", "true");
        System.setProperty("http.maxConnections", "16");
    }

    static synchronized void init() throws Exception {
        if (upstreams != null) return;

        upstreams = new Upstream[][]{
                {new Upstream.Doh("Cloudflare", "https://1.1.1.1/dns-query"),
                 new Upstream.Doh("Google", "https://8.8.8.8/dns-query")},
                {new Upstream.Doh("Cloudflare Security", "https://1.1.1.2/dns-query"),
                 new Upstream.Dot("Quad9", "9.9.9.9", "dns.quad9.net")},
                {new Upstream.Doh("Cloudflare Family", "https://1.1.1.3/dns-query"),
                 new Upstream.Dot("Quad9", "9.9.9.9", "dns.quad9.net")}};
    }

    /** Lets the diagnostics re-record TLS details after they were wiped. */
    static void resetDiagnostics() {
        Upstream[][] ups = upstreams;
        if (ups == null) return;
        for (Upstream[] g : ups) for (Upstream u : g) if (u instanceof Upstream.Doh) ((Upstream.Doh) u).resetDiagnostics();
    }

    static void clearCache() {
        synchronized (cache) { cache.clear(); expiry.clear(); }
        refreshing.clear();
        L.i("cache flushed");
    }

    /**
     * Opens the TLS connection to the preferred upstream ahead of time so the first lookup is
     * fast. Sends one example.com query to that single provider only (disclosed in PRIVACY.md).
     */
    /**
     * The phone switched networks (Wi-Fi <-> mobile): encrypted connections opened on the old
     * network are dead. Drop them and open a fresh one right away (one example.com query, not in eco),
     * so the first lookups on the new network don't stall on a dead connection.
     */
    static void onNetworkChanged() {
        Upstream[][] ups = upstreams;
        if (ups == null) return;
        for (Upstream[] g : ups) for (Upstream u : g) if (u instanceof Upstream.Dot) ((Upstream.Dot) u).dropIdle();
        if (Power.eco()) return; // eco: skip the warm-up probe; the first real lookup opens it
        racers.execute(() -> {
            try {
                Upstream u = fastest(upstreams[profile])[0];
                u.query(probe());
            } catch (Exception ignored) { }
        });
    }

    static void warmUp() {
        if (Power.eco()) return;
        racers.execute(() -> {
            try {
                init();
                Upstream u = fastest(upstreams[profile])[0];
                long t0 = System.nanoTime();
                try { u.query(probe()); L.i("warm-up done: " + u.name + " " + (System.nanoTime() - t0) / 1_000_000 + " ms"); }
                catch (Exception e) { L.w("warm-up failed: " + u.name); }
            } catch (Exception ignored) { }
        });
    }

    /** Times every upstream (3 encrypted lookups each) and returns a printable report. */
    static String speedTest() {
        try { init(); } catch (Exception e) { return "Speed test failed: " + e.getMessage(); }
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (Upstream[] group : upstreams) for (Upstream u : group) {
            if (!seen.add(u.name)) continue;
            long best = Long.MAX_VALUE;
            for (int i = 0; i < 3; i++) {
                long t0 = System.nanoTime();
                try { u.query(probe()); best = Math.min(best, (System.nanoTime() - t0) / 1_000_000); }
                catch (Exception ignored) { }
            }
            sb.append(String.format("%-20s %s%n", u.name, best == Long.MAX_VALUE ? "unreachable" : best + " ms"));
        }
        return sb.append("The fastest resolver is asked first; the backup only if it is slow.").toString();
    }

    /** A random-ID query for example.com, used for warm-up and timing. */
    private static byte[] probe() {
        byte[] q = {0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 7, 'e', 'x', 'a', 'm', 'p', 'l', 'e', 3, 'c', 'o', 'm', 0, 0, 1, 0, 1};
        int id = Dns.randomId();
        q[0] = (byte) (id >> 8); q[1] = (byte) id;
        return q;
    }

    static byte[] resolve(byte[] q) {
        String key = Dns.cacheKey(q);
        byte[] stale = null;
        if (key != null) {
            synchronized (cache) {
                byte[] hit = cache.get(key);
                long[] exp = expiry.get(key); // {expires at, ttl in ms}
                long now = System.currentTimeMillis();
                if (hit != null && exp != null) {
                    if (exp[0] > now) {
                        cacheHits.incrementAndGet();
                        L.d("cache hit: " + key.length() + "B key, " + (exp[0] - now) / 1000 + "s left");
                        // Prefetch: refresh popular entries in the last quarter of their TTL.
                        if (prefetch && !Power.eco() && exp[0] - now < exp[1] / 4 && refreshing.add(key)) {
                            byte[] copy = q.clone();
                            refreshAsync(key, copy);
                        }
                        return withId(Dns.aged(hit, (exp[0] - now) / 1000), q); // remaining TTL
                    }
                    if (now - exp[0] < STALE_MS) stale = hit;
                }
            }
        }
        // Stale-while-revalidate (RFC 8767): an answer that expired moments ago is returned
        // instantly (with a short 30 s TTL) while a fresh copy is fetched in the background, so
        // the app never waits on the network for a name it looked up a minute ago.
        if (stale != null && key != null && refreshing.add(key)) {
            byte[] copy = q.clone();
            refreshAsync(key, copy);
            cacheHits.incrementAndGet();
            return withId(Dns.aged(stale, 30), q);
        }
        byte[] r = fetch(key, q);
        Decoys.onRealQuery();
        // Serve-stale: if every upstream failed, an old answer beats a broken page.
        if (r == null && stale != null) L.i("all upstreams failed: stale answer served");
        if (r == null && stale == null) L.w("all upstreams failed, nothing cached");
        // Served stale answers get a 30 s TTL (RFC 8767) so apps retry soon.
        return r != null ? r : stale != null ? withId(Dns.aged(stale, 30), q) : null;
    }

    private static byte[] withId(byte[] cached, byte[] q) {
        byte[] r = cached.clone();
        r[0] = q[0]; r[1] = q[1]; // match the caller's transaction ID
        return r;
    }

    private static byte[] fetch(String key, byte[] q) {
        long t0 = System.nanoTime();
        byte[] r = race(upstreams[profile], q);
        // Fail closed: no plaintext fallback. If encrypted upstreams fail, resolution fails.
        if (r == null) return null;
        latencySum.addAndGet((System.nanoTime() - t0) / 1_000_000);
        resolved.incrementAndGet();
        int rcode = r.length > 3 ? r[3] & 0x0f : 2;
        // Honour the record TTL exactly (capped at 1 h); TTL 0 means "do not cache".
        long ttlSec = Math.min(3600, Dns.minTtl(r));
        if (key != null && (rcode == 0 || rcode == 3) && ttlSec > 0) {
            long ttl = ttlSec * 1000;
            synchronized (cache) {
                cache.put(key, r.clone());
                expiry.put(key, new long[]{System.currentTimeMillis() + ttl, ttl});
            }
        }
        return r;
    }

    /** Fire-and-forget decoy through the fastest upstream; never cached, logged or counted. */
    static void sendDecoy(byte[] q) {
        Upstream[][] ups = upstreams;
        if (ups == null) return;
        Upstream u = fastest(ups[profile])[0];
        L.d("decoy sent via " + u.name);
        racers.execute(() -> { try { u.query(q); } catch (Exception ignored) { } });
    }

    /** Upstreams ordered by smoothed latency, fastest first. */
    private static Upstream[] fastest(Upstream[] ups) {
        Upstream[] o = ups.clone();
        java.util.Arrays.sort(o, (a, b) -> Long.compare(a.ewmaMs, b.ewmaMs));
        return o;
    }

    /**
     * Hedged request: ask the fastest upstream first and only bring in the next one if it fails or
     * hasn't answered within the hedge delay. Usually one request instead of two, which saves
     * radio time and battery while keeping latency close to a full race.
     */
    private static byte[] race(Upstream[] ups, byte[] q) {
        // One provider only: always the primary one (not "the fastest", which would rotate
        // lookups across providers over time). If it fails, resolution fails (fail closed).
        Upstream[] order = singleUpstream ? new Upstream[]{ups[0]} : fastest(ups);
        // Privacy: one provider per query. The next upstream is only asked if the first one fails
        // or is unusually slow: 3x its own average response time, between 0.8 s and 2 s. A slow
        // or stuck provider no longer costs a full 2 s on every lookup.
        long hedgeMs = Math.max(800, Math.min(2000, order[0].ewmaMs * 3));
        LinkedBlockingQueue<Object> done = new LinkedBlockingQueue<>();
        int started = 0, finished = 0;
        long deadline = System.currentTimeMillis() + 4000;
        try {
            launch(order[started++], q, done);
            while (finished < started) {
                long wait = started < order.length ? hedgeMs : deadline - System.currentTimeMillis();
                if (wait <= 0) return null;
                Object o = done.poll(wait, TimeUnit.MILLISECONDS);
                if (o instanceof byte[]) return (byte[]) o;
                if (o != null) finished++;
                if (started < order.length && (o == null || finished == started)) launch(order[started++], q, done);
                else if (o == null) return null;
            }
        } catch (InterruptedException ignored) {
        }
        return null;
    }

    private static void launch(Upstream u, byte[] q, LinkedBlockingQueue<Object> done) {
        racers.execute(() -> {
            long t0 = System.nanoTime();
            try {
                byte[] r = u.query(q);
                if (r.length >= 12 && r[0] == q[0] && r[1] == q[1]) {
                    long ms = (System.nanoTime() - t0) / 1_000_000;
                    u.ewmaMs = (u.ewmaMs * 7 + ms) / 8;
                    L.d("upstream " + u.name + " answered in " + ms + " ms (avg " + u.ewmaMs + ")");
                    lastUpstream = u.name;
                    done.add(r);
                    return;
                }
            } catch (Exception ignored) {
            }
            u.ewmaMs = Math.min(10_000, u.ewmaMs * 2 + 100); // penalise failures
            L.w("upstream " + u.name + " failed, avg now " + u.ewmaMs + " ms");
            done.add(Boolean.FALSE);
        });
    }
}
