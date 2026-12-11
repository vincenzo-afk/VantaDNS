package com.vantadns.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Local DNS-only VPN: the tunnel routes just a fake DNS server address, so normal app traffic never
 * enters it. Ad/tracker lookups are answered with 0.0.0.0 / ::, the rest are forwarded upstream
 * over encrypted DNS (DoH/DoT), so the ISP can't read them. Nothing is logged.
 *
 * Battery: the packet loop blocks in poll() with no timeout and is woken through a pipe for
 * stop/restart/pause, so an idle phone costs zero CPU wake-ups. Stats are flushed piggybacked on
 * real queries, never by a timer.
 */
public class BlockerService extends VpnService implements Runnable, Power.Listener {
    static { Resolver.configureHttp(); } // before any HTTP connection is made
    static final String ACTION_STOP = "stop", ACTION_RESTART = "restart", ACTION_RECHECK = "recheck";
    /** Android's "Block connections without VPN" (lockdown) was on when the tunnel was built. */
    static volatile boolean lockdown;
    private static final String DNS4 = "10.111.222.2";
    private static final String[] BYPASS = {"use-application-dns.net", "dns.google", "dns.google.com",
            "cloudflare-dns.com", "one.one.one.one", "dns.quad9.net", "doh.opendns.com", "dns.nextdns.io",
            "dns.adguard-dns.com", "doh.cleanbrowsing.org", "dns.mullvad.net", "chrome.cloudflare-dns.com",
            "mozilla.cloudflare-dns.com", "doh.dns.sb", "dns.twnic.tw", "doh.xfinity.com",
            "dns.cloudflare.com", "dns.adguard.com", "doh.mullvad.net", "dns.alidns.com", "doh.pub", "dot.pub",
            "dns9.quad9.net", "dns10.quad9.net", "dns11.quad9.net", "dns12.quad9.net", "dns.controld.com",
            "freedns.controld.com", "doh.360.cn", "dns.switch.ch", "doh.libredns.gr"};

    /** Well-known public resolvers. With capture on, their traffic is routed into the tunnel:
     *  plain DNS to them gets filtered, and anything else to them (DoH on 443, DoT on 853) is
     *  dropped, so apps fall back to the system resolver, which is us. Our own upstream traffic
     *  is excluded from the tunnel, so it still reaches these addresses. */
    private static final String[] HARDCODED_DNS = {"8.8.8.8", "8.8.4.4", "1.1.1.1", "1.0.0.1",
            "1.1.1.2", "1.0.0.2", "1.1.1.3", "1.0.0.3", "9.9.9.9", "149.112.112.112", "9.9.9.10",
            "9.9.9.11", "149.112.112.11", "208.67.222.222", "208.67.220.220", "208.67.222.123",
            "94.140.14.14", "94.140.15.15", "94.140.14.15", "185.228.168.9", "185.228.169.9",
            "76.76.19.19", "76.76.2.0", "64.6.64.6", "223.5.5.5", "223.6.6.6", "1.12.12.12",
            "120.53.53.53", "194.242.2.2", "45.90.28.0", "45.90.30.0", "77.88.8.8", "77.88.8.1",
            "8.26.56.26"};
    /** IPv6 resolvers (Jio/Airtel are IPv6-first). Packets to these are dropped, forcing fallback. */
    private static final String[] HARDCODED_DNS6 = {"2001:4860:4860::8888", "2001:4860:4860::8844",
            "2606:4700:4700::1111", "2606:4700:4700::1001", "2606:4700:4700::1112", "2606:4700:4700::1002",
            "2620:fe::fe", "2620:fe::9", "2620:119:35::35", "2620:119:53::53", "2a10:50c0::ad1:ff",
            "2a10:50c0::ad2:ff", "2400:3200::1", "2400:3200:baba::1", "2a07:e340::2", "2a07:a8c0::",
            "2a07:a8c1::"};
    private static final String CHANNEL = "status";
    private static final int NOTE_HOT = 20, NOTE_TUNNEL = 21;
    private static final long FLUSH_MS = 5 * 60_000;

    static volatile boolean running, thermalPaused;
    /** Apps covered by Smart battery mode in the current tunnel (0 = all apps are covered). */
    static volatile int smartCount;
    /** Smart mode is switched on but suspended because Android's VPN lockdown is enabled. */
    static volatile boolean smartLockdown;

    /** Smart mode: a newly installed ad-heavy app is added and the tunnel picks it up. */
    private final android.content.BroadcastReceiver packageAdded = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context c, Intent i) {
            if (i.getBooleanExtra(Intent.EXTRA_REPLACING, false) || i.getData() == null) return;
            String pkg = i.getData().getSchemeSpecificPart();
            if (SmartApps.enabled(c) && SmartApps.onInstalled(c, pkg)) {
                restartRequested = true;
                wake();
            }
        }
    };
    static final AtomicLong blocked = new AtomicLong(), total = new AtomicLong();

    private volatile ParcelFileDescriptor tun;
    private volatile boolean stopRequested, restartRequested, pendingStart;
    private volatile int lastStartId;
    private volatile long lastFlush;
    private Thread loop;
    private ExecutorService pool;
    private FileDescriptor wakeRead, wakeWrite;
    private StrictProxy strictProxy;
    private boolean strictNow;

    @Override
    public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_RECHECK.equals(action)) {
            // Sent when the app is opened: re-test settings that can change while we run.
            if (loop == null || stopRequested) { stopSelfResult(startId); return START_NOT_STICKY; }
            privateDnsBypass = detectPrivateDns(this);
            if (Build.VERSION.SDK_INT >= 29 && isLockdownEnabled() != lockdown) {
                L.i("VPN lockdown changed: rebuilding the tunnel");
                restartRequested = true;
                wake();
            }
            return START_STICKY;
        }
        lastStartId = startId;
        if (ACTION_STOP.equals(action)) {
            pendingStart = false;
            requestStop();
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        boolean wasStopping = stopRequested;
        stopRequested = false;
        if (loop == null) {
            loop = new Thread(this, "vanta-tun");
            loop.start();
        } else if (wasStopping) {
            // A start arrived while the previous loop is still shutting down: start a fresh loop
            // as soon as it has exited, instead of silently losing this start.
            pendingStart = true;
        } else if (ACTION_RESTART.equals(action)) {
            restartRequested = true; // the loop rebuilds the tunnel with the new settings
            wake();
        }
        return START_STICKY;
    }

    /** Ad-Strict needs the switch on, at least one chosen app, and the native tunnel library. */
    private boolean strictWanted() {
        android.content.SharedPreferences sp = getSharedPreferences("vanta", 0);
        return sp.getBoolean("strict", false) && !sp.getStringSet("strictApps", new HashSet<>()).isEmpty()
                && TunnelNative.load();
    }

    /**
     * Ad-Strict: full tunnel, but only for the chosen apps (addAllowedApplication), so Android
     * itself scopes it per app. Every other app is outside the VPN while Strict is on.
     */
    private ParcelFileDescriptor establishStrict() throws Exception {
        Builder b = new Builder().setSession("VantaDNS Ad-Strict")
                .setMtu(8500)
                .addAddress("198.18.0.1", 32)
                .addAddress("fc00::1", 128)
                .addRoute("0.0.0.0", 0)
                .addRoute("::", 0)
                .addDnsServer(DNS4)
                .setBlocking(false);
        int added = 0;
        for (String pkg : getSharedPreferences("vanta", 0).getStringSet("strictApps", new HashSet<>())) {
            try { b.addAllowedApplication(pkg); added++; } catch (Exception e) { L.w("strict app missing: " + pkg); }
        }
        if (added == 0) return null;
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false);
        return b.establish();
    }

    private void startStrict(ParcelFileDescriptor t) throws Exception {
        strictProxy = new StrictProxy();
        // App-private file (only this app's uid can read it): carries the per-session SOCKS
        // credentials so no other app on the device can use the local proxy.
        java.io.File conf = new java.io.File(getFilesDir(), "tunnel.yml");
        try (java.io.FileWriter w = new java.io.FileWriter(conf)) {
            w.write("tunnel:\n  mtu: 8500\n  ipv4: 198.18.0.1\n  ipv6: 'fc00::1'\n"
                    + "socks5:\n  port: " + strictProxy.port() + "\n  address: 127.0.0.1\n  udp: 'tcp'\n"
                    + "  username: '" + strictProxy.username() + "'\n"
                    + "  password: '" + strictProxy.password() + "'\n"
                    + "misc:\n  log-level: warn\n");
        }
        IpMap.clear();
        TunnelNative.TProxyStartService(conf.getAbsolutePath(), t.getFd());
        L.i("ad-strict tunnel established");
    }

    private void stopStrict() {
        try { TunnelNative.TProxyStopService(); } catch (Throwable ignored) { }
        if (strictProxy != null) strictProxy.close();
        strictProxy = null;
        new java.io.File(getFilesDir(), "tunnel.yml").delete(); // drop the session credentials
    }

    private ConnectivityManager.NetworkCallback netCallback;

    /** Re-warms encrypted DNS when the underlying network changes (Wi-Fi <-> mobile data). */
    private void watchNetwork() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            netCallback = new ConnectivityManager.NetworkCallback() {
                private android.net.Network current;
                @Override public void onAvailable(android.net.Network n) {
                    if (current != null && !current.equals(n)) Resolver.onNetworkChanged();
                    current = n;
                }
            };
            cm.registerDefaultNetworkCallback(netCallback); // VantaDNS itself is outside the VPN
        } catch (RuntimeException e) {
            netCallback = null;
        }
    }

    private void unwatchNetwork() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm != null && netCallback != null) cm.unregisterNetworkCallback(netCallback);
        } catch (RuntimeException ignored) {
        }
        netCallback = null;
    }

    /** Leak alerts name a domain and app: don't leave them in the shade after protection stops. */
    private void cancelLeakAlerts() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            for (android.service.notification.StatusBarNotification sb : nm.getActiveNotifications()) {
                int id = sb.getId();
                if (id >= NOTE_TUNNEL && id < NOTE_TUNNEL + 1000) nm.cancel(id);
            }
        } catch (RuntimeException ignored) {
        }
    }

    /**
     * Android "Private DNS" set to a hostname (strict DoT) sends lookups straight to that provider,
     * around the VPN's DNS, so VantaDNS cannot filter them. Detected so the UI can warn.
     */
    static volatile boolean privateDnsBypass;

    static boolean detectPrivateDns(android.content.Context ctx) {
        try {
            String mode = android.provider.Settings.Global.getString(ctx.getContentResolver(), "private_dns_mode");
            if ("hostname".equals(mode)) return true;
            if (Build.VERSION.SDK_INT >= 28) {
                ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
                if (cm != null) for (android.net.Network n : cm.getAllNetworks()) {
                    android.net.LinkProperties lp = cm.getLinkProperties(n);
                    if (lp != null && lp.isPrivateDnsActive() && lp.getPrivateDnsServerName() != null) return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    /** Wipes every in-memory structure that holds domain names, so nothing lingers after stop. */
    static void clearMemory() {
        QueryLog.clear();
        Resolver.clearCache();
        IpMap.clear();
        TunnelDetector.reset();
        Diag.reset();
        Resolver.resetDiagnostics();
    }

    /** Strict mode's packet work happens in native code; this thread just sleeps until woken. */
    private void waitForWake() {
        StructPollfd wakeFd = new StructPollfd();
        wakeFd.fd = wakeRead;
        wakeFd.events = (short) OsConstants.POLLIN;
        byte[] drain = new byte[64];
        try {
            while (!stopRequested && !restartRequested && !thermalPaused) {
                Os.poll(new StructPollfd[]{wakeFd}, -1);
                if ((wakeFd.revents & OsConstants.POLLIN) != 0) Os.read(wakeRead, drain, 0, drain.length);
            }
        } catch (Exception ignored) {
        }
    }

    private ParcelFileDescriptor establish() throws Exception {
        Builder b = new Builder().setSession("VantaDNS")
                .addAddress("10.111.222.1", 32)
                .addDnsServer(DNS4)
                .addRoute(DNS4, 32)
                .setBlocking(false);
        Set<String> bypass = getSharedPreferences("vanta", 0).getStringSet("bypassApps", new HashSet<>());
        smartCount = 0;
        // With Android's "Block connections without VPN" (lockdown), every app outside the VPN
        // has NO internet, so Smart mode's per-app scoping would cut off all other apps. In that
        // case cover every app instead.
        smartLockdown = lockdown;
        if (SmartApps.enabled(this) && !smartLockdown) {
            // Smart battery mode: only ad-heavy apps use the VPN; every other app's DNS goes
            // straight to the network, so VantaDNS sleeps while they are in use.
            for (String pkg : SmartApps.chosen(this)) {
                if (bypass.contains(pkg) || pkg.equals(getPackageName())) continue;
                try { b.addAllowedApplication(pkg); smartCount++; } catch (Exception ignored) { }
            }
            if (smartCount == 0) L.i("smart mode: no ad-heavy apps found, covering all apps");
        }
        if (smartCount == 0) {
            // Our own encrypted upstream traffic must not loop back into the tunnel.
            b.addDisallowedApplication(getPackageName()); // the VPN owner is exempt from lockdown
            if (!lockdown) {
                for (String pkg : bypass) {
                    try { b.addDisallowedApplication(pkg); } catch (Exception ignored) { }
                }
            }
        }
        if (getSharedPreferences("vanta", 0).getBoolean("capture", true)) {
            for (String ip : HARDCODED_DNS) b.addRoute(ip, 32);
            // An address is needed before IPv6 routes can be added; only these /128s use it.
            b.addAddress("fd00:7661:6e74::1", 128);
            for (String ip : HARDCODED_DNS6) b.addRoute(ip, 128);
        }
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false); // don't make Android treat Wi-Fi as metered
        return b.establish();
    }

    @Override
    public void run() {
        try {
            L.init(this);
            L.i("service start (strict wanted=" + strictWanted() + ")");
            MainActivity.applyPrefs(this);
            Blocklist.load(this);
            Resolver.init();
            Power.start(this, this);
            Resolver.warmUp();
            // Threads die after 30 s idle, so a quiet phone holds no worker threads at all.
            // Never run work on the packet-reading thread (the old CallerRunsPolicy did, so one slow
            // upstream answer froze every lookup on the phone): overflow is dropped and the app's
            // resolver simply retries.
            pool = Resolver.newBounded(48, 512);
            android.content.IntentFilter pf = new android.content.IntentFilter(Intent.ACTION_PACKAGE_ADDED);
            pf.addDataScheme("package");
            // System broadcast only; NOT_EXPORTED so no other app can spoof it.
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(packageAdded, pf, RECEIVER_NOT_EXPORTED);
            else registerReceiver(packageAdded, pf);
            watchNetwork();
            FileDescriptor[] pipe = Os.pipe();
            wakeRead = pipe[0];
            wakeWrite = pipe[1];
            byte[] buf = new byte[32767];
            while (!stopRequested) {
                if (thermalPaused) { waitWhilePaused(); continue; }
                // With lockdown ("Block connections without VPN"), every app outside the VPN loses
                // internet, so per-app scoping (Ad-Strict, Smart mode, skipped apps) would cut
                // other apps off. Cover all apps instead.
                lockdown = Build.VERSION.SDK_INT >= 29 && isLockdownEnabled();
                strictNow = strictWanted() && !lockdown;
                ParcelFileDescriptor t = null;
                if (strictNow) {
                    try {
                        t = establishStrict();
                    } catch (Exception e) {
                        L.w("ad-strict tunnel could not be established");
                    }
                    // None of the chosen apps exist any more, or the VPN refused: keep the phone
                    // protected in normal mode instead of silently stopping protection.
                    if (t == null) strictNow = false;
                }
                if (t == null) t = establish();
                if (t == null) break;
                strictActive = strictNow;
                privateDnsBypass = detectPrivateDns(this);
                if (privateDnsBypass) L.w("Private DNS (hostname) is on: lookups bypass the filter");
                tun = t;
                running = true;
                VantaWidget.refresh(this);
                if (strictNow) {
                    boolean started = false;
                    try {
                        startStrict(t);
                        started = true;
                    } catch (Throwable e) {
                        L.w("ad-strict engine failed to start; selected apps stay blocked until restart");
                        stopStrict();
                    }
                    // If the engine failed, the strict VPN stays up with nothing behind it, so the
                    // chosen apps are blocked (fail closed) rather than bypassing the filter.
                    waitForWake();
                    if (started) stopStrict();
                } else {
                    L.i("tunnel established (eco=" + Power.eco() + ")");
                    pump(t, buf);
                }
                running = false;
                try { t.close(); } catch (Exception ignored) { }
                tun = null;
                VantaWidget.refresh(this);
                if (!restartRequested && !thermalPaused) break;
                restartRequested = false;
            }
        } catch (Exception ignored) {
        } finally {
            running = false;
            strictActive = false;
            stopStrict();
            Power.stop(this);
            if (pool != null) pool.shutdownNow();
            closeTun();
            closeQuietly(wakeRead);
            closeQuietly(wakeWrite);
            try { unregisterReceiver(packageAdded); } catch (Exception ignored) { }
            unwatchNetwork();
            cancelLeakAlerts();
            clearMemory();
            Stats.flush(this);
            VantaWidget.refresh(this);
            L.i("service stopped");
            synchronized (this) {
                loop = null;
                if (pendingStart) {
                    pendingStart = false;
                    stopRequested = false;
                    loop = new Thread(this, "vanta-tun");
                    loop.start();
                } else if (stopRequested) {
                    stopSelfResult(lastStartId); // only if no newer start arrived meanwhile
                }
            }
        }
    }

    /** Reads packets until stop/restart/pause. Blocks with no timeout: zero wake-ups when idle. */
    private void pump(ParcelFileDescriptor t, byte[] buf) {
        FileInputStream in = new FileInputStream(t.getFileDescriptor());
        FileOutputStream out = new FileOutputStream(t.getFileDescriptor());
        StructPollfd tunFd = new StructPollfd(), wakeFd = new StructPollfd();
        tunFd.fd = t.getFileDescriptor();
        tunFd.events = (short) OsConstants.POLLIN;
        wakeFd.fd = wakeRead;
        wakeFd.events = (short) OsConstants.POLLIN;
        StructPollfd[] fds = {tunFd, wakeFd};
        byte[] drain = new byte[64];
        try {
            while (!stopRequested && !restartRequested && !thermalPaused) {
                Os.poll(fds, -1);
                if ((wakeFd.revents & OsConstants.POLLIN) != 0) Os.read(wakeRead, drain, 0, drain.length);
                if ((tunFd.revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) break;
                if ((tunFd.revents & OsConstants.POLLIN) == 0) continue;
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
    }

    private void wake() {
        FileDescriptor w = wakeWrite;
        if (w == null) return;
        try { Os.write(w, new byte[]{1}, 0, 1); } catch (Exception ignored) { }
    }

    private synchronized void waitWhilePaused() {
        while (thermalPaused && !stopRequested) {
            try { wait(); } catch (InterruptedException e) { return; }
        }
    }

    /** Power/heat changed: pause at critical temperature, resume once cooled. */
    @Override
    public void onPowerChanged() {
        if (!thermalPaused && Power.critical()) {
            L.w("critical temperature: pausing protection");
            thermalPaused = true;
            notifyHot(true);
            wake();
        } else if (thermalPaused && Power.cooled()) {
            L.i("cooled down: resuming protection");
            synchronized (this) { thermalPaused = false; notifyAll(); }
            notifyHot(false);
        }
        VantaWidget.refresh(this);
    }

    private void handle(byte[] p, FileOutputStream out) {
        // Only IPv4 UDP to port 53 reaches us, but check anyway.
        if ((p[0] >> 4) != 4 || p[9] != 17) return;
        int ihl = (p[0] & 0xf) * 4;
        if (p.length < ihl + 8 + 12 || u16(p, ihl + 2) != 53) return;
        byte[] q = new byte[p.length - ihl - 8];
        System.arraycopy(p, ihl + 8, q, 0, q.length);
        if (!Dns.isQuery(q)) return; // responses, odd opcodes, multi-question: dropped
        total.incrementAndGet();
        maybeFlush();
        String name = Dns.qname(q);
        if (name == null) { write(out, p, ihl, Dns.formErr(q)); return; } // never forward unparsed names
        if (isBypass(name)) {
            block(out, p, ihl, q, name, name, Dns.nxdomain(q));
            return;
        }
        String why = name == null ? null : Blocklist.why(name);
        if (why != null) {
            L.d("blocked (" + why + "): " + name);
            block(out, p, ihl, q, name, name, Dns.blockedReply(q));
            return;
        }
        String tunnel = name == null ? null : TunnelDetector.check(name);
        if (tunnel != null) {
            L.d("leak suspected: " + name + " (" + tunnel + ")" + (TunnelDetector.block ? " -> blocked" : ""));
            byte[] pkt = p;
            pool.execute(() -> onTunnelSuspected(pkt, ihl, name, tunnel));
            if (TunnelDetector.block) {
                block(out, p, ihl, q, name, name, Dns.nxdomain(q));
                return;
            }
        }
        pool.execute(() -> {
            byte[] r = Resolver.resolve(q);
            if (r == null) return;
            String bad = Blocklist.isUserAllowed(name) ? null : AnswerGuard.check(name, r);
            if (bad != null) {
                // Malicious-looking answer (e.g. DNS rebinding to a LAN address): never handed out.
                AnswerGuard.record(bad);
                QueryLog.add(name + " ⚠ " + bad, true);
                write(out, p, ihl, Dns.servFail(q));
                return;
            }
            String cloaked = cloakedTracker(name, r);
            if (cloaked != null) {
                blocked.incrementAndGet();
                QueryLog.add(name + " → " + cloaked, true);
                Stats.recordBlocked(cloaked);
                r = Dns.blockedReply(q);
            } else if (name != null) {
                QueryLog.add(name, false);
                L.d("resolved: " + name);
            }
            write(out, p, ihl, Dns.fitUdp(q, r)); // TC if bigger than the client accepts
        });
    }

    private void block(FileOutputStream out, byte[] p, int ihl, byte[] q, String name, String statName, byte[] reply) {
        blocked.incrementAndGet();
        QueryLog.add(name, true);
        Stats.recordBlocked(statName);
        write(out, p, ihl, reply);
    }

    static volatile boolean strictActive;

    static boolean isBypassHost(String n) {
        for (String b : BYPASS) if (n.equals(b) || n.endsWith("." + b)) return true;
        return false;
    }

    /**
     * Synchronous filter used by Ad-Strict's proxy for DNS from strict apps (any server, UDP or
     * TCP). Same rules as the packet path, plus it feeds the DNS-informed IP map.
     */
    static byte[] filterQuery(byte[] q) {
        if (!Dns.isQuery(q)) return null;
        total.incrementAndGet();
        String name = Dns.qname(q);
        if (name == null) return Dns.formErr(q);
        if (isBypass(name)) { strictBlock(name); return Dns.nxdomain(q); }
        String why = Blocklist.why(name);
        if (why != null) {
            // Never resolved upstream: a blocked name does not leave the phone.
            L.d("blocked (" + why + "): " + name);
            strictBlock(name);
            return Dns.blockedReply(q);
        }
        String tunnel = TunnelDetector.check(name);
        if (tunnel != null) {
            TunnelDetector.record(name, tunnel, "Ad-Strict app");
            if (TunnelDetector.block) { strictBlock(name); return Dns.nxdomain(q); }
        }
        int qtype = Dns.qtype(q);
        if (Diag.hideEchStrict && (qtype == Dns.TYPE_HTTPS || qtype == Dns.TYPE_SVCB)) {
            // ECH awareness: HTTPS/SVCB records carry the Encrypted ClientHello config. Without it
            // apps send a normal ClientHello, so Ad-Strict can still check the real host name.
            // (Not done in normal mode, where ECH keeps your browsing private from the network.)
            Diag.echHintsRemoved.incrementAndGet();
            return Dns.noData(q);
        }
        byte[] r = Resolver.resolve(q);
        if (r == null) return null;
        String bad = Blocklist.isUserAllowed(name) ? null : AnswerGuard.check(name, r);
        if (bad != null) {
            AnswerGuard.record(bad);
            QueryLog.add("[strict] " + name + " ⚠ " + bad, true);
            return Dns.servFail(q);
        }
        String cloaked = cloakedTracker(name, r);
        long ttl = Math.max(30, Math.min(3600, Dns.minTtl(r)));
        if (cloaked != null) {
            // These IPs came from an answer we already received for an allowed query name, so
            // learning them sends nothing extra upstream.
            for (Object[] a : Dns.addresses(r)) IpMap.markBlocked((String) a[0], cloaked, ttl);
            strictBlock(name + " \u2192 " + cloaked);
            Stats.recordBlocked(cloaked);
            return Dns.blockedReply(q);
        }
        for (Object[] a : Dns.addresses(r)) IpMap.markAllowed((String) a[0], ttl);
        QueryLog.add(name, false);
        return r;
    }

    private static void strictBlock(String name) {
        blocked.incrementAndGet();
        QueryLog.add(name, true);
        Stats.recordBlocked(name.split(" ")[0]);
    }

    /** Stats are flushed piggybacked on real traffic (at most every 5 minutes), never by a timer. */
    private void maybeFlush() {
        long now = System.currentTimeMillis();
        if (now - lastFlush < FLUSH_MS) return;
        lastFlush = now;
        pool.execute(() -> { Stats.flush(this); VantaWidget.refresh(this); });
    }

    /** Records the alert, names the app if Android can tell us, and notifies once per domain. */
    private void onTunnelSuspected(byte[] p, int ihl, String name, String reason) {
        String app = ownerApp(p, ihl);
        if (!TunnelDetector.record(name, reason, app)) return;
        NotificationManager nm = channel();
        if (nm == null) return;
        String base = TunnelDetector.baseDomain(name);
        // Lock screen / notification listeners only see this generic version.
        Notification publicNote = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("VantaDNS detected unusual DNS activity")
                .setContentText("Unlock to see details.")
                .build();
        Notification n = new Notification.Builder(this, CHANNEL)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicNote)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("Possible DNS data leak: " + base)
                .setContentText((app != null ? app + ": " : "") + reason)
                .setStyle(new Notification.BigTextStyle().bigText((app != null ? "App: " + app + "\n" : "")
                        + "Pattern: " + reason + "\n"
                        + (TunnelDetector.block ? "Blocked." : "Not blocked. Turn on blocking in VantaDNS if you don't trust it.")))
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build();
        try { nm.notify(NOTE_TUNNEL + Math.abs(base.hashCode() % 1000), n); } catch (SecurityException ignored) { }
    }

    /** Asks Android which app owns the UDP flow (VPN apps may do this on Android 10+). */
    private String ownerApp(byte[] p, int ihl) {
        if (Build.VERSION.SDK_INT < 29) return null;
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            InetSocketAddress local = new InetSocketAddress(
                    InetAddress.getByAddress(java.util.Arrays.copyOfRange(p, 12, 16)), u16(p, ihl));
            InetSocketAddress remote = new InetSocketAddress(
                    InetAddress.getByAddress(java.util.Arrays.copyOfRange(p, 16, 20)), u16(p, ihl + 2));
            int uid = cm.getConnectionOwnerUid(OsConstants.IPPROTO_UDP, local, remote);
            if (uid < 0) return null;
            String[] pkgs = getPackageManager().getPackagesForUid(uid);
            if (pkgs == null || pkgs.length == 0) return null;
            return getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(pkgs[0], 0)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void notifyHot(boolean hot) {
        NotificationManager nm = channel();
        if (nm == null) return;
        if (!hot) { nm.cancel(NOTE_HOT); return; }
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mark)
                .setContentTitle("VantaDNS paused: phone is very hot")
                .setContentText("Protection resumes automatically once it cools down.")
                .setOngoing(true)
                .build();
        try { nm.notify(NOTE_HOT, n); } catch (SecurityException ignored) { }
    }

    private NotificationManager channel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Alerts",
                NotificationManager.IMPORTANCE_DEFAULT));
        return nm;
    }

    /**
     * CNAME uncloaking: a first-party name (metrics.shop.com) can alias a tracker (shop.sc.omtrdc.net).
     * Returns the blocked target, or null. A user allow rule on the queried name wins.
     */
    private static String cloakedTracker(String name, byte[] reply) {
        if (!Resolver.uncloak) return null;
        java.util.List<String> chain = Dns.cnameTargets(reply);
        if (chain.isEmpty()) return null;
        if (Blocklist.isUserAllowed(name)) { L.d("cname chain ignored, user allowed: " + name); return null; }
        for (String target : chain) {
            String why = Blocklist.why(target);
            if (why != null) { L.d("cname blocked (" + why + "): " + name + " -> " + target); return target; }
        }
        L.d("cname chain clean: " + name + " -> " + chain);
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

    private static void closeQuietly(FileDescriptor fd) {
        if (fd != null) try { Os.close(fd); } catch (Exception ignored) { }
    }

    private void closeTun() {
        try { if (tun != null) tun.close(); } catch (Exception ignored) { }
        tun = null;
    }

    private void requestStop() {
        pendingStart = false; // a stop always wins over an earlier queued start
        stopRequested = true;
        synchronized (this) { notifyAll(); }
        wake();
    }

    @Override public void onRevoke() { requestStop(); stopSelf(); }
    @Override public void onDestroy() { requestStop(); super.onDestroy(); }
}
