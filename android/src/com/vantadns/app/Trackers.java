package com.vantadns.app;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Tracker intelligence: built-in protection packs plus owner/category knowledge for blocked
 * domains. Pure Java (unit-tested).
 *
 * Packs (each can be switched off):
 * - Fingerprinting & session replay: device-fingerprinting services and screen/session recorders.
 *   Fraud-prevention fingerprinting used by banks and logins (ThreatMetrix, iovation, Arkose...) is
 *   deliberately NOT included, because blocking it breaks sign-in and payments.
 * - Telemetry: analytics, crash and usage-reporting SDKs and phone-maker telemetry endpoints.
 * - Cloaked trackers: services that hide behind a site's own domain through a CNAME (first-party
 *   tracking). Applied to CNAME targets by uncloaking, and directly.
 * - First-party tracking labels: dedicated collection subdomains such as smetrics.brand.com.
 *
 * Every entry also carries the company behind it, used to classify blocked lookups.
 */
final class Trackers {
    static final String FINGERPRINTING = "fingerprinting", SESSION_REPLAY = "session replay",
            TELEMETRY = "telemetry", CLOAKED = "cloaked tracker", FIRST_PARTY = "first-party tracker",
            YOUTUBE_ADS = "youtube ads", MAXIMUM = "maximum blocking";

    static volatile boolean fingerprinting = true, telemetry = true, firstParty = true, youtubeAds = true, maximum = true;

    /** suffix -> {category, company} */
    private static final Map<String, String[]> PACK = new HashMap<>();

    private static void add(String category, String company, String... suffixes) {
        for (String s : suffixes) PACK.put(s, new String[]{category, company});
    }

    static {
        // --- fingerprinting ---
        add(FINGERPRINTING, "FingerprintJS", "fpjs.io", "fpcdn.io", "fpapi.io", "openfpcdn.io", "fpnpmcdn.net");
        add(FINGERPRINTING, "51Degrees", "cloud.51degrees.com");
        // --- session replay / screen recording ---
        add(SESSION_REPLAY, "Contentsquare", "hotjar.com", "hotjar.io", "contentsquare.net", "clicktale.net", "heapanalytics.com");
        add(SESSION_REPLAY, "FullStory", "fullstory.com");
        add(SESSION_REPLAY, "Mouseflow", "mouseflow.com");
        add(SESSION_REPLAY, "Cisco", "smartlook.com", "smartlook.cloud");
        add(SESSION_REPLAY, "LogRocket", "logrocket.io", "lr-ingest.io", "lr-in.com", "lr-intake.com");
        add(SESSION_REPLAY, "Inspectlet", "inspectlet.com");
        add(SESSION_REPLAY, "Lucky Orange", "luckyorange.com", "luckyorange.net");
        add(SESSION_REPLAY, "Quantum Metric", "quantummetric.com");
        add(SESSION_REPLAY, "Medallia", "decibelinsight.net");
        add(SESSION_REPLAY, "Glassbox", "glassboxdigital.io", "sessioncam.com");
        add(SESSION_REPLAY, "Microsoft", "clarity.ms");
        add(SESSION_REPLAY, "UXCam", "uxcam.com");
        add(SESSION_REPLAY, "ServiceNow", "appsee.com");
        // --- telemetry: analytics, crash & usage SDKs ---
        add(TELEMETRY, "Amplitude", "api.amplitude.com", "api2.amplitude.com", "api.eu.amplitude.com");
        add(TELEMETRY, "Mixpanel", "api.mixpanel.com", "api-js.mixpanel.com", "decide.mixpanel.com");
        add(TELEMETRY, "Twilio Segment", "api.segment.io", "api.segment.com");
        add(TELEMETRY, "SmartBear", "sessions.bugsnag.com", "notify.bugsnag.com");
        add(TELEMETRY, "Google", "crashlytics.com", "crashlyticsreports-pa.googleapis.com",
                "firebaselogging-pa.googleapis.com");
        add(TELEMETRY, "Yahoo", "data.flurry.com");
        add(TELEMETRY, "Yandex", "report.appmetrica.yandex.net", "mc.yandex.ru");
        add(TELEMETRY, "Alibaba", "umeng.com");
        add(TELEMETRY, "New Relic", "mobile-collector.newrelic.com", "bam.nr-data.net");
        add(TELEMETRY, "Datadog", "browser-intake-datadoghq.com");
        add(TELEMETRY, "Cisco", "eum-appdynamics.com");
        add(TELEMETRY, "Tencent", "android.bugly.qq.com");
        add(TELEMETRY, "Microsoft", "in.appcenter.ms", "events.data.microsoft.com", "vortex.data.microsoft.com",
                "telemetry.microsoft.com");
        add(TELEMETRY, "Kochava", "control.kochava.com");
        add(TELEMETRY, "Singular", "sdk-api-v1.singular.net");
        // --- telemetry: phone makers ---
        add(TELEMETRY, "Xiaomi", "tracking.miui.com", "tracking.intl.miui.com", "data.mistat.xiaomi.com",
                "data.mistat.intl.xiaomi.com", "data.mistat.rus.xiaomi.com", "sdkconfig.ad.xiaomi.com",
                "sdkconfig.ad.intl.xiaomi.com", "api.ad.xiaomi.com", "globalapi.ad.xiaomi.com");
        add(TELEMETRY, "OPPO", "adx.ads.heytap.com", "data.ads.heytap.com");
        add(TELEMETRY, "OnePlus", "open.oneplus.net");
        add(TELEMETRY, "Samsung", "samsungads.com");
        add(TELEMETRY, "Huawei", "metrics.data.hicloud.com", "metrics1.data.hicloud.com",
                "metrics2.data.hicloud.com", "logservice.hicloud.com", "logservice1.hicloud.com");
        // --- YouTube ad delivery/measurement (not content: thumbnails, feed and video stay allowed) ---
        // s.youtube.com / video-stats: ad-impression and playback stats; imasdk: Google's video-ad SDK.
        // Side effect: watch history / "continue watching" may update less reliably.
        add(YOUTUBE_ADS, "Google", "s.youtube.com", "video-stats.l.google.com", "imasdk.googleapis.com");
        // --- Maximum blocking (3.1 style): Meta Audience Network ads in other apps use
        // graph.facebook.com; also blocks YouTube's image CDN and front-end alias. Side effect:
        // some Instagram posts / YouTube thumbnails may not load. Switchable.
        add(MAXIMUM, "Meta", "graph.facebook.com", "graph.instagram.com");
        add(MAXIMUM, "Google", "yt3.ggpht.com"); // never youtube-ui.l.google.com: CNAME of youtubei API, breaks the whole app
        // --- cloaked (CNAME) first-party tracking services ---
        add(CLOAKED, "Adobe", "omtrdc.net", "2o7.net", "edge.adobedc.net");
        add(CLOAKED, "Eulerian", "eulerian.net");
        add(CLOAKED, "Piano (AT Internet)", "at-o.net", "xiti.com");
        add(CLOAKED, "Keyade", "k.keyade.com");
        add(CLOAKED, "Criteo", "dnsdelegation.io", "storetail.io");
        add(CLOAKED, "Commanders Act", "tagcommander.com", "commander1.com");
        add(CLOAKED, "Wizaly", "wizaly.com");
        add(CLOAKED, "Mapp", "webtrekk.net", "wt-eu02.net");
        add(CLOAKED, "Oracle", "eloqua.com");
        add(CLOAKED, "Act-On", "actonservice.com");
        add(CLOAKED, "TraceDock", "tracedock.com");
        add(CLOAKED, "Ingenious Technologies", "affex.org");
    }

    /** Leftmost labels used only for first-party analytics collection endpoints. */
    private static final Set<String> FIRST_PARTY_LABELS = new HashSet<>(java.util.Arrays.asList(
            "smetrics", "sstats", "somni", "smetric", "adobemetrics", "sadobemetrics", "ssc"));

    private Trackers() { }

    /** Pack category if this exact suffix is in an enabled pack, else null. */
    static String packReason(String suffix) {
        String[] e = PACK.get(suffix);
        if (e == null) return null;
        switch (e[0]) {
            case FINGERPRINTING: case SESSION_REPLAY: return fingerprinting ? e[0] : null;
            case TELEMETRY: return telemetry ? e[0] : null;
            case YOUTUBE_ADS: return youtubeAds ? e[0] : null;
            case MAXIMUM: return maximum ? e[0] : null;
            default: return e[0]; // cloaked trackers: always (CNAME uncloaking can be turned off separately)
        }
    }

    /** True for collection subdomains like smetrics.brand.com (at least three labels). */
    static boolean firstPartyLabel(String domain) {
        if (!firstParty || domain == null) return false;
        int dot = domain.indexOf('.');
        if (dot <= 0 || domain.indexOf('.', dot + 1) < 0) return false;
        return FIRST_PARTY_LABELS.contains(domain.substring(0, dot));
    }

    /** {category, company} for the most specific known suffix of a domain, or null. */
    static String[] info(String domain) {
        if (domain == null) return null;
        for (int i = 0; i >= 0; ) {
            String[] e = PACK.get(i == 0 ? domain : domain.substring(i));
            if (e != null) return e;
            int dot = domain.indexOf('.', i);
            i = dot < 0 ? -1 : dot + 1;
        }
        return null;
    }

    /**
     * Human label for a blocked lookup: "Fingerprinting · FingerprintJS", "Ads & tracking · Google",
     * "First-party tracker". reason is Blocklist.why()'s answer.
     */
    static String describe(String domain, String reason) {
        String[] e = info(domain);
        String company = e != null ? e[1] : Stats.companyOf(domain);
        String category;
        if (e != null) category = e[0];
        else if (FIRST_PARTY.equals(reason)) category = FIRST_PARTY;
        else if ("mobile-ads".equals(reason)) category = "in-app ads";
        else if (reason != null && reason.startsWith("doh")) category = "DNS bypass";
        else category = "ads & tracking";
        String c = Character.toUpperCase(category.charAt(0)) + category.substring(1);
        return company != null ? c + " · " + company : c;
    }

    /** All pack suffixes (for tests). */
    static Set<String> allSuffixes() { return PACK.keySet(); }
}
