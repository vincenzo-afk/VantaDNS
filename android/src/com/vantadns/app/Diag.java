package com.vantadns.app;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Privacy diagnostics (in memory only, never written to disk or sent anywhere):
 * - TLS metadata of VantaDNS's own encrypted DNS connections (protocol, cipher, verified name);
 * - Ad-Strict TLS visibility: connections with a readable host name, with Encrypted ClientHello,
 *   and TLS refused because no host name could be read;
 * - the third parties VantaDNS itself contacts and how often (DNS provider, GitHub, CDN).
 */
final class Diag {
    /** Ad-Strict: answer HTTPS/SVCB lookups with no data so apps don't use ECH (keeps SNI checkable). */
    static volatile boolean hideEchStrict = true;

    static final AtomicLong sniVisible = new AtomicLong(), echOffered = new AtomicLong(),
            noSniRefused = new AtomicLong(), echHintsRemoved = new AtomicLong();

    /** upstream name -> "TLS 1.3 · TLS_AES_128_GCM_SHA256 · verified dns.quad9.net" */
    private static final Map<String, String> tls = new ConcurrentHashMap<>();
    /** third party -> requests made by VantaDNS itself */
    private static final Map<String, AtomicLong> contacts = new ConcurrentHashMap<>();

    private Diag() { }

    static void tls(String upstream, String protocol, String cipher, String verifiedName) {
        String proto = protocol != null ? protocol.replace("TLSv", "TLS ")
                : cipher != null && cipher.startsWith("TLS_AES") || cipher != null && cipher.startsWith("TLS_CHACHA20")
                ? "TLS 1.3" : "TLS";
        tls.put(upstream, proto + (cipher != null ? " · " + cipher : "")
                + (verifiedName != null ? " · certificate verified for " + verifiedName : ""));
    }

    static void contact(String thirdParty) {
        contacts.computeIfAbsent(thirdParty, k -> new AtomicLong()).incrementAndGet();
    }

    static long contacts(String thirdParty) {
        AtomicLong n = contacts.get(thirdParty);
        return n == null ? 0 : n.get();
    }

    /** True if every recorded upstream connection used TLS 1.3. */
    static boolean allTls13() {
        if (tls.isEmpty()) return false;
        for (String v : tls.values()) if (!v.startsWith("TLS 1.3")) return false;
        return true;
    }

    /** Multi-line report for the Privacy diagnostics card. */
    static String report() {
        StringBuilder sb = new StringBuilder();
        sb.append("Encrypted DNS connections\n");
        if (tls.isEmpty()) sb.append("  none yet\n");
        for (Map.Entry<String, String> e : new TreeMap<>(tls).entrySet())
            sb.append("  ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        sb.append("\nThird parties VantaDNS contacted (this session)\n");
        if (contacts.isEmpty()) sb.append("  none yet\n");
        for (Map.Entry<String, AtomicLong> e : new TreeMap<>(contacts).entrySet())
            sb.append("  ").append(e.getKey()).append(": ").append(e.getValue().get()).append('\n');
        sb.append("\nAd-Strict TLS visibility\n")
                .append("  host name checked: ").append(sniVisible.get()).append('\n')
                .append("  Encrypted ClientHello (outer name checked): ").append(echOffered.get()).append('\n')
                .append("  refused, no readable host name: ").append(noSniRefused.get()).append('\n')
                .append("  ECH hints removed from DNS: ").append(echHintsRemoved.get()).append('\n');
        sb.append("\nMalicious DNS answers refused: ").append(AnswerGuard.refused.get());
        if (AnswerGuard.lastReason != null) sb.append(" (last: ").append(AnswerGuard.lastReason).append(')');
        return sb.toString();
    }

    /** Clears session diagnostics (protection stopped). */
    static void reset() {
        tls.clear();
        contacts.clear();
        sniVisible.set(0); echOffered.set(0); noSniRefused.set(0); echHintsRemoved.set(0);
        AnswerGuard.refused.set(0);
        AnswerGuard.lastReason = null;
    }
}
