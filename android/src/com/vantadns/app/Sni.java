package com.vantadns.app;

import java.util.Locale;

/**
 * Extracts server_name from a TLS ClientHello, strictly bounds-checked.
 *
 * Input is the raw bytes a client sent first. The ClientHello handshake message may be split over
 * several TLS records and over several TCP reads; {@link #inspect} reassembles the handshake body
 * from consecutive handshake records and reports one of:
 * - {@link #NEED_MORE}: a TLS handshake has started but is not complete yet (read more bytes);
 * - {@link #NOT_TLS}:   the stream does not start with a TLS handshake record;
 * - {@link #NO_SNI}:    a complete ClientHello without a usable server_name, or malformed TLS;
 * - otherwise the lowercase ASCII host name.
 *
 * Callers decide policy; nothing here "fails open".
 */
final class Sni {
    static final String NEED_MORE = "\u0000need-more", NOT_TLS = "\u0000not-tls", NO_SNI = "\u0000no-sni";
    /** Hard cap on how much ClientHello we are willing to buffer. */
    static final int MAX_HELLO = 64 * 1024;

    static String inspect(byte[] b, int len) { return inspect(b, len, null); }

    /** Extension type of Encrypted ClientHello (draft-ietf-tls-esni). */
    static final int EXT_ECH = 0xfe0d;

    /**
     * Like {@link #inspect(byte[], int)}; if ech is non-null, ech[0] is set when the ClientHello
     * offers Encrypted ClientHello. The returned name is then the OUTER (public) name only: the
     * real destination is encrypted and cannot be checked.
     */
    static String inspect(byte[] b, int len, boolean[] ech) {
        try {
            if (len < 1) return NEED_MORE;
            if (b[0] != 0x16) return NOT_TLS;
            if (len >= 2 && b[1] != 0x03) return NOT_TLS;
            // Reassemble the handshake byte stream from consecutive handshake records.
            byte[] hs = new byte[Math.min(len, MAX_HELLO)];
            int hsLen = 0, i = 0;
            while (true) {
                if (i + 5 > len) return i >= MAX_HELLO ? NO_SNI : NEED_MORE;
                if (b[i] != 0x16 || b[i + 1] != 0x03) return NO_SNI;
                int recLen = u16(b, i + 3);
                if (recLen == 0 || recLen > 16384 + 256) return NO_SNI;
                if (i + 5 + recLen > len) {
                    return i + 5 + recLen > MAX_HELLO ? NO_SNI : NEED_MORE;
                }
                if (hsLen + recLen > hs.length) return NO_SNI;
                System.arraycopy(b, i + 5, hs, hsLen, recLen);
                hsLen += recLen;
                i += 5 + recLen;
                if (hsLen >= 4) {
                    if (hs[0] != 0x01) return NO_SNI; // first handshake message must be ClientHello
                    int msgLen = ((hs[1] & 0xff) << 16) | ((hs[2] & 0xff) << 8) | (hs[3] & 0xff);
                    if (4 + msgLen > MAX_HELLO) return NO_SNI;
                    if (hsLen >= 4 + msgLen) return serverName(hs, 4, 4 + msgLen, ech);
                }
            }
        } catch (RuntimeException e) {
            return NO_SNI;
        }
    }

    /** True for results that are a real host name rather than a status marker. */
    static boolean isName(String r) { return r != null && !r.isEmpty() && r.charAt(0) != '\u0000'; }

    /** Parses a ClientHello body in hs[start, end). */
    private static String serverName(byte[] hs, int start, int end, boolean[] ech) {
        int i = start;
        i += 2 + 32;                                   // legacy_version + random
        if (i + 1 > end) return NO_SNI;
        i += 1 + (hs[i] & 0xff);                        // session_id
        if (i + 2 > end) return NO_SNI;
        i += 2 + u16(hs, i);                            // cipher_suites
        if (i + 1 > end) return NO_SNI;
        i += 1 + (hs[i] & 0xff);                        // compression_methods
        if (i + 2 > end) return NO_SNI;
        int extEnd = i + 2 + u16(hs, i);
        i += 2;
        if (extEnd > end) return NO_SNI;
        String found = null;
        while (i + 4 <= extEnd) {
            int type = u16(hs, i), extLen = u16(hs, i + 2);
            i += 4;
            if (i + extLen > extEnd) return NO_SNI;
            if (type == EXT_ECH && ech != null) ech[0] = true;
            if (type == 0 && found == null) { // server_name: list length, then (type 0 = host_name, length, name)
                int j = i + 2;
                if (j + 3 > i + extLen || hs[j] != 0) return NO_SNI;
                int nameLen = u16(hs, j + 1);
                if (j + 3 + nameLen > i + extLen || nameLen == 0 || nameLen > 253) return NO_SNI;
                StringBuilder sb = new StringBuilder(nameLen);
                for (int k = 0; k < nameLen; k++) {
                    char c = (char) (hs[j + 3 + k] & 0xff);
                    if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
                    boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_';
                    if (!ok) return NO_SNI;
                    sb.append(c);
                }
                String name = sb.toString();
                if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
                if (name.isEmpty()) return NO_SNI;
                found = name.toLowerCase(Locale.ROOT); // keep scanning: ECH may follow
            }
            i += extLen;
        }
        return found != null ? found : NO_SNI;
    }

    private static final String[] HTTP_METHODS = {"GET ", "POST ", "HEAD ", "PUT ", "DELETE ", "OPTIONS ",
            "PATCH ", "CONNECT ", "TRACE "};

    /** True if the bytes start like an HTTP/1.x request line. */
    static boolean looksLikeHttp(byte[] b, int len) {
        for (String m : HTTP_METHODS) {
            if (len < m.length()) {
                boolean prefix = true; // could still become this method
                for (int i = 0; i < len; i++) if (b[i] != m.charAt(i)) { prefix = false; break; }
                if (prefix && len > 0) return true;
                continue;
            }
            boolean ok = true;
            for (int i = 0; i < m.length(); i++) if (b[i] != m.charAt(i)) { ok = false; break; }
            if (ok) return true;
        }
        return false;
    }

    /** True once the HTTP request headers are complete (blank line seen). */
    static boolean headersComplete(byte[] b, int len) {
        for (int i = 3; i < len; i++)
            if (b[i] == '\n' && b[i - 1] == '\r' && b[i - 2] == '\n' && b[i - 3] == '\r') return true;
        return false;
    }

    /**
     * Lowercase host name from an HTTP/1.x request's Host header (port and trailing dot removed),
     * or null if this is not HTTP, there is no Host header, or the host is an IP literal.
     */
    static String httpHost(byte[] b, int len) {
        if (!looksLikeHttp(b, len)) return null;
        int end = Math.min(len, 8192);
        int i = 0;
        while (i < end) {
            int lineEnd = i;
            while (lineEnd < end && b[lineEnd] != '\n') lineEnd++;
            int e = lineEnd > i && b[lineEnd - 1] == '\r' ? lineEnd - 1 : lineEnd;
            if (e - i == 0 && i > 0) break; // end of headers
            if (e - i > 5 && (b[i] | 0x20) == 'h' && (b[i + 1] | 0x20) == 'o' && (b[i + 2] | 0x20) == 's'
                    && (b[i + 3] | 0x20) == 't' && b[i + 4] == ':') {
                StringBuilder sb = new StringBuilder();
                for (int k = i + 5; k < e; k++) {
                    char c = (char) (b[k] & 0xff);
                    if (c == ' ' || c == '\t') { if (sb.length() == 0) continue; else break; }
                    if (c == ':') break; // port
                    if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
                    if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_')) return null;
                    sb.append(c);
                }
                String h = sb.toString();
                if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
                if (h.isEmpty() || h.matches("[0-9.]+")) return null; // IP literal: the IP map handles it
                return h;
            }
            i = lineEnd + 1;
        }
        return null;
    }

    private static int u16(byte[] b, int i) { return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); }
}
