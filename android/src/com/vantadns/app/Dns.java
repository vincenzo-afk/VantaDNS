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
