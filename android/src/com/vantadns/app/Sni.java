package com.vantadns.app;

/**
 * Extracts the server_name from a TLS ClientHello. Strictly bounds-checked; any surprise
 * returns null so the caller fails open (allows the connection).
 */
final class Sni {
    /** Total record length (header + body) if buf starts a TLS handshake record, else -1. */
    static int recordLength(byte[] b, int len) {
        if (len < 5 || b[0] != 0x16 || b[1] != 0x03) return -1;
        return 5 + (((b[3] & 0xff) << 8) | (b[4] & 0xff));
    }

    static String parse(byte[] b, int len) {
        try {
            int end = Math.min(len, recordLength(b, len));
            if (end < 0) return null;
            int i = 5;
            if (b[i] != 0x01) return null; // ClientHello
            i += 4;                         // type + 24-bit length
            i += 2 + 32;                    // client_version + random
            i += 1 + (b[i] & 0xff);         // session_id
            i += 2 + u16(b, i);             // cipher_suites
            i += 1 + (b[i] & 0xff);         // compression_methods
            int extEnd = i + 2 + u16(b, i);
            i += 2;
            if (extEnd > end) return null;
            while (i + 4 <= extEnd) {
                int type = u16(b, i), extLen = u16(b, i + 2);
                i += 4;
                if (i + extLen > extEnd) return null;
                if (type == 0) { // server_name: list length, then (type 0, length, name)
                    int j = i + 2;
                    if (j + 3 > i + extLen || b[j] != 0) return null;
                    int nameLen = u16(b, j + 1);
                    if (j + 3 + nameLen > i + extLen || nameLen == 0 || nameLen > 253) return null;
                    return new String(b, j + 3, nameLen, "US-ASCII").toLowerCase();
                }
                i += extLen;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int u16(byte[] b, int i) { return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); }
}
