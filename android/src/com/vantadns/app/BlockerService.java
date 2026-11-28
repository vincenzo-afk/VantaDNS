package com.vantadns.app;

import android.content.Intent;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Local DNS-only VPN: the tunnel routes just a fake DNS server address, so normal app traffic never
 * enters it. Ad/tracker lookups are answered with 0.0.0.0 / ::, the rest are forwarded upstream
 * over encrypted DNS (DoH/DoT), so the ISP can't read them. Nothing is logged.
 */
public class BlockerService extends VpnService implements Runnable {
    static final String ACTION_STOP = "stop", ACTION_RESTART = "restart";
    private static final String DNS4 = "10.111.222.2";
    private static final String[] BYPASS = {"use-application-dns.net", "dns.google", "dns.google.com",
            "cloudflare-dns.com", "one.one.one.one", "dns.quad9.net", "doh.opendns.com", "dns.nextdns.io",
            "dns.adguard-dns.com", "doh.cleanbrowsing.org", "dns.mullvad.net", "chrome.cloudflare-dns.com",
            "mozilla.cloudflare-dns.com", "doh.dns.sb", "dns.twnic.tw", "doh.xfinity.com"}; 

    /** Well-known public resolvers. With capture on, their traffic is routed into the tunnel:
     *  plain DNS to them gets filtered, and their DoH/DoT ports are cut so apps fall back to us. */
    private static final String[] HARDCODED_DNS = {"8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1",
            "9.9.9.9", "149.112.112.112", "208.67.222.222", "208.67.220.220", "94.140.14.14",
            "94.140.15.15", "185.228.168.9", "76.76.19.19", "64.6.64.6"};

    static volatile boolean running;
    static final AtomicLong blocked = new AtomicLong(), total = new AtomicLong();

    private volatile ParcelFileDescriptor tun;
    private volatile boolean stopRequested, restartRequested;
    private Thread loop;
    private ExecutorService pool;

    @Override
    public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopRequested = true;
            closeTun();
            stopSelf();
            return START_NOT_STICKY;
        }
        stopRequested = false;
        if (loop == null) {
            loop = new Thread(this, "vanta-tun");
            loop.start();
        } else if (ACTION_RESTART.equals(action)) {
            restartRequested = true; // the loop rebuilds the tunnel with the new settings
            closeTun();
        }
        return START_STICKY;
    }

    private ParcelFileDescriptor establish() throws Exception {
        Builder b = new Builder().setSession("VantaDNS")
                .addAddress("10.111.222.1", 32)
                .addDnsServer(DNS4)
                .addRoute(DNS4, 32)
                .setBlocking(false);
        // Our own encrypted upstream traffic must not loop back into the tunnel.
        b.addDisallowedApplication(getPackageName());
        for (String pkg : getSharedPreferences("vanta", 0).getStringSet("bypassApps", new HashSet<>())) {
            try { b.addDisallowedApplication(pkg); } catch (Exception ignored) { }
        }
        if (getSharedPreferences("vanta", 0).getBoolean("capture", true))
            for (String ip : HARDCODED_DNS) b.addRoute(ip, 32);
        return b.establish();
    }

    @Override
    public void run() {
        try {
            MainActivity.applyPrefs(this);
            Blocklist.load(this);
            Resolver.init();
            Resolver.warmUp();
            pool = Executors.newFixedThreadPool(8);
            byte[] buf = new byte[32767];
            while (!stopRequested) {
                ParcelFileDescriptor t = establish();
                if (t == null) break;
                tun = t;
                running = true;
                VantaWidget.refresh(this);
                FileInputStream in = new FileInputStream(t.getFileDescriptor());
                FileOutputStream out = new FileOutputStream(t.getFileDescriptor());
                StructPollfd pfd = new StructPollfd();
                pfd.fd = t.getFileDescriptor();
                pfd.events = (short) OsConstants.POLLIN;
                StructPollfd[] fds = {pfd};
                long lastFlush = System.currentTimeMillis();
                try {
                    while (!stopRequested && !restartRequested) {
                        if (System.currentTimeMillis() - lastFlush > 30_000) {
                            Stats.flush(this);
                            lastFlush = System.currentTimeMillis();
                        }
                        // Wake at least once a second so stop/restart requests are noticed.
                        if (Os.poll(fds, 1000) <= 0) continue;
                        if ((pfd.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) break;
                        try {
                            int len = in.read(buf);
                            if (len < 20) continue;
                            byte[] pkt = new byte[len];
                            System.arraycopy(buf, 0, pkt, 0, len);
                            handle(pkt, out);
                        } catch (java.io.IOException | RuntimeException e) {
                            // EAGAIN or a malformed packet: skip it, keep the tunnel up.
                        }
                    }
                } catch (Exception ignored) {
                }
                try { t.close(); } catch (Exception ignored) { }
                if (!restartRequested) break;
                restartRequested = false;
            }
        } catch (Exception ignored) {
        } finally {
            running = false;
            if (pool != null) pool.shutdownNow();
            closeTun();
            Stats.flush(this);
            VantaWidget.refresh(this);
            synchronized (this) { loop = null; }
            if (stopRequested) stopSelf();
        }
    }

    private void handle(byte[] p, FileOutputStream out) {
        // Only IPv4 UDP to port 53 reaches us, but check anyway.
        if ((p[0] >> 4) != 4 || p[9] != 17) return;
        int ihl = (p[0] & 0xf) * 4;
        if (p.length < ihl + 8 + 12 || u16(p, ihl + 2) != 53) return;
        byte[] q = new byte[p.length - ihl - 8];
        System.arraycopy(p, ihl + 8, q, 0, q.length);
        total.incrementAndGet();
        String name = Dns.qname(q);
        if (name != null && isBypass(name)) {
            blocked.incrementAndGet();
            QueryLog.add(name, true);
            Stats.recordBlocked(name);
            write(out, p, ihl, Dns.nxdomain(q));
            return;
        }
        if (name != null && Blocklist.isBlocked(name)) {
            blocked.incrementAndGet();
            QueryLog.add(name, true);
            Stats.recordBlocked(name);
            write(out, p, ihl, Dns.blockedReply(q));
            return;
        }
        pool.execute(() -> {
            byte[] r = Resolver.resolve(q);
            if (r == null) return;
            String cloaked = name == null ? null : cloakedTracker(name, r);
            if (cloaked != null) {
                blocked.incrementAndGet();
                QueryLog.add(name + " → " + cloaked, true);
                Stats.recordBlocked(cloaked);
                r = Dns.blockedReply(q);
            } else if (name != null) {
                QueryLog.add(name, false);
            }
            write(out, p, ihl, r);
        });
    }

    /**
     * CNAME uncloaking: a first-party name (metrics.shop.com) can alias a tracker (shop.sc.omtrdc.net).
     * Returns the blocked target, or null. A user allow rule on the queried name wins.
     */
    private static String cloakedTracker(String name, byte[] reply) {
        if (!Resolver.uncloak || Blocklist.isUserAllowed(name)) return null;
        for (String target : Dns.cnameTargets(reply)) if (Blocklist.isBlocked(target)) return target;
        return null;
    }

    /**
     * Bypass guard: kills apps' built-in DoH/DoT resolvers (and Firefox's canary domain) so every
     * lookup is forced through our filter instead of sneaking around it.
     */
    private static boolean isBypass(String n) {
        for (String b : BYPASS) if (n.equals(b) || n.endsWith("." + b)) return Resolver.bypassGuard;
        return false;
    }

    /** Wraps a DNS payload in an IPv4/UDP packet addressed back to the original sender. */
    private static void write(FileOutputStream out, byte[] req, int ihl, byte[] dns) {
        int len = 28 + dns.length;
        byte[] p = new byte[len];
        p[0] = 0x45; p[2] = (byte) (len >> 8); p[3] = (byte) len; p[8] = 64; p[9] = 17;
        System.arraycopy(req, 16, p, 12, 4); // src = original dst
        System.arraycopy(req, 12, p, 16, 4); // dst = original src
        int sum = 0;
        for (int i = 0; i < 20; i += 2) sum += u16(p, i);
        while ((sum >> 16) != 0) sum = (sum & 0xffff) + (sum >> 16);
        sum = ~sum;
        p[10] = (byte) (sum >> 8); p[11] = (byte) sum;
        p[20] = req[ihl + 2]; p[21] = req[ihl + 3]; // src port = 53
        p[22] = req[ihl]; p[23] = req[ihl + 1];     // dst port = client's
        p[24] = (byte) ((8 + dns.length) >> 8); p[25] = (byte) (8 + dns.length); // UDP checksum 0 = unused
        System.arraycopy(dns, 0, p, 28, dns.length);
        synchronized (out) {
            try { out.write(p); } catch (Exception ignored) { }
        }
    }

    private static int u16(byte[] b, int i) { return ((b[i] & 0xff) << 8) | (b[i + 1] & 0xff); }

    private void closeTun() {
        try { if (tun != null) tun.close(); } catch (Exception ignored) { }
        tun = null;
    }

    @Override public void onRevoke() { stopRequested = true; closeTun(); stopSelf(); }
    @Override public void onDestroy() { stopRequested = true; closeTun(); super.onDestroy(); }
}
