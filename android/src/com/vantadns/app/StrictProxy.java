package com.vantadns.app;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Local SOCKS5 server fed by hev-socks5-tunnel in Ad-Strict mode. Every TCP connection and UDP
 * flow of the strict apps lands here, gets checked, and if allowed is relayed with an ordinary
 * socket (VantaDNS itself is outside the VPN, so those sockets go straight to the network).
 *
 * Access control: the listener is on 127.0.0.1, which other apps on the device can reach, so
 * every client must authenticate with a random per-session username/password (RFC 1929) that
 * only the native tunnel receives (via a private config file). Unauthenticated clients are
 * dropped. Handshakes have short timeouts and relayed connections an idle timeout.
 *
 * Filtering policy:
 * - DNS (UDP/TCP 53, any server) is answered by our filter, never forwarded raw;
 * - DoT (TCP 853), DoQ (UDP 853) and QUIC/HTTP3 (UDP 443) are refused, so apps fall back to
 *   TCP TLS where the hostname can be inspected;
 * - destinations whose only known name is blocked (DNS-informed IP map) are refused;
 * - TLS on 443/8443 must present a ClientHello with an SNI that passes the blocklist and the
 *   DoH-provider list. TLS without a usable SNI, malformed or incomplete ClientHellos are
 *   refused (fail closed). With Encrypted ClientHello only the outer (public) name is visible
 *   and is what gets checked.
 */
final class StrictProxy {
    private static final int CMD_CONNECT = 1, CMD_FWD_UDP = 5;
    private static final int HANDSHAKE_TIMEOUT_MS = 5_000;
    private static final int HELLO_TIMEOUT_MS = 3_000;
    /** Idle limits: shorter ones free relay slots so many idle sockets can't starve the apps. */
    private static final int IDLE_TIMEOUT_MS = 10 * 60 * 1000, UDP_IDLE_MS = 60 * 1000, DNS_IDLE_MS = 30 * 1000;
    /** Non-web ports: how long to wait for the app's first bytes before assuming a server-first protocol. */
    private static final int FIRST_BYTES_WAIT_MS = 400;

    private final ServerSocket server;
    private final ExecutorService pool = new ThreadPoolExecutor(0, 256, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), new ThreadPoolExecutor.AbortPolicy());
    private final byte[] user, pass;
    private volatile boolean running = true;

    StrictProxy() throws IOException {
        SecureRandom rng = new SecureRandom();
        user = hex(rng, 16);
        pass = hex(rng, 32);
        server = new ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(this::acceptLoop, "vanta-socks");
        t.setDaemon(true);
        t.start();
    }

    int port() { return server.getLocalPort(); }

    String username() { return new String(user, java.nio.charset.StandardCharsets.US_ASCII); }

    String password() { return new String(pass, java.nio.charset.StandardCharsets.US_ASCII); }

    void close() {
        running = false;
        try { server.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    private static byte[] hex(SecureRandom rng, int bytes) {
        byte[] raw = new byte[bytes];
        rng.nextBytes(raw);
        byte[] out = new byte[bytes * 2];
        final byte[] digits = "0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        for (int i = 0; i < bytes; i++) {
            out[2 * i] = digits[(raw[i] >> 4) & 0xf];
            out[2 * i + 1] = digits[raw[i] & 0xf];
        }
        return out;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket c = server.accept();
                try { pool.execute(() -> serve(c)); }
                catch (Exception busy) { closeQuietly(c); }
            } catch (IOException e) {
                if (running) L.w("socks accept failed");
            }
        }
    }

    private void serve(Socket c) {
        try {
            c.setTcpNoDelay(true);
            c.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            DataInputStream in = new DataInputStream(c.getInputStream());
            OutputStream out = c.getOutputStream();
            if (!authenticate(in, out)) return;
            if (in.readUnsignedByte() != 5) return;
            int cmd = in.readUnsignedByte();
            in.readUnsignedByte();
            InetAddress addr = readAddr(in);
            int port = in.readUnsignedShort();
            if (cmd == CMD_CONNECT) connect(c, in, out, addr, port);
            else if (cmd == CMD_FWD_UDP) { reply(out, 0); c.setSoTimeout(UDP_IDLE_MS); udp(c, in, out); }
            else reply(out, 7);
        } catch (Exception ignored) {
        } finally {
            closeQuietly(c);
        }
    }

    /** SOCKS5 greeting + RFC 1929 username/password; only our tunnel knows the credentials. */
    private boolean authenticate(DataInputStream in, OutputStream out) throws IOException {
        if (in.readUnsignedByte() != 5) return false;
        int n = in.readUnsignedByte();
        boolean offersUserPass = false;
        for (int i = 0; i < n; i++) if (in.readUnsignedByte() == 2) offersUserPass = true;
        if (!offersUserPass) { out.write(new byte[]{5, (byte) 0xff}); out.flush(); return false; }
        out.write(new byte[]{5, 2});
        out.flush();
        if (in.readUnsignedByte() != 1) return false;
        byte[] u = new byte[in.readUnsignedByte()];
        in.readFully(u);
        byte[] p = new byte[in.readUnsignedByte()];
        in.readFully(p);
        boolean ok = MessageDigest.isEqual(u, user) & MessageDigest.isEqual(p, pass);
        out.write(new byte[]{1, (byte) (ok ? 0 : 1)});
        out.flush();
        if (!ok) L.w("socks client failed authentication");
        return ok;
    }

    private void connect(Socket c, DataInputStream in, OutputStream out, InetAddress addr, int port)
            throws IOException {
        String ip = addr.getHostAddress();
        if (port == 853) { refuse(out, "DoT to " + ip, null); return; }
        if (port == 53) { reply(out, 0); c.setSoTimeout(DNS_IDLE_MS); tcpDns(in, out); return; }
        String byIp = IpMap.check(ip);
        if (byIp != null) { refuse(out, "ip " + ip + " (" + byIp + ")", byIp); return; }
        reply(out, 0);

        // Every TCP port is inspected: TLS anywhere gets the SNI policy, plain HTTP the Host
        // header. Web ports must start with a ClientHello; on other ports a protocol where the
        // server speaks first (no client bytes within 400 ms) is relayed after the IP check.
        boolean web = port == 443 || port == 8443;
        byte[] first = readFirst(c, in, web ? HELLO_TIMEOUT_MS : FIRST_BYTES_WAIT_MS);
        if (first.length == 0) {
            if (web) { Diag.noSniRefused.incrementAndGet(); count("no tls hello to " + ip, null); return; }
        } else {
            boolean[] ech = new boolean[1];
            String sni = Sni.inspect(first, first.length, ech);
            if (Sni.isName(sni)) {
                // With ECH only the outer (public) name is visible; it is what gets checked.
                (ech[0] ? Diag.echOffered : Diag.sniVisible).incrementAndGet();
                String why = Resolver.bypassGuard && BlockerService.isBypassHost(sni) ? "doh-provider" : Blocklist.why(sni);
                if (why != null) { count("sni " + sni + " (" + why + ")", sni); return; }
                L.d("sni allowed: " + sni);
            } else if (Sni.NOT_TLS.equals(sni)) {
                String host = Sni.httpHost(first, first.length);
                if (host != null) {
                    String why = Blocklist.why(host);
                    if (why != null) { count("http " + host + " (" + why + ")", host); return; }
                } else if (web) {
                    count("non-tls traffic on port " + port + " to " + ip, null); // can't be checked
                    return;
                }
            } else {
                // TLS we could not read a host name from: fail closed in Ad-Strict.
                Diag.noSniRefused.incrementAndGet();
                count("tls without readable sni to " + ip, null);
                return;
            }
        }
        c.setSoTimeout(IDLE_TIMEOUT_MS);
        try (Socket up = new Socket()) {
            up.connect(new InetSocketAddress(addr, port), 8000);
            up.setTcpNoDelay(true);
            up.setSoTimeout(IDLE_TIMEOUT_MS);
            OutputStream upOut = up.getOutputStream();
            if (first.length > 0) upOut.write(first);
            Thread back = new Thread(() -> pipe(up, c), "vanta-pipe");
            back.setDaemon(true);
            back.start();
            pipe(c, up);
            try { back.join(); } catch (InterruptedException ignored) { }
        }
    }

    /**
     * Reads until the TLS ClientHello is complete (it may arrive in several TCP segments and TLS
     * records), the stream is shown not to be TLS, or the timeout/size cap is hit.
     */
    private static byte[] readFirst(Socket c, InputStream in, int firstWaitMs) throws IOException {
        byte[] buf = new byte[Sni.MAX_HELLO];
        int len = 0;
        long start = System.currentTimeMillis();
        long deadline = start + HELLO_TIMEOUT_MS;
        try {
            while (len < buf.length) {
                if (len > 0) {
                    String state = Sni.inspect(buf, len);
                    // Plain HTTP: keep reading until the request headers are complete (max 8 KB).
                    boolean httpPending = Sni.NOT_TLS.equals(state) && Sni.looksLikeHttp(buf, len)
                            && !Sni.headersComplete(buf, len) && len < 8192;
                    if (!Sni.NEED_MORE.equals(state) && !httpPending) break;
                }
                long limit = len == 0 ? Math.min(deadline, start + firstWaitMs) : deadline;
                int left = (int) (limit - System.currentTimeMillis());
                if (left <= 0) break;
                c.setSoTimeout(left);
                int n = in.read(buf, len, buf.length - len);
                if (n <= 0) break;
                len += n;
            }
        } catch (SocketTimeoutException ignored) {
            // whatever arrived is judged by the caller; incomplete TLS is refused there
        }
        return java.util.Arrays.copyOf(buf, len);
    }

    /** DNS over TCP from a strict app: answered by our filter, never forwarded raw. */
    private static void tcpDns(DataInputStream in, OutputStream out) throws IOException {
        while (true) {
            int len = in.readUnsignedShort();
            if (len < 12) return;
            byte[] q = new byte[len];
            in.readFully(q);
            byte[] r = BlockerService.filterQuery(q);
            if (r == null) return;
            out.write(new byte[]{(byte) (r.length >> 8), (byte) r.length});
            out.write(r);
            out.flush();
        }
    }

    /**
     * hev UDP-in-TCP: frames of [datlen:2][hdrlen:1][atyp addr port][data] both ways, one TCP
     * connection per UDP flow. DNS to any server is filtered; DoQ/QUIC (UDP 853/443) and UDP to
     * blocked IPs are dropped.
     */
    private void udp(Socket c, DataInputStream in, OutputStream out) throws IOException {
        try (DatagramSocket up = new DatagramSocket()) {
            up.setSoTimeout(UDP_IDLE_MS);
            Thread back = new Thread(() -> {
                byte[] b = new byte[65535];
                try {
                    while (true) {
                        DatagramPacket p = new DatagramPacket(b, b.length);
                        up.receive(p);
                        writeFrame(out, p.getAddress(), p.getPort(), b, p.getLength());
                    }
                } catch (IOException ignored) {
                    closeQuietly(c);
                }
            }, "vanta-udp");
            back.setDaemon(true);
            back.start();
            byte[] data = new byte[65535];
            while (true) {
                int datlen = in.readUnsignedShort();
                int hdrlen = in.readUnsignedByte();
                InetAddress dst = readAddr(in);
                int port = in.readUnsignedShort();
                int consumed = 3 + 1 + (dst.getAddress().length) + 2;
                if (hdrlen > consumed) in.skipBytes(hdrlen - consumed);
                in.readFully(data, 0, datlen);
                if (port == 53) {
                    byte[] r = BlockerService.filterQuery(java.util.Arrays.copyOf(data, datlen));
                    if (r != null) writeFrame(out, dst, port, r, r.length);
                    continue;
                }
                if (port == 853 || port == 443 || isQuicHandshake(data, datlen)) {
                    L.d("udp " + port + " dropped (DoQ/QUIC): app falls back to inspectable TCP");
                    continue;
                }
                String byIp = IpMap.check(dst.getHostAddress());
                if (byIp != null) { L.d("udp dropped to " + dst.getHostAddress() + " (" + byIp + ")"); continue; }
                up.send(new DatagramPacket(data, datlen, dst, port));
            }
        } catch (IOException ignored) {
        }
    }

    /**
     * QUIC long-header packet (handshake) on any port: header form + fixed bit set (0b11......)
     * and a known QUIC version. Media protocols such as RTP (0b10......) or STUN don't match.
     */
    static boolean isQuicHandshake(byte[] d, int len) {
        if (len < 5 || (d[0] & 0xc0) != 0xc0) return false;
        int v = ((d[1] & 0xff) << 24) | ((d[2] & 0xff) << 16) | ((d[3] & 0xff) << 8) | (d[4] & 0xff);
        return v == 0x00000001 || v == 0x6b3343cf || (v & 0xffffff00) == 0xff000000   // v1, v2, IETF drafts
                || (v & 0xffff0000) == 0x51300000;                                      // Google QUIC "Q0xx"
    }

    private static void writeFrame(OutputStream out, InetAddress src, int port, byte[] data, int len)
            throws IOException {
        byte[] a = src.getAddress();
        int hdr = 3 + 1 + a.length + 2;
        byte[] f = new byte[hdr + len];
        f[0] = (byte) (len >> 8); f[1] = (byte) len; f[2] = (byte) hdr;
        f[3] = (byte) (a.length == 4 ? 1 : 4);
        System.arraycopy(a, 0, f, 4, a.length);
        f[4 + a.length] = (byte) (port >> 8); f[5 + a.length] = (byte) port;
        System.arraycopy(data, 0, f, hdr, len);
        synchronized (out) { out.write(f); out.flush(); }
    }

    private static InetAddress readAddr(DataInputStream in) throws IOException {
        int atyp = in.readUnsignedByte();
        byte[] a;
        if (atyp == 1) a = new byte[4];
        else if (atyp == 4) a = new byte[16];
        else if (atyp == 3) {
            // Never resolve via the system resolver: that would bypass VantaDNS filtering and
            // send the name to the network's plaintext DNS. hev only forwards IPs, so refuse.
            throw new IOException("socks domain address refused");
        } else throw new IOException("atyp " + atyp);
        in.readFully(a);
        return InetAddress.getByAddress(a);
    }

    private static void reply(OutputStream out, int rep) throws IOException {
        out.write(new byte[]{5, (byte) rep, 0, 1, 0, 0, 0, 0, 0, 0});
        out.flush();
    }

    private static void refuse(OutputStream out, String what, String statName) throws IOException {
        count(what, statName);
        reply(out, 2); // connection not allowed by ruleset
    }

    private static void count(String what, String statName) {
        BlockerService.blocked.incrementAndGet();
        QueryLog.add("[strict] " + what, true);
        if (statName != null) Stats.recordBlocked(statName);
        L.d("strict blocked: " + what);
    }

    private static void pipe(Socket from, Socket to) {
        byte[] b = new byte[64 * 1024]; // big chunks: ~4x fewer syscalls per MB (less CPU/heat)
        try {
            InputStream in = from.getInputStream();
            OutputStream out = to.getOutputStream();
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
        } catch (IOException ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (IOException ignored) { }
        }
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (IOException ignored) { }
    }
}
