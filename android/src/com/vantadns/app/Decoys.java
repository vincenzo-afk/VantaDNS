package com.vantadns.app;

import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

/**
 * DNS query forgery (anti-profiling): with probability {@link #rate}, each real query that goes to
 * the network is accompanied by one decoy lookup for a popular site, picked uniformly at random
 * across categories. Decoys only ride along with real traffic while the radio is already awake,
 * so they never wake the phone. No spoofing: they are ordinary extra queries from this device.
 */
final class Decoys {
    static volatile boolean enabled;
    static volatile double rate = 0.15;
    static final AtomicLong sent = new AtomicLong(), real = new AtomicLong();

    // Unpredictable, so an observer cannot model which lookups are decoys.
    private static final Random rnd = new java.security.SecureRandom();
    private static final String[] POPULAR = {
            // news
            "bbc.com", "cnn.com", "nytimes.com", "theguardian.com", "reuters.com", "apnews.com", "aljazeera.com",
            "ndtv.com", "thehindu.com", "indianexpress.com", "hindustantimes.com", "washingtonpost.com",
            // shopping
            "amazon.com", "amazon.in", "flipkart.com", "ebay.com", "walmart.com", "etsy.com", "myntra.com",
            "ikea.com", "bestbuy.com", "target.com", "aliexpress.com", "meesho.com",
            // video / music
            "youtube.com", "netflix.com", "primevideo.com", "hotstar.com", "spotify.com", "twitch.tv",
            "vimeo.com", "soundcloud.com", "jiosaavn.com", "gaana.com",
            // social / chat
            "reddit.com", "x.com", "linkedin.com", "pinterest.com", "quora.com", "discord.com", "telegram.org",
            "tumblr.com", "medium.com",
            // tech / dev
            "github.com", "stackoverflow.com", "wikipedia.org", "mozilla.org", "apple.com", "microsoft.com",
            "android.com", "python.org", "npmjs.com", "developer.android.com", "theverge.com", "arstechnica.com",
            // travel / maps
            "booking.com", "airbnb.com", "tripadvisor.com", "makemytrip.com", "irctc.co.in", "uber.com",
            "expedia.com", "skyscanner.net",
            // sports / games
            "espn.com", "cricbuzz.com", "espncricinfo.com", "fifa.com", "nba.com", "chess.com", "steampowered.com",
            // finance
            "paypal.com", "zerodha.com", "groww.in", "moneycontrol.com", "bloomberg.com", "investing.com",
            "coinmarketcap.com", "wise.com",
            // health / food / weather
            "webmd.com", "mayoclinic.org", "healthline.com", "zomato.com", "swiggy.com", "allrecipes.com",
            "weather.com", "accuweather.com",
            // education / reference
            "coursera.org", "khanacademy.org", "udemy.com", "duolingo.com", "britannica.com", "nasa.gov",
            "imdb.com", "goodreads.com", "archive.org", "dictionary.com"};

    /** Called after a real query was sent upstream. */
    static void onRealQuery() {
        real.incrementAndGet();
        if (!enabled || Power.eco() || rnd.nextDouble() >= rate) return;
        sent.incrementAndGet();
        Resolver.sendDecoy(build(POPULAR[rnd.nextInt(POPULAR.length)]));
    }

    /** A/AAAA query (sometimes with www.) with a random ID, like a browser would send. */
    private static byte[] build(String domain) {
        String name = rnd.nextBoolean() ? "www." + domain : domain;
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(64);
        int id = rnd.nextInt(65536);
        b.write(id >> 8); b.write(id); b.write(1); b.write(0); // RD
        b.write(0); b.write(1); for (int i = 0; i < 6; i++) b.write(0);
        for (String label : name.split("[.]")) {
            b.write(label.length());
            b.write(label.getBytes(), 0, label.length());
        }
        b.write(0);
        b.write(0); b.write(rnd.nextInt(3) == 0 ? 28 : 1); // mostly A, some AAAA
        b.write(0); b.write(1);
        return b.toByteArray();
    }

    /** Extra queries as a percentage of real upstream queries. */
    static int overheadPercent() {
        long r = real.get();
        return r == 0 ? 0 : (int) (sent.get() * 100 / r);
    }
}
