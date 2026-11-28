package com.vantadns.app;

/** JNI bridge to hev-socks5-tunnel (built with PKGNAME=com/vantadns/app, CLSNAME=TunnelNative). */
final class TunnelNative {
    private static boolean loaded;

    static synchronized boolean load() {
        if (!loaded) {
            try {
                System.loadLibrary("hev-socks5-tunnel");
                loaded = true;
            } catch (Throwable t) {
                L.w("native tunnel unavailable: " + t);
            }
        }
        return loaded;
    }

    /** Runs the tun<->SOCKS5 bridge on its own native thread until stopped. */
    static native void TProxyStartService(String configPath, int fd);

    static native void TProxyStopService();

    static native long[] TProxyGetStats();
}
