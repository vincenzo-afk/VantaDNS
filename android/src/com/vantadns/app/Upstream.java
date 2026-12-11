package com.vantadns.app;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayDeque;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** A DNS resolver reachable over DNS-over-HTTPS, DNS-over-TLS or plain UDP. */
abstract class Upstream {
    final String name;
    /** Smoothed latency in ms; the resolver asks the fastest upstream first. */
    volatile long ewmaMs = 100;

    Upstream(String name) { this.name = name; }

    abstract byte[] query(byte[] q) throws Exception;

    /** CN from an X.500 subject such as "CN=one.one.one.one,O=Cloudflare\, Inc.". */
    static String cnOf(String subject) {
        for (String part : subject.split(",")) {
            String p = part.trim();
            if (p.startsWith("CN=")) return p.substring(3);
        }
        return subject;
    }

    /** RFC 8484 DoH. HttpsURLConnection keeps the TLS connection alive between queries. */
    static final class Doh extends Upstream {
        private final URL url;

        private volatile boolean tlsRecorded;

        Doh(String name, String url) throws Exception { super(name); this.url = new URL(url); }

        /** Diagnostics were wiped (protection stopped): record TLS details again next time. */
        void resetDiagnostics() { tlsRecorded = false; }

        @Override
        byte[] query(byte[] q) throws Exception {
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(3000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/dns-message");
            c.setRequestProperty("Accept", "application/dns-message");
            c.setFixedLengthStreamingMode(q.length);
            try (OutputStream o = c.getOutputStream()) { o.write(q); }
            if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
            Diag.contact("DNS: " + name);
            if (!tlsRecorded && c instanceof javax.net.ssl.HttpsURLConnection) {
                tlsRecorded = true; // certificate details don't change per request: read them once
                javax.net.ssl.HttpsURLConnection h = (javax.net.ssl.HttpsURLConnection) c;
                String subject = null;
                try {
                    java.security.cert.Certificate[] cs = h.getServerCertificates();
                    if (cs.length > 0 && cs[0] instanceof java.security.cert.X509Certificate)
                        subject = ((java.security.cert.X509Certificate) cs[0]).getSubjectX500Principal().getName();
                } catch (Exception ignored) { }
                Diag.tls(name, null, h.getCipherSuite(), subject != null ? cnOf(subject) : url.getHost());
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream(512);
                byte[] buf = new byte[1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    b.write(buf, 0, n);
                    if (b.size() > 65535) throw new Exception("oversized DoH response");
                }
                byte[] r = b.toByteArray();
                if (!Dns.answers(q, r)) throw new Exception("DoH response does not match query");
                return r;
            }
        }
    }

    /** RFC 7858 DoT with a small pool of persistent, certificate-verified connections. */
    static final class Dot extends Upstream {
        private final String ip, host;
        private final ArrayDeque<SSLSocket> idle = new ArrayDeque<>();

        Dot(String name, String ip, String host) { super(name); this.ip = ip; this.host = host; }

        @Override
        byte[] query(byte[] q) throws Exception {
            SSLSocket s;
            synchronized (idle) { s = idle.poll(); }
            boolean fresh = s == null;
            try {
                if (fresh) s = open();
                byte[] r = exchange(s, q);
                synchronized (idle) { if (idle.size() < 8) { idle.push(s); s = null; } }
                return r;
            } catch (Exception e) {
                if (fresh) throw e;
                s.close(); // stale pooled connection: retry once on a new one
                s = open();
                byte[] r = exchange(s, q);
                synchronized (idle) { if (idle.size() < 8) { idle.push(s); s = null; } }
                return r;
            } finally {
                if (s != null) try { s.close(); } catch (Exception ignored) { }
            }
        }

        /** Network changed: pooled sockets belong to the old network, close them now. */
        void dropIdle() {
            synchronized (idle) {
                for (SSLSocket s : idle) try { s.close(); } catch (Exception ignored) { }
                idle.clear();
            }
        }

        private SSLSocket open() throws Exception {
            Diag.contact("DNS: " + name);
            Socket raw = new Socket();
            raw.connect(new InetSocketAddress(InetAddress.getByName(ip), 853), 3000);
            SSLSocket s = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, host, 853, true);
            s.setSoTimeout(3000);
            s.startHandshake();
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.getSession())) {
                s.close();
                throw new Exception("certificate mismatch for " + host);
            }
            Diag.tls(name, s.getSession().getProtocol(), s.getSession().getCipherSuite(), host);
            return s;
        }

        private static byte[] exchange(SSLSocket s, byte[] q) throws Exception {
            OutputStream o = s.getOutputStream();
            byte[] framed = new byte[q.length + 2];
            framed[0] = (byte) (q.length >> 8); framed[1] = (byte) q.length;
            System.arraycopy(q, 0, framed, 2, q.length);
            o.write(framed);
            o.flush();
            DataInputStream in = new DataInputStream(s.getInputStream());
            byte[] r = new byte[in.readUnsignedShort()];
            in.readFully(r);
            // A mismatch means the stream is out of sync; throwing makes the caller close it.
            if (!Dns.answers(q, r)) throw new Exception("DoT response does not match query");
            return r;
        }
    }
}
