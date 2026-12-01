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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Local SOCKS5 server fed by hev-socks5-tunnel in Ad-Strict mode. Every TCP connection and UDP
 * flow of the strict apps lands here, gets checked, and if allowed is relayed with an ordinary
 * socket (VantaDNS itself is outside the VPN, so those sockets go straight to the network).
 *
 * Checks: DNS (UDP/TCP 53, any server) is answered by our filter; DoT (853) is refused;
 * destinations whose IP came from a blocked name are refused (DNS-informed IP map); TLS
 * ClientHello SNI on 443 is matched against the blocklist and DoH providers. Any parse problem
 * fails open.
 */
final class StrictProxy {
    private static final int CMD_CONNECT = 1, CMD_FWD_UDP = 5;

    private final ServerSocket server;
    private final ExecutorService pool = new ThreadPoolExecutor(0, 256, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), new ThreadPoolExecutor.AbortPolicy());
    private volatile boolean running = true;

    StrictProxy() throws IOException {
        server = new ServerSocket(0, 128, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(this::acceptLoop, "vanta-socks");
        t.setDaemon(true);
        t.start();
    }

    int port() { return server.getLocalPort(); }

    void close() {
        running = false;
        try { server.close(); } catch (IOException ignored) { }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket c = server.accept();
                try { pool.execute(() -> serve(c)); }
                catch (Exception busy) { closeQuietly(c); }
            } catch (IOException e) {
                if (running) L.w("socks accept: " + e);
            }
        }
    }

    private void serve(Socket c) {
        try {
            c.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(c.getInputStream());
            OutputStream out = c.getOutputStream();
            if (in.readUnsignedByte() != 5) return;
            in.skipBytes(in.readUnsignedByte()); // offered auth methods
            out.write(new byte[]{5, 0});
            if (in.readUnsignedByte() != 5) return;
            int cmd = in.readUnsignedByte();
            in.readUnsignedByte();
            InetAddress addr = readAddr(in);
            int port = in.readUnsignedShort();
            if (cmd == CMD_CONNECT) connect(c, in, out, addr, port);
            else if (cmd == CMD_FWD_UDP) { reply(out, 0); udp(c, in, out); }
            else reply(out, 7);
        } catch (Exception ignored) {
        } finally {
            closeQuietly(c);
        }
    }

    private void connect(Socket c, DataInputStream in, OutputStream out, InetAddress addr, int port)
            throws IOException {
        String ip = addr.getHostAddress();
        if (port == 853) { refuse(out, "DoT to " + ip, null); return; }
        if (port == 53) { reply(out, 0); tcpDns(in, out); return; }
        String byIp = IpMap.check(ip);
        if (byIp != null) { refuse(out, "ip " + ip + " (" + byIp + ")", byIp); return; }
        reply(out, 0);

        byte[] first = new byte[0];
        if (port == 443) {
            first = readClientHello(c, in);
            String sni = Sni.parse(first, first.length);
            if (sni != null) {
                String why = BlockerService.isBypassHost(sni) ? "doh-provider" : Blocklist.why(sni);
                if (why != null) { count("sni " + sni + " (" + why + ")", sni); return; }
                L.d("sni allowed: " + sni);
            }
        }
        try (Socket up = new Socket()) {
            up.connect(new InetSocketAddress(addr, port), 8000);
            up.setTcpNoDelay(true);
            OutputStream upOut = up.getOutputStream();
            if (first.length > 0) upOut.write(first);
            Thread back = new Thread(() -> pipe(up, c), "vanta-pipe");
            back.setDaemon(true);
            back.start();
            pipe(c, up);
            try { back.join(); } catch (InterruptedException ignored) { }
        }
    }

    /** Reads the first TLS record (up to 16 KB, 400 ms); returns whatever arrived. Fails open. */
    private static byte[] readClientHello(Socket c, InputStream in) throws IOException {
        byte[] buf = new byte[16 * 1024 + 5];
        int len = 0;
        c.setSoTimeout(400);
        try {
            while (len < buf.length) {
                int n = in.read(buf, len, buf.length - len);
                if (n <= 0) break;
                len += n;
                int need = Sni.recordLength(buf, len);
                if (need < 0 || len >= need) break; // not TLS, or the whole record is here
            }
        } catch (java.net.SocketTimeoutException ignored) {
            // partial hello: pass on what we have
        } finally {
            c.setSoTimeout(0);
        }
        return java.util.Arrays.copyOf(buf, len);
    }

    /** DNS over TCP from a strict app: answered by our filter, never forwarded raw. */
    private static void tcpDns(DataInputStream in, OutputStream out) throws IOException {
        while (true) {
            int len = in.readUnsignedShort();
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
     * connection per UDP flow. DNS to any server is filtered; QUIC to blocked IPs is dropped.
     */
    private void udp(Socket c, DataInputStream in, OutputStream out) throws IOException {
        try (DatagramSocket up = new DatagramSocket()) {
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
                String byIp = IpMap.check(dst.getHostAddress());
                if (byIp != null) { L.d("udp dropped to " + dst.getHostAddress() + " (" + byIp + ")"); continue; }
                up.send(new DatagramPacket(data, datlen, dst, port));
            }
        } catch (IOException ignored) {
        }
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
        byte[] b = new byte[16 * 1024];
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
