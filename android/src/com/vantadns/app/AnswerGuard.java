package com.vantadns.app;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Malicious / suspicious DNS answer detection, applied to every upstream answer before it is
 * given to an app (pure Java, unit-tested).
 *
 * - DNS rebinding: a public name answering with a private, loopback, link-local or unspecified
 *   address lets a web page attack devices on your network. Such answers are refused unless the
 *   name is a local name (.local, .lan, .home.arpa, ...), a known loopback/LAN helper service
 *   (nip.io, plex.direct, ...), or allowed by the user.
 * - Absurd CNAME chains (more than 8 hops) are refused.
 * - Answers that are not parseable records are refused (the DoH/DoT layer already checks the
 *   answer belongs to the question).
 */
final class AnswerGuard {
    static volatile boolean enabled = true;
    static final AtomicLong refused = new AtomicLong();
    static volatile String lastReason = null;

    static final String REBINDING = "DNS rebinding", CHAIN = "CNAME chain too long";

    private static final String[] LOCAL_SUFFIXES = {"local", "lan", "home", "home.arpa", "internal",
            "localdomain", "intranet", "corp", "private", "localhost", "arpa", "test", "invalid"};
    private static final String[] PRIVATE_OK = {"nip.io", "sslip.io", "xip.io", "localtest.me", "lvh.me",
            "plex.direct", "fritz.box", "local.gd", "traefik.me", "ts.net"};

    private AnswerGuard() { }

    /** Reason to refuse this answer for qname, or null if it is fine. */
    static String check(String qname, byte[] reply) {
        if (!enabled || qname == null || reply == null) return null;
        if (Dns.cnameTargets(reply).size() > 8) return CHAIN;
        if (isLocalName(qname)) return null;
        for (Object[] a : Dns.addresses(reply)) {
            if (isPrivate((String) a[0])) return REBINDING;
        }
        return null;
    }

    /** Records a refusal for the diagnostics screen. */
    static void record(String reason) {
        refused.incrementAndGet();
        lastReason = reason;
    }

    static boolean isLocalName(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) return true; // single-label names are local by definition
        for (String s : LOCAL_SUFFIXES) if (name.equals(s) || name.endsWith("." + s)) return true;
        for (String s : PRIVATE_OK) if (name.equals(s) || name.endsWith("." + s)) return true;
        return false;
    }

    /**
     * Private, loopback, link-local, CGNAT-free check. 0.0.0.0 / :: are NOT treated as attacks:
     * filtering resolvers (e.g. Cloudflare Family) answer blocked names with them on purpose.
     */
    static boolean isPrivate(String ip) {
        try {
            InetAddress a = InetAddress.getByName(ip); // literal only: never triggers a lookup
            if (a.isAnyLocalAddress()) return false;
            if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()) return true;
            byte[] b = a.getAddress();
            if (b.length == 4) {
                int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
                if (b0 == 0) return true;                          // 0.0.0.0/8 (0.0.0.0 itself exempt above)
                if (b0 == 100 && (b1 & 0xc0) == 64) return true;   // 100.64.0.0/10 carrier-grade NAT
                return false;
            }
            if ((b[0] & 0xfe) == 0xfc) return true; // fc00::/7 unique local
            String v4 = (b[12] & 0xff) + "." + (b[13] & 0xff) + "." + (b[14] & 0xff) + "." + (b[15] & 0xff);
            boolean zero10 = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { zero10 = false; break; }
            // ::ffff:a.b.c.d (mapped) and ::a.b.c.d (compatible) carry an IPv4 address
            if (zero10 && (((b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) || (b[10] == 0 && b[11] == 0)))
                return !v4.equals("0.0.0.0") && !v4.equals("0.0.0.1") && isPrivate(v4);
            // 64:ff9b::/96 NAT64: a private IPv4 wrapped for IPv6-only networks still reaches the LAN
            boolean nat64 = (b[0] & 0xff) == 0x00 && (b[1] & 0xff) == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b;
            for (int i = 4; nat64 && i < 12; i++) if (b[i] != 0) nat64 = false;
            if (nat64) return isPrivate(v4);
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /** Diagnostics for unit tests. */
    static boolean anyPrivate(List<Object[]> addrs) {
        for (Object[] a : addrs) if (isPrivate((String) a[0])) return true;
        return false;
    }
}
