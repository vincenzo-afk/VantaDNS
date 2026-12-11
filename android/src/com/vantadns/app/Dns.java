package com.vantadns.app;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal, strictly bounds-checked DNS wire-format helpers (RFC 1035).
 *
 * Every read is checked against the message length; names are limited to 255 octets and 63-octet
 * labels; compression pointers must point backwards inside the message (no loops); resource-record
 * data is only parsed inside its declared RDLENGTH. Malformed input yields null / empty results,
 * never an exception to the caller. Host names are lower-cased with ASCII rules only, so results
 * do not depend on the device locale.
 */
final class Dns {
    private static final int MAX_NAME = 255;
    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();

    private Dns() { }

    /** Unpredictable 16-bit DNS transaction ID. */
    static int randomId() { return RNG.nextInt(65536); }

    static int u16(byte[] b, int i) { return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); }

    private static long u32(byte[] b, int i) {
        return ((long) (b[i] & 0xff) << 24) | ((b[i + 1] & 0xff) << 16) | ((b[i + 2] & 0xff) << 8) | (b[i + 3] & 0xff);
    }

    /** A standard query we are willing to handle: QR=0, OPCODE=0, exactly one question, no answers. */
    static boolean isQuery(byte[] q) {
        if (q == null || q.length < 12 || q.length > 65535) return false;
        if ((q[2] & 0x80) != 0) return false;            // QR must be 0
        if (((q[2] >> 3) & 0x0f) != 0) return false;     // OPCODE QUERY only
        if (u16(q, 4) != 1) return false;                // exactly one question
        if (u16(q, 6) != 0 || u16(q, 8) != 0) return false; // no answer/authority in a query
        return questionEnd(q) > 0;
    }

    // ---- names -------------------------------------------------------------------------------

    /** Decoded lowercase name at off (following backward pointers), or null if malformed. */
    static String readName(byte[] m, int off) {
        StringBuilder sb = new StringBuilder();
        int pos = off, floor = off, octets = 0;
        for (int guard = 0; guard < 256; guard++) {
            if (pos < 0 || pos >= m.length) return null;
            int len = m[pos] & 0xff;
            if (len == 0) {
                if (++octets > MAX_NAME) return null;
                return sb.toString();
            }
            int kind = len & 0xc0;
            if (kind == 0xc0) {
                if (pos + 1 >= m.length) return null;
                int target = ((len & 0x3f) << 8) | (m[pos + 1] & 0xff);
                if (target >= floor) return null; // must point strictly backwards: no loops
                floor = target;
                pos = target;
                continue;
            }
            if (kind != 0) return null;           // reserved label types
            if (pos + 1 + len > m.length) return null;
            octets += 1 + len;
            if (octets > MAX_NAME) return null;
            if (sb.length() > 0) sb.append('.');
            for (int k = 1; k <= len; k++) {
                int c = m[pos + k] & 0xff;
                if (c <= 0x20 || c >= 0x7f || c == '.') return null; // printable ASCII, no dots
                if (c >= 'A' && c <= 'Z') c += 32;
                sb.append((char) c);
            }
            pos += 1 + len;
        }
        return null;
    }

    /** Offset just past the (possibly compressed) name at off, or -1 if malformed. */
    static int skipName(byte[] m, int off) {
        int pos = off, octets = 0;
        while (pos < m.length) {
            int len = m[pos] & 0xff;
            if (len == 0) return pos + 1;
            if ((len & 0xc0) == 0xc0) return pos + 2 <= m.length ? pos + 2 : -1;
            if ((len & 0xc0) != 0) return -1;
            octets += 1 + len;
            if (octets > MAX_NAME) return -1;
            pos += 1 + len;
        }
        return -1;
    }

    /** Lowercase QNAME of the single question (uncompressed, validated), or null if malformed. */
    static String qname(byte[] q) {
        if (q == null || q.length < 12 || u16(q, 4) != 1) return null;
        if (questionEnd(q) < 0) return null;
        String n = readName(q, 12);
        return n == null || n.isEmpty() ? null : n;
    }

    /** Offset just past the first question (uncompressed QNAME + QTYPE + QCLASS), or -1. */
    static int questionEnd(byte[] q) {
        if (q == null || q.length < 12) return -1;
        int i = 12, octets = 0;
        while (true) {
            if (i >= q.length) return -1;
            int len = q[i] & 0xff;
            if (len == 0) break;
            if ((len & 0xc0) != 0) return -1; // questions are never compressed in practice
            octets += 1 + len;
            if (octets > MAX_NAME) return -1;
            i += 1 + len;
        }
        i += 5;
        return i <= q.length ? i : -1;
    }

    // ---- matching & caching ------------------------------------------------------------------

    /**
     * True if r is a well-formed response to q: same ID, QR set, same opcode, and an identical
     * question (name case-insensitive, QTYPE, QCLASS). Upstream answers failing this are dropped.
     */
    static boolean answers(byte[] q, byte[] r) {
        if (q == null || r == null || q.length < 12 || r.length < 12) return false;
        if (q[0] != r[0] || q[1] != r[1]) return false;
        if ((r[2] & 0x80) == 0) return false;
        if ((q[2] & 0x78) != (r[2] & 0x78)) return false;
        if (u16(r, 4) != 1) return false;
        int qe = questionEnd(q), re = questionEnd(r);
        if (qe < 0 || qe != re) return false;
        for (int i = 12; i < qe; i++) if (lower(q[i]) != lower(r[i])) return false;
        return true;
    }

    private static int lower(byte b) {
        int c = b & 0xff;
        return c >= 'A' && c <= 'Z' ? c + 32 : c;
    }

    /**
     * Cache key: case-folded question + the response-relevant header bits (RD, CD) + the raw
     * additional section (EDNS OPT: DO bit, client-subnet and other options). Two queries only
     * share a cached answer when everything that can change the answer is identical.
     */
    static String cacheKey(byte[] q) {
        int end = questionEnd(q);
        if (end < 0) return null;
        StringBuilder sb = new StringBuilder(end + 8 + (q.length - end));
        for (int i = 12; i < end; i++) sb.append((char) lower(q[i]));
        sb.append('|').append((char) (q[2] & 0x01)).append((char) (q[3] & 0x10)).append('|');
        for (int i = end; i < q.length; i++) sb.append((char) (q[i] & 0xff));
        return sb.toString();
    }

    // ---- reply parsing -----------------------------------------------------------------------

    /** One parsed resource record (offsets into the message). */
    private static final class Rr {
        int nameOff, type, rdOff, rdLen;
        long ttl;
    }

    /** Parses the answer (and optionally authority) records of a reply; empty if malformed. */
    private static List<Rr> records(byte[] r, boolean includeAuthority) {
        List<Rr> out = new ArrayList<>();
        if (r == null || r.length < 12 || u16(r, 4) != 1) return out;
        int an = u16(r, 6), ns = u16(r, 8);
        int i = skipName(r, 12);
        if (i < 0 || i + 4 > r.length) return out;
        i += 4;
        int total = an + (includeAuthority ? ns : 0);
        for (int k = 0; k < total; k++) {
            int nameOff = i;
            i = skipName(r, i);
            if (i < 0 || i + 10 > r.length) return new ArrayList<>();
            Rr rr = new Rr();
            rr.nameOff = nameOff;
            rr.type = u16(r, i);
            rr.ttl = u32(r, i + 4) & 0x7fffffffL; // RFC 2181: treat top bit as 0
            rr.rdLen = u16(r, i + 8);
            rr.rdOff = i + 10;
            if (rr.rdOff + rr.rdLen > r.length) return new ArrayList<>();
            i = rr.rdOff + rr.rdLen;
            if (k < an || rr.type == 6) out.add(rr);
        }
        return out;
    }

    /**
     * Cache lifetime for a reply in seconds: the smallest answer TTL; for negative replies
     * (no answers) the SOA-derived negative TTL (RFC 2308), else 0 (do not cache).
     */
    static long minTtl(byte[] r) {
        long min = Long.MAX_VALUE;
        int an = r != null && r.length >= 12 ? u16(r, 6) : 0;
        if (an > 0) {
            for (Rr rr : records(r, false)) min = Math.min(min, rr.ttl);
            return min == Long.MAX_VALUE ? 0 : min;
        }
        for (Rr rr : records(r, true)) {
            if (rr.type != 6) continue;
            int p = skipName(r, rr.rdOff);          // MNAME
            if (p < 0) continue;
            p = skipName(r, p);                     // RNAME
            if (p < 0 || p + 20 > rr.rdOff + rr.rdLen) continue;
            long minimum = u32(r, p + 16);
            min = Math.min(min, Math.min(rr.ttl, minimum));
        }
        return min == Long.MAX_VALUE ? 0 : min;
    }

    /**
     * CNAME targets in a reply's answer section, e.g. metrics.bank.com -> bank.sc.omtrdc.net.
     * Used to catch trackers cloaked behind first-party names.
     */
    static List<String> cnameTargets(byte[] r) {
        List<String> out = new ArrayList<>();
        for (Rr rr : records(r, false)) {
            if (rr.type != 5) continue;
            // The name may use pointers into the message but must end inside RDATA.
            int end = skipName(r, rr.rdOff);
            if (end != rr.rdOff + rr.rdLen) continue;
            String t = readName(r, rr.rdOff);
            if (t != null && !t.isEmpty()) out.add(t);
        }
        return out;
    }

    /** A/AAAA addresses in a reply's answer section, as {address, ttl seconds}. */
    static List<Object[]> addresses(byte[] r) {
        List<Object[]> out = new ArrayList<>();
        for (Rr rr : records(r, false)) {
            if (!((rr.type == 1 && rr.rdLen == 4) || (rr.type == 28 && rr.rdLen == 16))) continue;
            try {
                byte[] a = java.util.Arrays.copyOfRange(r, rr.rdOff, rr.rdOff + rr.rdLen);
                out.add(new Object[]{java.net.InetAddress.getByAddress(a).getHostAddress(), rr.ttl});
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    // ---- synthesized replies -----------------------------------------------------------------

    /** Header + question copied from q, with the given RCODE and no records. */
    private static byte[] emptyReply(byte[] q, int rcode) {
        int end = questionEnd(q);
        if (end < 0) end = Math.min(q.length, 12);
        byte[] r = new byte[Math.max(end, 12)];
        System.arraycopy(q, 0, r, 0, Math.min(q.length, r.length));
        r[2] = (byte) (0x80 | (q.length > 2 ? q[2] & 0x01 : 0)); // QR, keep RD
        r[3] = (byte) (0x80 | (rcode & 0x0f));                    // RA + RCODE
        r[4] = 0; r[5] = (byte) (end > 12 ? 1 : 0);
        r[6] = r[7] = r[8] = r[9] = r[10] = r[11] = 0;
        return r;
    }

    /** NXDOMAIN reply echoing the question. */
    static byte[] nxdomain(byte[] q) { return emptyReply(q, 3); }

    /** FORMERR reply for queries we refuse to parse or forward. */
    static byte[] formErr(byte[] q) { return emptyReply(q, 1); }

    /**
     * Copy of a cached reply whose record TTLs are capped at the time it has left in the cache,
     * so apps don't keep an answer longer than the authoritative TTL allows. EDNS OPT records
     * (whose "TTL" field holds flags) are left untouched. A malformed reply is returned unchanged.
     */
    static byte[] aged(byte[] r, long remainingSec) {
        byte[] out = r.clone();
        if (r.length < 12) return out;
        int total = u16(r, 6) + u16(r, 8) + u16(r, 10);
        int i = questionEnd(r);
        if (i < 0) return out;
        long cap = Math.max(0, Math.min(remainingSec, 0x7fffffffL));
        for (int k = 0; k < total; k++) {
            i = skipName(r, i);
            if (i < 0 || i + 10 > r.length) return r.clone();
            int type = u16(r, i), rdLen = u16(r, i + 8);
            if (type != 41 && (u32(r, i + 4) & 0x7fffffffL) > cap) {
                out[i + 4] = (byte) (cap >> 24); out[i + 5] = (byte) (cap >> 16);
                out[i + 6] = (byte) (cap >> 8); out[i + 7] = (byte) cap;
            }
            i += 10 + rdLen;
            if (i > r.length) return r.clone();
        }
        return out;
    }

    /**
     * UDP size the client accepts: its EDNS OPT payload size (RFC 6891), or 512 bytes without
     * EDNS. Clamped to [512, 4096].
     */
    static int udpLimit(byte[] q) {
        int i = questionEnd(q);
        if (i < 0 || u16(q, 10) == 0) return 512;
        int ar = u16(q, 10);
        for (int k = 0; k < ar; k++) {
            i = skipName(q, i);
            if (i < 0 || i + 10 > q.length) return 512;
            if (u16(q, i) == 41) return Math.max(512, Math.min(4096, u16(q, i + 2)));
            i += 10 + u16(q, i + 8);
        }
        return 512;
    }

    /**
     * Reply that fits the client's UDP limit: unchanged if it fits, otherwise header + question
     * with the TC (truncated) flag and original RCODE, so the client retries over TCP / with EDNS
     * instead of silently dropping an oversized datagram.
     */
    static byte[] fitUdp(byte[] q, byte[] r) {
        if (r == null || r.length <= udpLimit(q)) return r;
        int end = questionEnd(r);
        if (end < 0) return servFail(q);
        byte[] t = java.util.Arrays.copyOf(r, end);
        t[2] |= 0x02;                        // TC
        t[6] = t[7] = t[8] = t[9] = t[10] = t[11] = 0;
        return t;
    }

    /** SERVFAIL reply: used when an upstream answer is refused as malicious. */
    static byte[] servFail(byte[] q) { return emptyReply(q, 2); }

    /** Empty NOERROR (NODATA) reply: the name exists but has no records of this type. */
    static byte[] noData(byte[] q) { return emptyReply(q, 0); }

    /** QTYPE of the single question, or -1. */
    static int qtype(byte[] q) {
        int end = questionEnd(q);
        return end < 0 ? -1 : u16(q, end - 4);
    }

    /** DNS HTTPS/SVCB resource record types (RFC 9460): carry ECH configs and HTTP/3 hints. */
    static final int TYPE_SVCB = 64, TYPE_HTTPS = 65;

    /** Answers A with 0.0.0.0, AAAA with ::, anything else with an empty NOERROR response. */
    static byte[] blockedReply(byte[] q) {
        int end = questionEnd(q);
        if (end < 0) return formErr(q);
        int qtype = u16(q, end - 4);
        int rdlen = qtype == 1 ? 4 : qtype == 28 ? 16 : 0;
        byte[] base = emptyReply(q, 0);
        byte[] r = new byte[end + (rdlen > 0 ? 12 + rdlen : 0)];
        System.arraycopy(base, 0, r, 0, end);
        r[7] = (byte) (rdlen > 0 ? 1 : 0);
        if (rdlen > 0) {
            int a = end;
            r[a] = (byte) 0xc0; r[a + 1] = 12;    // pointer to qname
            r[a + 3] = (byte) qtype; r[a + 5] = 1; // TYPE, CLASS IN
            r[a + 9] = 60;                         // TTL 60s
            r[a + 11] = (byte) rdlen;              // RDATA stays all zeros
        }
        return r;
    }
}
