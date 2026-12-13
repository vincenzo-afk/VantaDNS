package com.vantadns.app;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Plain-Java security regression tests (no Android runtime needed). Run by CI:
 *   javac -cp android.jar:classes -d test-classes SecurityTests.java
 *   java  -cp android.jar:classes:test-classes com.vantadns.app.SecurityTests
 * Exits non-zero on the first failing check.
 */
public final class SecurityTests {
    private static int passed;

    public static void main(String[] args) {
        Trackers.maximum = false; // content-domain checks below assume the optional maximum pack is off
        dnsParser();
        dnsCacheAndTtl();
        sni();
        ipMap();
        validation();
        updater();
        contentNotBlocked();
        parallelLookups();
        trackerPacks();
        answerGuard();
        ech();
        auditFixes();
        fuzz();
        System.out.println("ALL SECURITY TESTS PASSED (" + passed + " checks)");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            System.err.println("FAIL: " + what);
            System.exit(1);
        }
        passed++;
    }

    // ---------------------------------------------------------------- DNS builders

    private static byte[] query(int id, String name, int qtype, byte[] additional, int arcount) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(id >> 8); b.write(id); b.write(0x01); b.write(0x00);
        b.write(0); b.write(1); b.write(0); b.write(0); b.write(0); b.write(0); b.write(0); b.write(arcount);
        writeName(b, name);
        b.write(qtype >> 8); b.write(qtype); b.write(0); b.write(1);
        if (additional != null) b.write(additional, 0, additional.length);
        return b.toByteArray();
    }

    private static void writeName(ByteArrayOutputStream b, String name) {
        for (String l : name.split("\\.")) {
            byte[] x = l.getBytes(StandardCharsets.US_ASCII);
            b.write(x.length);
            b.write(x, 0, x.length);
        }
        b.write(0);
    }

    /** Response to q with the given answer records appended (each already encoded). */
    private static byte[] response(byte[] q, int an, int ns, byte[]... rrs) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int qe = Dns.questionEnd(q);
        b.write(q, 0, qe);
        for (byte[] rr : rrs) b.write(rr, 0, rr.length);
        byte[] r = b.toByteArray();
        r[2] = (byte) 0x81; r[3] = (byte) 0x80;
        r[6] = (byte) (an >> 8); r[7] = (byte) an; r[8] = (byte) (ns >> 8); r[9] = (byte) ns;
        r[10] = 0; r[11] = 0;
        return r;
    }

    private static byte[] rr(int type, long ttl, byte[] rdata) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(0xc0); b.write(12);
        b.write(type >> 8); b.write(type); b.write(0); b.write(1);
        b.write((int) (ttl >> 24)); b.write((int) (ttl >> 16)); b.write((int) (ttl >> 8)); b.write((int) ttl);
        b.write(rdata.length >> 8); b.write(rdata.length);
        b.write(rdata, 0, rdata.length);
        return b.toByteArray();
    }

    // ---------------------------------------------------------------- tests

    private static void dnsParser() {
        byte[] q = query(0x1234, "Ads.Example.COM", 1, null, 0);
        check(Dns.isQuery(q), "plain query accepted");
        check("ads.example.com".equals(Dns.qname(q)), "qname lowercased with ASCII rules");

        byte[] two = q.clone(); two[5] = 2;
        check(!Dns.isQuery(two), "multi-question query rejected");
        byte[] resp = q.clone(); resp[2] |= (byte) 0x80;
        check(!Dns.isQuery(resp), "response packet is not treated as a query");
        byte[] op = q.clone(); op[2] = (byte) (op[2] | 0x10);
        check(!Dns.isQuery(op), "non-QUERY opcode rejected");

        // Compression pointer inside the question: never parsed/forwarded.
        byte[] ptr = {0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, (byte) 0xc0, 12, 0, 1, 0, 1};
        check(Dns.qname(ptr) == null && !Dns.isQuery(ptr), "pointer in question rejected");

        // Label containing a dot must not be read as two labels.
        byte[] dotted = {0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 7, 'a', 'd', 's', '.', 'c', 'o', 'm', 0, 0, 1, 0, 1};
        check(Dns.qname(dotted) == null, "label with embedded dot rejected");

        // Name longer than 255 octets.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) sb.append(i > 0 ? "." : "").append(new String(new char[60]).replace('\0', 'a'));
        check(Dns.qname(query(1, sb.toString(), 1, null, 0)) == null, "name over 255 octets rejected");

        // Self-referencing pointer in an answer name: no loop, no result.
        byte[] loop = response(q, 1, 0, new byte[]{(byte) 0xc0, 0x1d, 0, 5, 0, 1, 0, 0, 0, 60, 0, 2, (byte) 0xc0, 0x1d});
        check(Dns.cnameTargets(loop).isEmpty(), "pointer loop yields nothing");

        // CNAME whose name runs past RDLENGTH is ignored.
        byte[] cnameBad = response(q, 1, 0, rr(5, 60, new byte[]{3, 'x', 'y', 'z', (byte) 0xc0, 12, 9}));
        check(Dns.cnameTargets(cnameBad).isEmpty(), "CNAME not filling RDATA exactly is ignored");
        byte[] cnameOk = response(q, 1, 0, rr(5, 60, new byte[]{3, 't', 'r', 'k', (byte) 0xc0, 12}));
        check(Collections.singletonList("trk.ads.example.com").equals(Dns.cnameTargets(cnameOk)), "valid compressed CNAME decoded");

        // Response/query matching.
        byte[] a = response(q, 1, 0, rr(1, 60, new byte[]{1, 2, 3, 4}));
        check(Dns.answers(q, a), "matching response accepted");
        byte[] wrongId = a.clone(); wrongId[1] ^= 1;
        check(!Dns.answers(q, wrongId), "wrong transaction ID rejected");
        byte[] wrongQ = response(query(0x1234, "other.example.com", 1, null, 0), 0, 0);
        check(!Dns.answers(q, wrongQ), "different question rejected");
        check(Dns.addresses(a).size() == 1 && "1.2.3.4".equals(Dns.addresses(a).get(0)[0]), "A record extracted");

        // Synthesized replies keep ID/question and stay parseable.
        byte[] blocked = Dns.blockedReply(q);
        check(Dns.answers(q, blocked), "blocked reply answers the query");
        check("0.0.0.0".equals(Dns.addresses(blocked).get(0)[0]), "blocked reply is 0.0.0.0");
        check((Dns.formErr(q)[3] & 0x0f) == 1, "FORMERR rcode");
        check((Dns.nxdomain(q)[3] & 0x0f) == 3, "NXDOMAIN rcode");
    }

    private static void dnsCacheAndTtl() {
        byte[] plain = query(1, "example.com", 1, null, 0);
        byte[] optDo = {0, 0, 41, 0x10, 0, 0, 0, (byte) 0x80, 0, 0, 0}; // OPT with DO bit
        byte[] withDo = query(1, "example.com", 1, optDo, 1);
        check(!Dns.cacheKey(plain).equals(Dns.cacheKey(withDo)), "EDNS DO bit changes the cache key");
        byte[] cd = plain.clone(); cd[3] |= 0x10;
        check(!Dns.cacheKey(plain).equals(Dns.cacheKey(cd)), "CD flag changes the cache key");
        check(Dns.cacheKey(plain).equals(Dns.cacheKey(query(1, "EXAMPLE.com", 1, null, 0))), "case-insensitive cache key");

        check(Dns.minTtl(response(plain, 1, 0, rr(1, 0, new byte[]{1, 1, 1, 1}))) == 0, "TTL 0 preserved (not cached)");
        check(Dns.minTtl(response(plain, 1, 0, rr(1, 5, new byte[]{1, 1, 1, 1}))) == 5, "short TTL preserved");
        // Negative answer: SOA TTL 900, MINIMUM 120 -> 120.
        ByteArrayOutputStream soa = new ByteArrayOutputStream();
        soa.write(0); soa.write(0);                    // MNAME root, RNAME root
        for (long v : new long[]{1, 2, 3, 4, 120}) {
            soa.write((int) (v >> 24)); soa.write((int) (v >> 16)); soa.write((int) (v >> 8)); soa.write((int) v);
        }
        byte[] neg = response(plain, 0, 1, rr(6, 900, soa.toByteArray()));
        check(Dns.minTtl(neg) == 120, "negative TTL from SOA minimum");
        check(Dns.minTtl(response(plain, 0, 0)) == 0, "no answers and no SOA: not cached");

        // Cache hits carry the remaining TTL, never the original one; EDNS OPT is left alone.
        byte[] cached = response(plain, 2, 0, rr(1, 300, new byte[]{1, 1, 1, 1}), rr(1, 20, new byte[]{2, 2, 2, 2}));
        byte[] aged = Dns.aged(cached, 45);
        java.util.List<Object[]> ttls = Dns.addresses(aged);
        check((Long) ttls.get(0)[1] == 45 && (Long) ttls.get(1)[1] == 20, "cached TTLs capped at remaining time");
        check(Dns.minTtl(cached) == 20, "aging works on a copy (cache entry unchanged)");
        byte[] withOpt = Arrays.copyOf(cached, cached.length + 11);
        System.arraycopy(new byte[]{0, 0, 41, 0x10, 0, 0, 0, (byte) 0x80, 0, 0, 0}, 0, withOpt, cached.length, 11);
        withOpt[11] = 1; // ARCOUNT 1
        byte[] agedOpt = Dns.aged(withOpt, 5);
        check(agedOpt[agedOpt.length - 4] == (byte) 0x80, "EDNS OPT flags (DO bit) untouched by aging");
        check(Arrays.equals(Dns.aged(new byte[]{1, 2, 3}, 5), new byte[]{1, 2, 3}), "malformed reply returned unchanged");
    }

    private static byte[] clientHello(String sni) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(3); body.write(3);
        body.write(new byte[32], 0, 32);
        body.write(0);                                     // session id
        body.write(0); body.write(2); body.write(0x13); body.write(0x01);
        body.write(1); body.write(0);                      // compression
        ByteArrayOutputStream ext = new ByteArrayOutputStream();
        if (sni != null) {
            byte[] n = sni.getBytes(StandardCharsets.US_ASCII);
            int listLen = 3 + n.length;
            ext.write(0); ext.write(0);
            ext.write((listLen + 2) >> 8); ext.write(listLen + 2);
            ext.write(listLen >> 8); ext.write(listLen);
            ext.write(0); ext.write(n.length >> 8); ext.write(n.length);
            ext.write(n, 0, n.length);
        }
        byte[] e = ext.toByteArray();
        body.write(e.length >> 8); body.write(e.length);
        body.write(e, 0, e.length);
        byte[] bb = body.toByteArray();
        ByteArrayOutputStream hs = new ByteArrayOutputStream();
        hs.write(1); hs.write(bb.length >> 16); hs.write(bb.length >> 8); hs.write(bb.length);
        hs.write(bb, 0, bb.length);
        return hs.toByteArray();
    }

    private static byte[] records(byte[] handshake, int... splits) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int start = 0;
        int[] cuts = Arrays.copyOf(splits, splits.length + 1);
        cuts[splits.length] = handshake.length;
        for (int cut : cuts) {
            int len = cut - start;
            out.write(0x16); out.write(3); out.write(1); out.write(len >> 8); out.write(len);
            out.write(handshake, start, len);
            start = cut;
        }
        return out.toByteArray();
    }

    private static void sni() {
        byte[] one = records(clientHello("Ads.Example.com"));
        check("ads.example.com".equals(Sni.inspect(one, one.length)), "SNI extracted and lowercased");
        for (int n = 0; n < one.length; n++) {
            check(Sni.NEED_MORE.equals(Sni.inspect(one, n)), "partial ClientHello (" + n + " bytes) needs more, never allowed");
        }
        byte[] hs = clientHello("tracker.example.net");
        byte[] split = records(hs, 3, 40);
        check("tracker.example.net".equals(Sni.inspect(split, split.length)), "ClientHello split over 3 TLS records reassembled");
        byte[] noSni = records(clientHello(null));
        check(Sni.NO_SNI.equals(Sni.inspect(noSni, noSni.length)), "TLS without SNI reported (caller fails closed)");
        byte[] http = "GET / HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII);
        check(Sni.NOT_TLS.equals(Sni.inspect(http, http.length)), "non-TLS detected");
        byte[] bad = one.clone(); bad[5] = 2; // not a ClientHello
        check(Sni.NO_SNI.equals(Sni.inspect(bad, bad.length)), "non-ClientHello handshake rejected");
        check(!Sni.isName(Sni.NO_SNI) && !Sni.isName(Sni.NEED_MORE) && Sni.isName("a.b"), "status markers are not names");
    }

    private static void ipMap() {
        IpMap.clear();
        IpMap.markBlocked("10.0.0.1", "ads.example.com", 60);
        check("ads.example.com".equals(IpMap.check("10.0.0.1")), "blocked-only IP is refused");
        for (int i = 0; i < 50; i++) IpMap.check("10.0.0.1");
        check(IpMap.check("10.0.0.1") != null, "no allow-after-retries self-heal");
        IpMap.markAllowed("10.0.0.1", 60);
        check(IpMap.check("10.0.0.1") == null && IpMap.isShared("10.0.0.1"), "shared IP deferred to SNI, not overwritten");
        IpMap.markBlocked("10.0.0.2", "x.example", 60);
        for (int i = 0; i < IpMap.MAX + 5000; i++) IpMap.markAllowed("192.168." + (i >> 8 & 255) + "." + (i & 255) + "." + i, 60);
        check(IpMap.size() <= IpMap.MAX, "IP map stays bounded");
        check(IpMap.check("10.0.0.2") != null, "overflow evicts allowed entries first, keeps blocked evidence");
        IpMap.markBlocked("10.0.0.3", "old.example", 0);
        check(IpMap.check("10.0.0.3") == null, "expired evidence ignored");
        IpMap.clear();
        check(IpMap.size() == 0, "IP map cleared");
    }

    private static void validation() {
        check(!Blocklist.validDomain("com"), "single-label rule rejected");
        check(!Blocklist.validDomain("-bad.example"), "bad label rejected");
        check(Blocklist.validDomain("ads.example.com"), "normal domain accepted");
        check(Blocklist.CANARY.contains("google.com"), "canary set present");

        java.util.Set<String> cats = new java.util.HashSet<>(Arrays.asList("cat_social"));
        Map<String, Object> ok = new HashMap<>();
        ok.put("profile", 2); ok.put("decoys", true); ok.put("cat_social", false);
        ok.put("allow", Arrays.asList("Example.org")); ok.put("strictApps", Arrays.asList("com.example.app"));
        ok.put("wk_blocked", 5L); // ignored, not rejected
        Map<String, Object> v = BackupValidator.validate(ok, cats, 3);
        check(v.size() == 5 && ((java.util.Set<?>) v.get("allow")).contains("example.org"), "valid backup accepted");
        check(rejects(map("profile", -1), cats), "negative profile rejected");
        check(rejects(map("profile", 3), cats), "profile above range rejected");
        check(rejects(map("decoys", "true"), cats), "string for boolean rejected");
        check(rejects(map("allow", Arrays.asList("com")), cats), "allow rule 'com' rejected");
        check(rejects(map("block", Arrays.asList(5)), cats), "non-string rule rejected");
        check(rejects(map("bypassApps", Arrays.asList("not a package")), cats), "bad package name rejected");
        check(rejects(map("allow", "example.org"), cats), "non-list rules rejected");
    }

    private static Map<String, Object> map(String k, Object v) {
        Map<String, Object> m = new HashMap<>();
        m.put(k, v);
        return m;
    }

    private static boolean rejects(Map<String, Object> m, java.util.Set<String> cats) {
        try {
            BackupValidator.validate(m, cats, 3);
            return false;
        } catch (IllegalArgumentException e) {
            return true;
        }
    }

    private static void updater() {
        check(AppUpdater.trustedHost("api.github.com") && AppUpdater.trustedHost("release-assets.githubusercontent.com"),
                "GitHub hosts trusted");
        check(!AppUpdater.trustedHost("evil.example") && !AppUpdater.trustedHost("github.com.evil.example"),
                "other hosts refused");
        check(AppUpdater.compareVersions("3.1", "3.0") > 0 && AppUpdater.compareVersions("3.0", "3.0") == 0
                && AppUpdater.compareVersions("2.10", "2.9") > 0, "version comparison");
        check(AppUpdater.ASSET_PREFIX.startsWith("https://github.com/vincenzo-afk/VantaDNS/releases/download/"),
                "assets pinned to this repository");
    }

    /**
     * Over-blocking regression: domains that apps need to show posts, images and thumbnails must
     * never be blocked by the bundled lists (3.1 blocked yt3.ggpht.com and graph.instagram.com).
     * Mirrors Blocklist.why(): most-specific suffix first; an allowlist suffix wins when reached.
     */
    private static void contentNotBlocked() {
        java.util.Set<String> bl = new java.util.HashSet<>(), al = new java.util.HashSet<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.util.zip.GZIPInputStream(new java.io.FileInputStream("assets/blocklist.gz")), StandardCharsets.UTF_8))) {
            for (String l; (l = r.readLine()) != null; ) if (!l.isEmpty()) bl.add(l.trim());
            for (String l : java.nio.file.Files.readAllLines(java.nio.file.Paths.get("assets/allowlist.txt")))
                if (!l.isEmpty()) al.add(l.trim());
        } catch (java.io.IOException e) {
            check(false, "bundled lists readable (run build.sh first): " + e);
        }
        check(bl.size() > 100_000, "bundled blocklist present");
        String[] content = {"i.ytimg.com", "yt3.ggpht.com", "yt4.ggpht.com", "yt3.googleusercontent.com",
                "www.youtube.com", "m.youtube.com", "youtubei.googleapis.com", "s.youtube.com",
                "youtube-ui.l.google.com", "rr1---sn-ci5gup-qxae.googlevideo.com",
                "www.instagram.com", "i.instagram.com", "graph.instagram.com", "scontent.cdninstagram.com",
                "static.cdninstagram.com", "scontent-bom1-1.cdninstagram.com", "graph.facebook.com",
                "b-graph.facebook.com", "instagram.fbom1-1.fna.fbcdn.net", "pbs.twimg.com", "i.redd.it"};
        for (String d : content) check(bundledVerdict(d, bl, al) == null, "content domain not blocked: " + d);
        String[] ads = {"doubleclick.net", "googleads.g.doubleclick.net", "app-measurement.com",
                "x.sonar.faae1-1.fna.fbcdn.net"};
        for (String d : ads) check(bundledVerdict(d, bl, al) != null, "ad/tracker still blocked: " + d);
    }

    private static String bundledVerdict(String d, java.util.Set<String> bl, java.util.Set<String> al) {
        String[] p = d.split("\\.");
        String blocked = null;
        for (int i = 0; i < p.length - 1; i++) {
            String s = String.join(".", Arrays.copyOfRange(p, i, p.length));
            if (al.contains(s)) return null;
            if (blocked == null && bl.contains(s)) blocked = s;
        }
        return blocked;
    }

    /** 3.1 regression: the resolver pool ran only 4 lookups at once. It must run many in parallel. */
    private static void parallelLookups() {
        java.util.concurrent.ThreadPoolExecutor p = Resolver.newBounded(48, 512);
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(40);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        for (int i = 0; i < 40; i++) p.execute(() -> {
            started.countDown();
            try { release.await(); } catch (InterruptedException ignored) { }
        });
        boolean all;
        try { all = started.await(3, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { all = false; }
        release.countDown();
        p.shutdownNow();
        check(all, "40 slow lookups run concurrently (not 4 at a time)");
    }

    /** Fingerprinting / telemetry / cloaked-tracker packs, first-party labels, classification. */
    private static void trackerPacks() {
        Trackers.fingerprinting = true; Trackers.telemetry = true; Trackers.firstParty = true;
        check(Trackers.FINGERPRINTING.equals(Blocklist.why("api.fpjs.io")), "FingerprintJS blocked as fingerprinting");
        check(Trackers.SESSION_REPLAY.equals(Blocklist.why("script.hotjar.com")), "Hotjar blocked as session replay");
        check(Trackers.TELEMETRY.equals(Blocklist.why("api2.amplitude.com")), "Amplitude blocked as telemetry");
        check(Trackers.TELEMETRY.equals(Blocklist.why("tracking.miui.com")), "Xiaomi telemetry blocked");
        check(Trackers.CLOAKED.equals(Blocklist.why("brand.sc.omtrdc.net")), "Adobe CNAME target blocked");
        check(Trackers.FIRST_PARTY.equals(Blocklist.why("smetrics.examplebank.com")), "first-party collection subdomain");
        check(Blocklist.why("metrics.example.com") == null, "ambiguous 'metrics.' label not blocked on its own");
        check(Blocklist.why("smetrics.com") == null, "first-party label needs a real parent domain");
        Trackers.fingerprinting = false;
        check(Blocklist.why("api.fpjs.io") == null, "fingerprinting pack can be switched off");
        Trackers.fingerprinting = true;
        Trackers.telemetry = false;
        check(Blocklist.why("api2.amplitude.com") == null, "telemetry pack can be switched off");
        Trackers.telemetry = true;
        // Relationship intelligence / classification
        check("Fingerprinting · FingerprintJS".equals(Trackers.describe("api.fpjs.io", Trackers.FINGERPRINTING)),
                "fingerprinting classified with owner");
        check("Cloaked tracker · Adobe".equals(Trackers.describe("x.sc.omtrdc.net", Trackers.CLOAKED)),
                "cloaked tracker classified with owner");
        check("Adobe".equals(Stats.companyOf("x.2o7.net")), "insights attribute pack domains to their company");
        // Packs must be well-formed and never hit content or core domains.
        String[] never = {"graph.instagram.com", "graph.facebook.com", "i.ytimg.com", "yt3.ggpht.com",
                "www.youtube.com", "google.com", "apple.com", "github.com", "www.instagram.com", "scontent.cdninstagram.com"};
        for (String s : Trackers.allSuffixes()) check(Blocklist.validDomain(s), "pack entry is a valid domain: " + s);
        for (String d : never) check(Blocklist.why(d) == null, "packs never block " + d);
        for (String d : Blocklist.CANARY) check(Trackers.info(d) == null, "pack does not contain core domain " + d);
    }

    private static byte[] aReply(String name, int type, byte[] addr) {
        byte[] q = query(5, name, type, null, 0);
        return response(q, 1, 0, rr(type, 60, addr));
    }

    /** Malicious answer detection: DNS rebinding and abnormal CNAME chains. */
    private static void answerGuard() {
        AnswerGuard.enabled = true;
        check(AnswerGuard.REBINDING.equals(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 1, new byte[]{(byte) 192, (byte) 168, 1, 1}))),
                "public name -> 192.168.1.1 refused (rebinding)");
        check(AnswerGuard.REBINDING.equals(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 1, new byte[]{127, 0, 0, 1}))),
                "public name -> 127.0.0.1 refused");
        check(AnswerGuard.REBINDING.equals(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 1, new byte[]{10, 1, 2, 3}))),
                "public name -> 10.x refused");
        byte[] v6 = new byte[16]; v6[0] = (byte) 0xfd; v6[15] = 1;
        check(AnswerGuard.REBINDING.equals(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 28, v6))),
                "public name -> fd00:: (unique local) refused");
        byte[] mapped = new byte[16]; mapped[10] = (byte) 0xff; mapped[11] = (byte) 0xff; mapped[12] = (byte) 192; mapped[13] = (byte) 168; mapped[15] = 1;
        check(AnswerGuard.REBINDING.equals(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 28, mapped))),
                "IPv4-mapped private address refused");
        check(AnswerGuard.check("example.com", aReply("example.com", 1, new byte[]{93, (byte) 184, (byte) 216, 34})) == null,
                "public address accepted");
        check(AnswerGuard.check("blocked.example.com", aReply("blocked.example.com", 1, new byte[4])) == null,
                "0.0.0.0 from a filtering resolver is not an attack");
        check(AnswerGuard.check("printer.local", aReply("printer.local", 1, new byte[]{(byte) 192, (byte) 168, 1, 9})) == null,
                ".local names may use LAN addresses");
        check(AnswerGuard.check("10-0-0-1.nip.io", aReply("10-0-0-1.nip.io", 1, new byte[]{10, 0, 0, 1})) == null,
                "nip.io helper names allowed");
        check(AnswerGuard.check("x.home.arpa", aReply("x.home.arpa", 1, new byte[]{(byte) 192, (byte) 168, 0, 2})) == null,
                "home.arpa allowed");
        AnswerGuard.enabled = false;
        check(AnswerGuard.check("evil.example.com", aReply("evil.example.com", 1, new byte[]{(byte) 192, (byte) 168, 1, 1})) == null,
                "guard can be switched off");
        AnswerGuard.enabled = true;
    }

    /** Encrypted ClientHello detection in the TLS parser. */
    private static void ech() {
        byte[] plain = records(clientHello("www.example.com"));
        boolean[] e = new boolean[1];
        check("www.example.com".equals(Sni.inspect(plain, plain.length, e)) && !e[0], "no ECH in a normal ClientHello");
        // Same hello with an ECH extension (type 0xfe0d) appended after server_name.
        byte[] hs = clientHello("public.example-ech.com");
        int extLenPos = 4 + 2 + 32 + 1 + 2 + 2 + 1 + 1;
        int extLen = ((hs[extLenPos] & 0xff) << 8) | (hs[extLenPos + 1] & 0xff);
        byte[] echExt = {(byte) 0xfe, 0x0d, 0, 4, 0, 1, 2, 3};
        byte[] hs2 = Arrays.copyOf(hs, hs.length + echExt.length);
        System.arraycopy(echExt, 0, hs2, hs.length, echExt.length);
        int newExt = extLen + echExt.length, body = hs2.length - 4;
        hs2[extLenPos] = (byte) (newExt >> 8); hs2[extLenPos + 1] = (byte) newExt;
        hs2[1] = (byte) (body >> 16); hs2[2] = (byte) (body >> 8); hs2[3] = (byte) body;
        byte[] withEch = records(hs2);
        boolean[] e2 = new boolean[1];
        check("public.example-ech.com".equals(Sni.inspect(withEch, withEch.length, e2)) && e2[0],
                "ECH detected; outer public name returned for checking");
        check(Dns.qtype(query(1, "example.com", Dns.TYPE_HTTPS, null, 0)) == 65, "HTTPS record type read");
        byte[] nd = Dns.noData(query(1, "example.com", Dns.TYPE_HTTPS, null, 0));
        check((nd[3] & 0x0f) == 0 && Dns.addresses(nd).isEmpty(), "ECH hint withheld with an empty NOERROR answer");
    }

    /** Regression tests for the independent security audit's findings (v3.6). */
    private static void auditFixes() {
        // M4: the bundled allowlist only overrides generic blocklists, never packs / mobile ads.
        Blocklist.setListsForTest(new String[]{"ads.graph.facebook.com"}, new String[]{"graph.facebook.com", "fpjs.io"});
        check(Blocklist.why("ads.graph.facebook.com") == null, "bundled allow overrides a generic blocklist entry");
        check(Trackers.FINGERPRINTING.equals(Blocklist.why("api.fpjs.io")), "bundled allow does not cancel a tracker pack");
        check("mobile-ads".equals(Blocklist.why("ads.applovin.com")) || Blocklist.why("ads.applovin.com") != null,
                "mobile-ads still blocked");
        Blocklist.setListsForTest(new String[0], new String[0]);

        // L8: more private ranges for the rebinding guard
        check(AnswerGuard.isPrivate("100.64.1.2"), "carrier-grade NAT 100.64/10 is private");
        check(!AnswerGuard.isPrivate("100.128.0.1"), "100.128.x is public");
        check(AnswerGuard.isPrivate("0.1.2.3"), "0.x.x.x (not 0.0.0.0) treated as private");
        check(!AnswerGuard.isPrivate("0.0.0.0"), "0.0.0.0 (filtering-resolver block answer) allowed");
        check(AnswerGuard.isPrivate("64:ff9b::c0a8:101"), "NAT64-wrapped 192.168.1.1 refused");
        check(!AnswerGuard.isPrivate("64:ff9b::808:808"), "NAT64-wrapped public 8.8.8.8 allowed");
        check(AnswerGuard.isPrivate("::c0a8:101"), "IPv4-compatible private address refused");
        check(AnswerGuard.isLocalName("my-pc.tail1234.ts.net"), "Tailscale names may use 100.64 addresses");

        // M1: HTTP Host header extraction for plain-HTTP inspection in Ad-Strict
        byte[] http = "GET /ad.js HTTP/1.1\r\nUser-Agent: x\r\nHOST: Ads.Example.com:8080\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        check("ads.example.com".equals(Sni.httpHost(http, http.length)), "HTTP Host header parsed (case, port)");
        byte[] ipHost = "GET / HTTP/1.1\r\nHost: 1.2.3.4\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        check(Sni.httpHost(ipHost, ipHost.length) == null, "IP-literal Host left to the IP map");
        byte[] bad = "GET / HTTP/1.1\r\nHost: evil<x>.com\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        check(Sni.httpHost(bad, bad.length) == null, "malformed Host rejected");
        byte[] ssh = "SSH-2.0-OpenSSH\r\n".getBytes(StandardCharsets.US_ASCII);
        check(!Sni.looksLikeHttp(ssh, ssh.length) && Sni.httpHost(ssh, ssh.length) == null, "non-HTTP protocols ignored");
        check(Sni.looksLikeHttp("GE".getBytes(StandardCharsets.US_ASCII), 2), "partial request line still treated as HTTP");
        check(Sni.headersComplete(http, http.length) && !Sni.headersComplete(http, http.length - 2), "end of headers detected");

        // M2: QUIC handshakes recognised on any port; RTP/STUN media untouched
        check(StrictProxy.isQuicHandshake(new byte[]{(byte) 0xc3, 0, 0, 0, 1, 8}, 6), "QUIC v1 long header detected");
        check(StrictProxy.isQuicHandshake(new byte[]{(byte) 0xd0, 0x6b, 0x33, 0x43, (byte) 0xcf}, 5), "QUIC v2 detected");
        check(!StrictProxy.isQuicHandshake(new byte[]{(byte) 0x80, 0x60, 0, 1, 0, 0}, 6), "RTP (voice/video) not mistaken for QUIC");
        check(!StrictProxy.isQuicHandshake(new byte[]{0x00, 0x01, 0, 0, 0x21, 0x12}, 6), "STUN not mistaken for QUIC");

        // L2: oversized UDP answers are truncated (TC) to what the client accepts
        byte[] q = query(9, "big.example.com", 16, null, 0);
        byte[] huge = Arrays.copyOf(response(q, 0, 0), 700);
        byte[] fit = Dns.fitUdp(q, huge);
        check(fit.length <= 512 && (fit[2] & 0x02) != 0 && fit[0] == q[0] && fit[1] == q[1], "oversized answer truncated with TC");
        byte[] edns = query(9, "big.example.com", 16, new byte[]{0, 0, 41, 0x10, 0, 0, 0, 0, 0, 0, 0}, 1); // 4096 bytes
        check(Dns.udpLimit(edns) == 4096 && Dns.fitUdp(edns, huge) == huge, "EDNS buffer size respected");
        byte[] small = response(q, 0, 0);
        check(Dns.fitUdp(q, small) == small, "small answers untouched");

        // YouTube ad pack: ad measurement/SDK blocked; thumbnails, feed and video never.
        Blocklist.setListsForTest(new String[0], new String[]{"s.youtube.com", "video-stats.l.google.com", "ytimg.com", "ggpht.com"});
        Trackers.youtubeAds = true;
        check(Trackers.YOUTUBE_ADS.equals(Blocklist.why("s.youtube.com")), "s.youtube.com blocked despite bundled allow");
        check(Trackers.YOUTUBE_ADS.equals(Blocklist.why("video-stats.l.google.com")), "video-stats blocked");
        check(Trackers.YOUTUBE_ADS.equals(Blocklist.why("imasdk.googleapis.com")), "IMA video-ad SDK blocked");
        for (String d : new String[]{"i.ytimg.com", "yt3.ggpht.com", "www.youtube.com", "youtubei.googleapis.com",
                "rr1---sn-ci5gup-qxae.googlevideo.com", "m.youtube.com"})
            check(Blocklist.why(d) == null, "YouTube content not blocked: " + d);
        Trackers.youtubeAds = false;
        check(Blocklist.why("s.youtube.com") == null, "YouTube ad pack can be switched off");
        Trackers.youtubeAds = true;
        Blocklist.setListsForTest(new String[0], new String[0]);

        // Maximum blocking (3.1 style): Meta Audience Network + YouTube image CDN, switchable
        Trackers.maximum = true;
        for (String d : new String[]{"graph.facebook.com", "graph.instagram.com", "yt3.ggpht.com"})
            check(Trackers.MAXIMUM.equals(Blocklist.why(d)), "maximum blocking covers " + d);
        check(Blocklist.why("youtube-ui.l.google.com") == null && Blocklist.why("youtubei.googleapis.com") == null, "maximum never breaks the YouTube API");
        check(Blocklist.why("i.ytimg.com") == null && Blocklist.why("www.youtube.com") == null, "maximum keeps video pages working");
        Trackers.maximum = false;
        check(Blocklist.why("graph.facebook.com") == null, "maximum blocking can be switched off");

        // L5 / L6
        check(!BackupValidator.BOOL_KEYS.contains("vpn_disclosed"), "backups cannot skip the VPN disclosure");
        check(AppUpdater.RELEASE_CERT_SHA256.length() == 64, "release certificate pinned");
    }

    /** Malformed-input fuzzing: parsers must never throw, hang, or return garbage types. */
    private static void fuzz() {
        Random rnd = new Random(42);
        byte[] seedQ = query(7, "a.b.example.com", 28, null, 0);
        byte[] seedR = response(seedQ, 2, 0, rr(5, 60, new byte[]{1, 'x', (byte) 0xc0, 12}), rr(28, 60, new byte[16]));
        byte[] seedT = records(clientHello("fuzz.example.com"), 10);
        long t0 = System.nanoTime();
        for (int i = 0; i < 300_000; i++) {
            byte[] p;
            switch (i % 4) {
                case 0: p = new byte[rnd.nextInt(600)]; rnd.nextBytes(p); break;
                case 1: p = mutate(seedQ, rnd); break;
                case 2: p = mutate(seedR, rnd); break;
                default: p = mutate(seedT, rnd);
            }
            try {
                Dns.isQuery(p); Dns.qname(p); Dns.questionEnd(p); Dns.cacheKey(p);
                Dns.minTtl(p); Dns.cnameTargets(p); Dns.addresses(p); Dns.answers(seedQ, p);
                if (Dns.questionEnd(p) > 0) { Dns.blockedReply(p); Dns.nxdomain(p); Dns.formErr(p); }
                Dns.readName(p, rnd.nextInt(Math.max(1, p.length)));
                for (int n = 0; n <= p.length; n += 1 + rnd.nextInt(64)) Sni.inspect(p, n);
                Sni.inspect(p, p.length);
                Sni.httpHost(p, p.length); Sni.headersComplete(p, p.length); Dns.fitUdp(seedQ, p);
                StrictProxy.isQuicHandshake(p, p.length); Dns.aged(p, 30);
            } catch (Throwable t) {
                check(false, "parser threw " + t + " on fuzz case " + i);
            }
        }
        check(System.nanoTime() - t0 < 120_000_000_000L, "fuzzing finished in bounded time");
    }

    private static byte[] mutate(byte[] seed, Random rnd) {
        byte[] p = seed.clone();
        for (int k = 0, n = 1 + rnd.nextInt(6); k < n; k++) p[rnd.nextInt(p.length)] = (byte) rnd.nextInt(256);
        if (rnd.nextBoolean()) p = Arrays.copyOf(p, rnd.nextInt(p.length + 1));
        return p;
    }
}
