package com.vantadns.app;

/** Minimal DNS message helpers. */
final class Dns {
    /** Returns the lowercase query name of the first question, or null if malformed. */
    static String qname(byte[] q) {
        StringBuilder sb = new StringBuilder();
        int i = 12;
        while (i < q.length) {
            int n = q[i] & 0xff;
            if (n == 0) return sb.length() == 0 ? null : sb.toString().toLowerCase();
            if (n > 63 || i + 1 + n > q.length) return null;
            if (sb.length() > 0) sb.append('.');
            for (int k = 1; k <= n; k++) sb.append((char) (q[i + k] & 0xff));
            i += n + 1;
        }
        return null;
    }

    /** Offset just past the first question (QNAME + QTYPE + QCLASS), or -1 if malformed. */
    static int questionEnd(byte[] q) {
        int i = 12;
        while (i < q.length && q[i] != 0) {
            if ((q[i] & 0xc0) != 0) return -1;
            i += (q[i] & 0xff) + 1;
        }
        i += 5;
        return i <= q.length ? i : -1;
    }

    private static final java.security.SecureRandom RNG = new java.security.SecureRandom();

    /** Unpredictable 16-bit DNS transaction ID. */
    static int randomId() { return RNG.nextInt(65536); }

    /**
     * True if r is a well-formed response to q: same ID, QR set, same opcode, and an identical
     * question (name case-insensitive, QTYPE, QCLASS). Upstream answers failing this are dropped.
     */
    static boolean answers(byte[] q, byte[] r) {
        if (q == null || r == null || q.length < 12 || r.length < 12) return false;
        if (q[0] != r[0] || q[1] != r[1]) return false;
        if ((r[2] & 0x80) == 0) return false;
        if ((q[2] & 0x78) != (r[2] & 0x78)) return false;
        if (r[4] != 0 || r[5] != 1) return false;
        int qe = questionEnd(q), re = questionEnd(r);
        if (qe < 0 || qe != re) return false;
        for (int i = 12; i < qe; i++)
            if (Character.toLowerCase((char) (q[i] & 0xff)) != Character.toLowerCase((char) (r[i] & 0xff))) return false;
        return true;
    }

    /** Case-insensitive QNAME + QTYPE + QCLASS, used as the cache key. */
    static String cacheKey(byte[] q) {
        int end = questionEnd(q);
        if (end < 0) return null;
        StringBuilder sb = new StringBuilder(end);
        for (int i = 12; i < end; i++) sb.append((char) Character.toLowerCase((char) (q[i] & 0xff)));
        return sb.toString();
    }

    /** Smallest TTL among answer records; 60 for empty or unparseable replies. */
    static long minTtl(byte[] r) {
        try {
            int an = ((r[6] & 0xff) << 8) | (r[7] & 0xff);
            int i = questionEnd(r);
            if (an == 0 || i < 0) return 60;
            long min = Long.MAX_VALUE;
            for (int k = 0; k < an; k++) {
                while ((r[i] & 0xc0) == 0 && r[i] != 0) i += (r[i] & 0xff) + 1;
                i += (r[i] & 0xc0) != 0 ? 2 : 1;
                long ttl = ((long) (r[i + 4] & 0xff) << 24) | ((r[i + 5] & 0xff) << 16)
                        | ((r[i + 6] & 0xff) << 8) | (r[i + 7] & 0xff);
                min = Math.min(min, ttl);
                i += 10 + (((r[i + 8] & 0xff) << 8) | (r[i + 9] & 0xff));
            }
            return min;
        } catch (ArrayIndexOutOfBoundsException e) {
            return 60;
        }
    }

    /**
     * CNAME targets in a reply's answer section, e.g. metrics.bank.com -> bank.sc.omtrdc.net.
     * Used to catch trackers cloaked behind first-party names.
     */
    static java.util.List<String> cnameTargets(byte[] r) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            int an = ((r[6] & 0xff) << 8) | (r[7] & 0xff);
            int i = questionEnd(r);
            if (i < 0) return out;
            for (int k = 0; k < an; k++) {
                i = skipName(r, i);
                int type = ((r[i] & 0xff) << 8) | (r[i + 1] & 0xff);
                int rdlen = ((r[i + 8] & 0xff) << 8) | (r[i + 9] & 0xff);
                if (type == 5) {
                    String t = readName(r, i + 10);
                    if (t != null) out.add(t);
                }
                i += 10 + rdlen;
            }
        } catch (ArrayIndexOutOfBoundsException ignored) {
        }
        return out;
    }

    /** A/AAAA addresses in a reply's answer section, as {address, ttl seconds}. */
    static java.util.List<Object[]> addresses(byte[] r) {
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        try {
            int an = ((r[6] & 0xff) << 8) | (r[7] & 0xff);
            int i = questionEnd(r);
            if (i < 0) return out;
            for (int k = 0; k < an; k++) {
                i = skipName(r, i);
                int type = ((r[i] & 0xff) << 8) | (r[i + 1] & 0xff);
                long ttl = ((long) (r[i + 4] & 0xff) << 24) | ((r[i + 5] & 0xff) << 16)
                        | ((r[i + 6] & 0xff) << 8) | (r[i + 7] & 0xff);
                int rdlen = ((r[i + 8] & 0xff) << 8) | (r[i + 9] & 0xff);
                if ((type == 1 && rdlen == 4) || (type == 28 && rdlen == 16)) {
                    byte[] a = java.util.Arrays.copyOfRange(r, i + 10, i + 10 + rdlen);
                    out.add(new Object[]{java.net.InetAddress.getByAddress(a).getHostAddress(), ttl});
                }
                i += 10 + rdlen;
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** A plain recursive query for name/type with a random ID. */
    static byte[] query(String name, int type) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(64);
        int id = randomId();
        b.write(id >> 8); b.write(id); b.write(1); b.write(0);
        b.write(0); b.write(1); for (int i = 0; i < 6; i++) b.write(0);
        for (String label : name.split("[.]")) {
            b.write(label.length());
            b.write(label.getBytes(), 0, label.length());
        }
        b.write(0); b.write(0); b.write(type); b.write(0); b.write(1);
        return b.toByteArray();
    }

    private static int skipName(byte[] r, int i) {
        while ((r[i] & 0xc0) == 0 && r[i] != 0) i += (r[i] & 0xff) + 1;
        return i + ((r[i] & 0xc0) != 0 ? 2 : 1);
    }

    /** Decodes a possibly compressed name; null on loops or garbage. */
    private static String readName(byte[] r, int i) {
        StringBuilder sb = new StringBuilder();
        for (int jumps = 0; jumps < 16; ) {
            int n = r[i] & 0xff;
            if (n == 0) return sb.length() == 0 ? null : sb.toString().toLowerCase();
            if ((n & 0xc0) == 0xc0) { i = ((n & 0x3f) << 8) | (r[i + 1] & 0xff); jumps++; continue; }
            if (n > 63) return null;
            if (sb.length() > 0) sb.append('.');
            for (int k = 1; k <= n; k++) sb.append((char) (r[i + k] & 0xff));
            i += n + 1;
        }
        return null;
    }

    /** NXDOMAIN reply echoing the question. */
    static byte[] nxdomain(byte[] q) {
        int end = questionEnd(q);
        if (end < 0) end = Math.min(q.length, 12);
        byte[] r = new byte[end];
        System.arraycopy(q, 0, r, 0, end);
        r[2] = (byte) (0x80 | (q[2] & 0x01));
        r[3] = (byte) 0x83;
        r[4] = 0; r[5] = (byte) (end > 12 ? 1 : 0);
        return r;
    }

    /** Answers A with 0.0.0.0, AAAA with ::, anything else with an empty NOERROR response. */
    static byte[] blockedReply(byte[] q) {
        int end = 12;
        while (end < q.length && q[end] != 0) end += (q[end] & 0xff) + 1;
        end += 5; // zero label + QTYPE + QCLASS
        if (end > q.length) end = q.length;
        int qtype = ((q[end - 4] & 0xff) << 8) | (q[end - 3] & 0xff);
        int rdlen = qtype == 1 ? 4 : qtype == 28 ? 16 : 0;
        byte[] r = new byte[end + (rdlen > 0 ? 12 + rdlen : 0)];
        System.arraycopy(q, 0, r, 0, end);
        r[2] = (byte) (0x80 | (q[2] & 0x01)); // QR, keep RD
        r[3] = (byte) 0x80;                   // RA, NOERROR
        r[4] = 0; r[5] = 1;                   // QDCOUNT 1
        r[6] = 0; r[7] = (byte) (rdlen > 0 ? 1 : 0);
        r[8] = r[9] = r[10] = r[11] = 0; // also drops the EDNS record from the copy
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
