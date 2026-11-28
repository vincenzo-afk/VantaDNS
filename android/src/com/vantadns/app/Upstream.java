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

    /** RFC 8484 DoH. HttpsURLConnection keeps the TLS connection alive between queries. */
    static final class Doh extends Upstream {
        private final URL url;

        Doh(String name, String url) throws Exception { super(name); this.url = new URL(url); }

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
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream(512);
                byte[] buf = new byte[1024];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
                return b.toByteArray();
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
                synchronized (idle) { if (idle.size() < 4) { idle.push(s); s = null; } }
                return r;
            } catch (Exception e) {
                if (fresh) throw e;
                s.close(); // stale pooled connection: retry once on a new one
                s = open();
                byte[] r = exchange(s, q);
                synchronized (idle) { if (idle.size() < 4) { idle.push(s); s = null; } }
                return r;
            } finally {
                if (s != null) try { s.close(); } catch (Exception ignored) { }
            }
        }

        private SSLSocket open() throws Exception {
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
            return r;
        }
    }

    /** Unencrypted UDP; only used when the user allows plain fallback. */
    static final class Plain extends Upstream {
        private final String ip;

        Plain(String name, String ip) { super(name); this.ip = ip; }

        @Override
        byte[] query(byte[] q) throws Exception {
            try (DatagramSocket s = new DatagramSocket()) {
                s.setSoTimeout(2500);
                s.send(new DatagramPacket(q, q.length, InetAddress.getByName(ip), 53));
                byte[] b = new byte[4096];
                DatagramPacket resp = new DatagramPacket(b, b.length);
                s.receive(resp);
                byte[] r = new byte[resp.getLength()];
                System.arraycopy(b, 0, r, 0, r.length);
                return r;
            }
        }
    }
}
