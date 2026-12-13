package com.vantadns.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.DateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

public class MainActivity extends Activity {
    static { Resolver.configureHttp(); } // before any HTTP connection is made
    private static final String REPO_URL = "https://github.com/vincenzo-afk/VantaDNS";
    private static final int BG = Color.parseColor("#08090A"), CARD = Color.parseColor("#111214"),
            CARD2 = Color.parseColor("#1A1C1F"), GREEN = Color.parseColor("#FFFFFF"),
            GREEN_DARK = Color.parseColor("#23252A"), RED = Color.parseColor("#F4F4F5"),
            TEXT = Color.parseColor("#F4F4F5"), MUTED = Color.parseColor("#8A8F98"),
            DIM = Color.parseColor("#5C6066"), OFF = Color.parseColor("#272A30");

    private float dp;
    private FrameLayout power;
    private PowerIcon powerIcon;
    private TextView powerLabel, status, profileInfo, listInfo, speedResult;
    private TextView statBlocked, statTotal, statCache, statSpeed;
    private final Button[] profileButtons = new Button[Resolver.PROFILES.length];
    private final ScrollView[] tabPages = new ScrollView[5];
    private final Button[] tabButtons = new Button[5];
    private int currentTab;
    private Button updateBtn, speedBtn, logFilter;
    private LinearLayout logBox, companyBox;
    private TextView insightText, decoyText, alertsText, ecoText, smartText, diagText;
    private long logVersion = -1;
    private boolean blockedOnly;
    private final Handler ui = new Handler();
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); ui.postDelayed(this, 1000); }
    };

    /** Copies saved settings into the resolver; called by the activity, service and boot receiver. */
    static void applyPrefs(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        int p;
        try { p = sp.getInt("profile", 1); } catch (ClassCastException e) { p = 1; }
        Resolver.profile = Math.max(0, Math.min(p, Resolver.PROFILES.length - 1));
        Resolver.bypassGuard = bool(sp, "guard", true);
        Resolver.prefetch = bool(sp, "prefetch", false);
        Resolver.uncloak = bool(sp, "uncloak", true);
        Decoys.enabled = bool(sp, "decoys", false);
        TunnelDetector.enabled = bool(sp, "tunnel", true);
        TunnelDetector.block = bool(sp, "tunnelBlock", false);
        Power.setForcedEco(bool(sp, "eco", false));
        Trackers.fingerprinting = bool(sp, "fp_block", true);
        Trackers.telemetry = bool(sp, "tele_block", true);
        Trackers.firstParty = bool(sp, "fpt_block", true);
        Trackers.youtubeAds = bool(sp, "yt_block", true);
        Trackers.maximum = bool(sp, "max_block", true);
        AnswerGuard.enabled = bool(sp, "rebind", true);
        Diag.hideEchStrict = bool(sp, "ech_strip", true);
        Resolver.singleUpstream = bool(sp, "single_dns", false);
    }

    /** Reads a boolean, tolerating a value of the wrong type left by an older/corrupt restore. */
    private static boolean bool(SharedPreferences sp, String key, boolean def) {
        try { return sp.getBoolean(key, def); } catch (ClassCastException e) { return def; }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        applyPrefs(this);
        Blocklist.loadRules(this);
        UpdateJob.schedule(this);
        DigestJob.schedule(this);
        new Thread(() -> { try { Blocklist.load(this); } catch (Exception ignored) { } }).start();
        dp = getResources().getDisplayMetrics().density;
        if (b != null) currentTab = b.getInt("tab", 0);

        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(BG);

        FrameLayout pages = new FrameLayout(this);
        LinearLayout homePage = pageContainer();
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setGravity(Gravity.CENTER);
        android.widget.ImageView logoView = new android.widget.ImageView(this);
        logoView.setImageResource(R.drawable.ic);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(px(34), px(34));
        llp.setMargins(0, 0, px(10), 0);
        brandRow.addView(logoView, llp);
        brandRow.addView(label("VantaDNS", 26, TEXT, true));
        homePage.addView(brandRow);
        TextView tag = label("Ad blocker  •  Privacy  •  Fast DNS", 13, DIM, false);
        tag.setGravity(Gravity.CENTER);
        homePage.addView(tag);
        homePage.addView(updateBanner());
        homePage.addView(hero());
        homePage.addView(statsGrid());
        homePage.addView(insightsCard());

        LinearLayout dnsPage = pageContainer();
        dnsPage.addView(label("DNS & Privacy", 22, TEXT, true));
        dnsPage.addView(resolverCard());
        dnsPage.addView(privacyCard());

        LinearLayout shieldPage = pageContainer();
        shieldPage.addView(label("Shield & Battery", 22, TEXT, true));
        shieldPage.addView(strictCard());
        shieldPage.addView(shieldCard());
        shieldPage.addView(advancedCard());
        shieldPage.addView(diagCard());
        shieldPage.addView(batteryCard());

        LinearLayout listsPage = pageContainer();
        listsPage.addView(label("Blocklists & Activity", 22, TEXT, true));
        listsPage.addView(categoriesCard());
        listsPage.addView(blocklistCard());
        listsPage.addView(logCard());

        LinearLayout morePage = pageContainer();
        morePage.addView(label("More", 22, TEXT, true));
        morePage.addView(settingsCard());
        TextView tip = label("For full coverage: Settings > Network > Private DNS > Off, and "
                + "Settings > VPN > VantaDNS > Always-on. Everything runs on your phone; nothing is logged.",
                12, DIM, false);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(px(8), px(16), px(8), 0);
        morePage.addView(tip);

        LinearLayout[] pageRoots = {homePage, dnsPage, shieldPage, listsPage, morePage};
        for (int i = 0; i < 5; i++) {
            ScrollView sv = new ScrollView(this);
            sv.setBackgroundColor(BG);
            sv.addView(pageRoots[i]);
            tabPages[i] = sv;
            pages.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        }
        shell.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(CARD);
        nav.setPadding(px(6), px(6), px(6), px(6));
        String[] tabNames = {"Home", "DNS", "Shield", "Lists", "More"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            Button tb = flatButton(tabNames[i]);
            tb.setTextSize(12);
            tb.setOnClickListener(v -> selectTab(idx));
            tabButtons[i] = tb;
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, px(40), 1);
            tlp.setMargins(px(3), 0, px(3), 0);
            nav.addView(tb, tlp);
        }
        shell.addView(nav, new LinearLayout.LayoutParams(-1, -2));

        // Android 15 draws apps edge-to-edge: keep content clear of the status and navigation bars.
        shell.setOnApplyWindowInsetsListener((v, in) -> {
            int top = in.getSystemWindowInsetTop() + px(14);
            for (LinearLayout pr : pageRoots) pr.setPadding(px(16), top, px(16), px(20));
            nav.setPadding(px(6), px(6), px(6), in.getSystemWindowInsetBottom() + px(6));
            return in;
        });
        setContentView(shell);
        selectTab(Math.min(currentTab, 4));
        // AppUpdater.checkOnLaunch runs from onResume, so it also fires when returning to the app.
    }

    private LinearLayout updateBanner;
    private TextView updateBannerText;

    /** Home-screen banner shown while a newer (required) version is available. */
    private View updateBanner() {
        updateBanner = card("Update available", null);
        updateBannerText = label("", 14, TEXT, false);
        updateBanner.addView(updateBannerText);
        Button go = actionButton("Update now");
        go.setOnClickListener(v -> {
            AppUpdater.ReleaseInfo info = AppUpdater.pending(this);
            if (info != null) AppUpdater.startDownload(this, info);
        });
        updateBanner.addView(go);
        updateBanner.setVisibility(View.GONE);
        return updateBanner;
    }

    void refreshUpdateBanner() {
        if (updateBanner == null) return;
        AppUpdater.ReleaseInfo info = AppUpdater.pending(this);
        if (info == null) {
            updateBanner.setVisibility(View.GONE);
        } else {
            updateBannerText.setText("Version " + info.version + " is ready (you have "
                    + AppUpdater.currentVersion(this) + "). Tap Update now — it takes about a minute.");
            updateBanner.setVisibility(View.VISIBLE);
        }
    }

    private LinearLayout pageContainer() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setPadding(px(16), px(20), px(16), px(20));
        return p;
    }

    private void selectTab(int idx) {
        currentTab = idx;
        for (int i = 0; i < 5; i++) {
            boolean sel = i == idx;
            tabPages[i].setVisibility(sel ? View.VISIBLE : View.GONE);
            tabButtons[i].setBackground(sel ? round(GREEN_DARK, 12) : null);
            tabButtons[i].setTextColor(sel ? GREEN : MUTED);
            tabButtons[i].setTypeface(sel ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
        }
        if (listInfo != null) refresh(); // the newly shown tab is up to date immediately
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", currentTab);
    }

    // ---- sections ---------------------------------------------------------------------------

    private View hero() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, px(24), 0, px(16));

        power = new FrameLayout(this);
        power.setClickable(true);
        power.setOnClickListener(v -> { if (BlockerService.running) stop(); else start(); });
        powerIcon = new PowerIcon(this);
        power.addView(powerIcon, new FrameLayout.LayoutParams(-1, -1));
        box.addView(power, new LinearLayout.LayoutParams(px(168), px(168)));

        powerLabel = label("", 20, TEXT, true);
        powerLabel.setGravity(Gravity.CENTER);
        powerLabel.setPadding(0, px(16), 0, 0);
        box.addView(powerLabel);
        status = label("", 13, MUTED, false);
        status.setOnClickListener(v -> {
            if (!BlockerService.privateDnsBypass) return;
            try { startActivity(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)); }
            catch (Exception e) { toast("Open Settings > Network > Private DNS and choose Off."); }
        });
        status.setGravity(Gravity.CENTER);
        box.addView(status);
        return box;
    }

    private View statsGrid() {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r1 = new LinearLayout(this), r2 = new LinearLayout(this);
        statBlocked = tile(r1, "Blocked");
        statTotal = tile(r1, "Lookups");
        statCache = tile(r2, "Instant (cache)");
        statSpeed = tile(r2, "Avg lookup");
        grid.addView(r1);
        grid.addView(r2);
        return grid;
    }

    private TextView tile(LinearLayout row, String name) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setBackground(round(CARD, 16));
        t.setPadding(px(14), px(12), px(14), px(12));
        TextView value = label("-", 22, TEXT, true);
        t.addView(value);
        t.addView(label(name, 12, MUTED, false));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
        lp.setMargins(px(4), px(4), px(4), px(4));
        row.addView(t, lp);
        return value;
    }

    private TextView strictInfo;

    private View strictCard() {
        LinearLayout c = card("Ad-Strict mode", "Full-tunnel blocking for chosen apps (e.g. games full of ads).");
        c.addView(switchRow("Ad-Strict", "strict", false,
                "Chosen apps get every layer: DNS, blocked-IP map, TLS SNI, forced DNS and DoT blocking. "
                        + "While on, ONLY the chosen apps go through VantaDNS; all other apps lose ad "
                        + "blocking until you turn it off. Uses more battery than normal mode.",
                this::confirmStrict));
        Button pick = actionButton("Choose Ad-Strict apps...");
        pick.setOnClickListener(v -> pickApps("Ad-Strict apps", "strictApps"));
        c.addView(pick);
        strictInfo = label("", 12, MUTED, false);
        c.addView(strictInfo);
        return c;
    }

    private final java.util.Map<String, Switch> switches = new java.util.HashMap<>();
    private boolean silentSwitch;
    private AlertDialog strictDialog, pickerDialog;
    private boolean pickerLoading;

    /** Sets a switch and its pref without firing its change handler (no restart, no dialog). */
    private void setSwitchSilently(String key, boolean on) {
        prefs().edit().putBoolean(key, on).apply();
        applyPrefs(this);
        Switch s = switches.get(key);
        if (s == null) return;
        silentSwitch = true;
        try { s.setChecked(on); } finally { silentSwitch = false; }
    }

    /**
     * Turning Ad-Strict on must be confirmed: it removes protection from every other app.
     * Only one confirmation can be open; rapid taps never stack dialogs or restarts.
     */
    private void confirmStrict() {
        if (!prefs().getBoolean("strict", false)) {
            if (strictDialog != null && strictDialog.isShowing()) strictDialog.dismiss();
            restartTunnel();
            return;
        }
        if (strictDialog != null && strictDialog.isShowing()) return;
        android.text.SpannableString title = new android.text.SpannableString("Turn on Ad-Strict?");
        title.setSpan(new android.text.style.ForegroundColorSpan(TEXT), 0, title.length(), 0);
        strictDialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Warning: Ad-Strict filters only selected apps. All other apps will temporarily "
                        + "lose ad blocking. Some apps also stitch ads directly into video streams, which "
                        + "cannot be blocked without breaking the app.")
                .setCancelable(false)
                .setPositiveButton("Turn on", (d, w) -> {
                    if (prefs().getStringSet("strictApps", new HashSet<>()).isEmpty()) {
                        toast("Choose the apps for Ad-Strict first.");
                        pickApps("Ad-Strict apps", "strictApps");
                    }
                    restartTunnel();
                })
                .setNegativeButton("Cancel", (d, w) -> setSwitchSilently("strict", false))
                .show();
    }

    private View shieldCard() {
        LinearLayout c = card("Anti-profiling & leak detection", null);
        c.addView(switchRow("Decoy queries", "decoys", false,
                "Mixes ~15% fake lookups for popular sites into your real ones, so your resolver "
                        + "can't build an accurate profile of what you use. Sent only alongside real lookups.", null));
        decoyText = label("", 12, DIM, false);
        c.addView(decoyText);
        c.addView(switchRow("Detect DNS data leaks", "tunnel", true,
                "Flags apps smuggling data out through DNS (long random subdomains, floods of lookups).", null));
        c.addView(switchRow("Block suspected leaks", "tunnelBlock", false,
                "Off: alert only. On: also block the lookup. Rarely, security apps look like this.", null));
        alertsText = label("", 12, MUTED, false);
        alertsText.setPadding(0, px(6), 0, 0);
        c.addView(alertsText);
        return c;
    }

    private Runnable clearAndRestart() { return () -> { Resolver.clearCache(); restartTunnel(); }; }

    private View advancedCard() {
        LinearLayout c = card("Advanced protection", "Extra layers on top of the blocklists.");
        c.addView(switchRow("Block fingerprinting & session replay", "fp_block", true,
                "Device-fingerprinting services (FingerprintJS...) and screen recorders that replay what "
                        + "you tap and type (Hotjar, FullStory, Clarity...). Bank/login fraud checks are left "
                        + "alone so sign-ins keep working.", clearAndRestart()));
        c.addView(switchRow("Block telemetry", "tele_block", true,
                "Usage, analytics and crash-reporting SDKs inside apps (Amplitude, Mixpanel, Bugsnag, "
                        + "Crashlytics...) and phone-maker telemetry (Xiaomi, OPPO, Huawei...).", clearAndRestart()));
        c.addView(switchRow("Maximum blocking (3.1 style)", "max_block", true,
                "Also blocks Meta Audience Network (ads inside many apps and games) and YouTube's "
                        + "image servers. Blocks the most ads, but some Instagram posts and YouTube "
                        + "thumbnails may not load. Turn off if that bothers you.", clearAndRestart()));
        c.addView(switchRow("Extra YouTube ad blocking", "yt_block", true,
                "Blocks YouTube's ad-measurement and video-ad SDK servers. Thumbnails, feed and videos "
                        + "keep working; watch history may update less reliably. Some YouTube video ads "
                        + "come from the same servers as the videos and can't be blocked by DNS.",
                clearAndRestart()));
        c.addView(switchRow("Detect first-party trackers", "fpt_block", true,
                "Catches trackers disguised as part of the site itself: collection subdomains like "
                        + "smetrics.brand.com and known trackers hiding behind a site's own name (CNAME).",
                clearAndRestart()));
        c.addView(switchRow("Block malicious DNS answers", "rebind", true,
                "Refuses answers that point a public website at devices on your own network (DNS "
                        + "rebinding) and abnormal answer chains. Local names like .local still work.",
                clearAndRestart()));
        c.addView(switchRow("Hide ECH hints in Ad-Strict", "ech_strip", true,
                "Encrypted ClientHello hides which site an app connects to. In Ad-Strict apps only, "
                        + "VantaDNS withholds ECH hints so the real site name can still be checked. "
                        + "Normal mode keeps ECH for your privacy.", clearAndRestart()));
        c.addView(switchRow("Use one DNS provider only", "single_dns", false,
                "Fewer third parties: only the main provider of your resolver choice ever sees your "
                        + "lookups, with no backup provider. If it is down, lookups fail instead.",
                clearAndRestart()));
        return c;
    }

    private View diagCard() {
        LinearLayout c = card("Privacy diagnostics", "What VantaDNS itself does on the network, this session.");
        diagText = label("", 12, DIM, false);
        diagText.setTypeface(Typeface.MONOSPACE);
        c.addView(diagText);
        return c;
    }

    private View batteryCard() {
        LinearLayout c = card("Battery & heat", null);
        c.addView(switchRow("Smart battery mode", "smart", false,
                "VantaDNS works only inside ad-heavy apps (games, social, video, music, news, browsers) "
                        + "and rests the rest of the time: other apps never wake it, so it uses almost no "
                        + "battery and doesn't heat the phone. New ad-heavy apps are added automatically.",
                this::restartTunnel));
        Button smartPick = actionButton("Choose protected apps...");
        smartPick.setOnClickListener(v -> pickApps("Apps VantaDNS protects", SmartApps.KEY));
        c.addView(smartPick);
        smartText = label("", 12, MUTED, false);
        c.addView(smartText);
        c.addView(switchRow("Always use eco mode", "eco", false,
                "Eco turns off decoys, prefetch and parallel requests. It switches on by itself with "
                        + "battery saver, low battery or a hot phone. If the phone gets critically hot, "
                        + "protection pauses and resumes once it cools.", null));
        ecoText = label("", 12, MUTED, false);
        c.addView(ecoText);
        return c;
    }

    private View insightsCard() {
        LinearLayout c = card("Insights", "Who was tracking you this week.");
        insightText = label("", 14, TEXT, false);
        c.addView(insightText);
        companyBox = new LinearLayout(this);
        companyBox.setOrientation(LinearLayout.VERTICAL);
        companyBox.setPadding(0, px(8), 0, 0);
        c.addView(companyBox);
        return c;
    }

    /** One "Google  412" row with a proportional bar. */
    private View companyRow(String name, long n, long max) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, px(4), 0, px(4));
        LinearLayout top = new LinearLayout(this);
        top.addView(label(name, 13, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(label(String.format("%,d", n), 13, MUTED, false));
        row.addView(top);
        LinearLayout track = new LinearLayout(this);
        track.setBackground(round(CARD2, 3));
        View bar = new View(this);
        bar.setBackground(round(GREEN, 3));
        float w = Math.max(0.02f, n / (float) max);
        track.addView(bar, new LinearLayout.LayoutParams(0, px(6), w));
        track.addView(new View(this), new LinearLayout.LayoutParams(0, px(6), 1 - w));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, px(6));
        tp.setMargins(0, px(4), 0, 0);
        row.addView(track, tp);
        return row;
    }

    private View settingsCard() {
        LinearLayout c = card("More", "VantaDNS v" + AppUpdater.currentVersion(this));
        c.addView(switchRow("CNAME uncloaking", "uncloak", true,
                "Catches trackers hiding behind first-party names (metrics.site.com → tracker).", null));
        c.addView(switchRow("Auto-update blocklists weekly", "list_auto", false,
                "Downloads fresh lists weekly from the list publisher's CDN, on Wi-Fi or mobile data (a few MB). Off by default so the app "
                        + "makes no connections of its own; you can still update manually.", null));
        c.addView(switchRow("Weekly digest notification", "digest", true,
                "A short weekly summary of what was blocked.", this::askNotificationPermission));
        if (BuildFlags.UPDATER_ENABLED) {
            c.addView(label("Updates are required: VantaDNS checks GitHub for a new version when you open "
                    + "it and about twice a day, and asks you to install it. Only the version is compared; "
                    + "nothing about you is sent.", 12, DIM, false));
        }
        Button appUpdate = actionButton("Check for app update");
        appUpdate.setOnClickListener(v -> {
            if (!BuildFlags.UPDATER_ENABLED) {
                openPlayStore();
                return;
            }
            appUpdate.setEnabled(false);
            appUpdate.setText("Checking for update...");
            AppUpdater.checkManual(this, () -> {
                appUpdate.setEnabled(true);
                appUpdate.setText("Check for app update");
            });
        });
        c.addView(appUpdate);
        Button backup = actionButton("Back up settings to a file");
        backup.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "vantadns-backup.json"), REQ_BACKUP));
        c.addView(backup);
        Button restore = actionButton("Restore settings from a file");
        restore.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE));
        c.addView(restore);
        Button about = actionButton("Privacy & open source");
        about.setOnClickListener(v -> showTransparency());
        c.addView(about);
        Button licenses = actionButton("Third-party licenses");
        licenses.setOnClickListener(v -> Legal.showLicenses(this));
        c.addView(licenses);
        Button starRepo = actionButton("Star the repo");
        starRepo.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(REPO_URL)));
            } catch (android.content.ActivityNotFoundException e) {
                toast("No browser app found");
            }
        });
        c.addView(starRepo);
        return c;
    }

    private void openPlayStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("market://details?id=" + getPackageName())));
        } catch (android.content.ActivityNotFoundException e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://play.google.com/store/apps/details?id=" + getPackageName())));
            } catch (android.content.ActivityNotFoundException e2) {
                toast("No app store or browser found");
            }
        }
    }

    private void askNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && prefs().getBoolean("digest", true)
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
    }

    private void showTransparency() {
        TextView t = label("We log nothing.\n\n"
                + "• Every lookup is filtered on your phone. There is no VantaDNS server; nothing is sent to us.\n"
                + "• Allowed lookups go encrypted (DoH/DoT) straight to the resolver you pick: "
                + "Cloudflare, Google or Quad9.\n"
                + "• The live log lives in memory only (last 60 lookups) and is gone when protection stops.\n"
                + "• Stats are just counters per week and per tracker company. No sites, no times.\n"
                + "• Internet is used only for DNS and blocklist downloads from jsDelivr (HaGeZi lists)"
                + (BuildFlags.UPDATER_ENABLED
                        ? ", and, if you leave 'Check for app updates' on, a version check against GitHub (api.github.com) and the update download from GitHub.\n"
                        : ".\n")
                + "• No analytics, no ads, no accounts, no third-party SDKs.\n\n"
                + "Permissions: VPN (sees DNS lookups only, not your traffic), Internet, notifications "
                + "(weekly digest" + (BuildFlags.UPDATER_ENABLED ? " & update alerts" : "") + "), start at boot"
                + (BuildFlags.UPDATER_ENABLED
                        ? ", install permission (only used when you tap Update, to install a new VantaDNS from GitHub. Android always asks you to confirm)."
                        : ".")
                + "\n\n"
                + "Disclaimer: Provided \"as is\" without warranty. Blocking ads and trackers may break "
                + "some apps, and VantaDNS is not a security guarantee.\n\n"
                + "Contact: " + Legal.CONTACT_EMAIL + "\n"
                + "Do not trust us, check the code:\ngithub.com/vincenzo-afk/VantaDNS (MIT license)", 14, TEXT, false);
        t.setPadding(px(22), px(16), px(22), px(8));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(CARD);
        sv.addView(t);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Privacy & open source")
                .setView(sv)
                .setPositiveButton("View source", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/vincenzo-afk/VantaDNS"))))
                .setNegativeButton("Close", null)
                .show();
    }

    /** Settings worth carrying to another phone: no stats, no list bookkeeping. */
    private static boolean backupKey(String k) {
        return !(k.startsWith("wk_") || k.startsWith("mo_") || k.startsWith("lines_")
                || k.startsWith("upd_") || k.equals("updated") || k.equals("on"));
    }

    private static final int BACKUP_VERSION = 1, MAX_RULES = 10_000, MAX_BACKUP_CHARS = 2_000_000;

    /** JSON backup settings -> plain map (arrays as lists) for BackupValidator. */
    static java.util.Map<String, Object> backupValues(org.json.JSONObject settings) throws Exception {
        java.util.Map<String, Object> raw = new java.util.HashMap<>();
        for (java.util.Iterator<String> it = settings.keys(); it.hasNext(); ) {
            String k = it.next();
            Object v = settings.get(k);
            if (v instanceof org.json.JSONArray) {
                org.json.JSONArray a = (org.json.JSONArray) v;
                if (a.length() > BackupValidator.MAX_ENTRIES) throw new Exception(k + " has too many entries");
                java.util.List<Object> list = new java.util.ArrayList<>(a.length());
                for (int i = 0; i < a.length(); i++) list.add(a.get(i));
                v = list;
            }
            raw.put(k, v);
        }
        Set<String> cats = new HashSet<>();
        for (String[] c : Blocklist.CATEGORIES) cats.add(c[0]);
        try {
            return BackupValidator.validate(raw, cats, Resolver.PROFILES.length);
        } catch (IllegalArgumentException e) {
            throw new Exception(e.getMessage());
        }
    }

    private void backup(android.net.Uri uri) throws Exception {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("app", "VantaDNS").put("version", BACKUP_VERSION);
        org.json.JSONObject settings = new org.json.JSONObject();
        for (java.util.Map.Entry<String, ?> e : prefs().getAll().entrySet()) {
            if (!backupKey(e.getKey())) continue;
            Object v = e.getValue();
            settings.put(e.getKey(), v instanceof Set ? new org.json.JSONArray((Set<?>) v) : v);
        }
        root.put("settings", settings);
        try (java.io.OutputStream o = getContentResolver().openOutputStream(uri)) {
            o.write(root.toString(2).getBytes("UTF-8"));
        }
    }

    /** Reads and fully validates a backup; safe to call off the UI thread (no UI, no writes). */
    private java.util.Map<String, Object> readBackup(android.net.Uri uri) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                getContentResolver().openInputStream(uri), "UTF-8"))) {
            char[] buf = new char[8192];
            for (int n; (n = r.read(buf)) > 0; ) {
                sb.append(buf, 0, n);
                if (sb.length() > MAX_BACKUP_CHARS) throw new Exception("file too large");
            }
        }
        org.json.JSONObject root = new org.json.JSONObject(sb.toString());
        if (!"VantaDNS".equals(root.optString("app"))) throw new Exception("not a VantaDNS backup");
        int version = root.optInt("version", -1);
        if (version < 1 || version > BACKUP_VERSION)
            throw new Exception("unsupported backup version " + version);
        org.json.JSONObject settings = root.getJSONObject("settings");
        // Validate EVERYTHING first; nothing is written unless the whole file is acceptable.
        return backupValues(settings);
    }

    /** Commits a validated backup and applies it (UI thread). */
    private void applyBackup(java.util.Map<String, Object> ok) {
        SharedPreferences.Editor ed = prefs().edit();
        for (java.util.Map.Entry<String, Object> e : ok.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean) ed.putBoolean(e.getKey(), (Boolean) v);
            else if (v instanceof Integer) ed.putInt(e.getKey(), (Integer) v);
            else {
                @SuppressWarnings("unchecked") Set<String> s = (Set<String>) v;
                ed.putStringSet(e.getKey(), s);
            }
        }
        ed.commit();
        L.i("settings restored (" + ok.size() + " keys)");
        applyPrefs(this);
        Blocklist.loadRules(this);
        Resolver.clearCache();
        restartTunnel();
        recreate(); // redraw switches with the restored values
    }

    private View resolverCard() {
        LinearLayout c = card("Encrypted resolver", "Your ISP can't see or change your lookups.");
        LinearLayout seg = new LinearLayout(this);
        seg.setBackground(round(CARD2, 12));
        seg.setPadding(px(4), px(4), px(4), px(4));
        for (int i = 0; i < profileButtons.length; i++) {
            final int idx = i;
            Button pb = flatButton(Resolver.PROFILES[i]);
            pb.setOnClickListener(v -> {
                prefs().edit().putInt("profile", idx).apply();
                applyPrefs(this);
                Resolver.clearCache();
                Resolver.warmUp();
                refresh();
            });
            seg.addView(pb, new LinearLayout.LayoutParams(0, px(42), 1));
            profileButtons[i] = pb;
        }
        c.addView(seg);
        profileInfo = label("", 12, MUTED, false);
        profileInfo.setPadding(px(2), px(8), px(2), px(4));
        c.addView(profileInfo);
        c.addView(switchRow("Prefetch popular sites", "prefetch", false,
                "Refreshes cached answers before they expire so sites open instantly.", null));
        speedBtn = actionButton("Run speed test");
        speedBtn.setOnClickListener(v -> speedTest());
        c.addView(speedBtn);
        speedResult = label("", 12, MUTED, false);
        speedResult.setTypeface(Typeface.MONOSPACE);
        c.addView(speedResult);
        return c;
    }

    private View privacyCard() {
        LinearLayout c = card("Privacy & security", null);
        c.addView(switchRow("Block hidden DNS bypass", "guard", true,
                "Stops Chrome, Firefox and apps sneaking around the filter with their own DNS.", null));
        c.addView(switchRow("Capture hardcoded DNS", "capture", true,
                "Filters apps that talk to 8.8.8.8, 1.1.1.1 & co. directly.", this::restartTunnel));
        Button apps = actionButton("Apps that skip the filter...");
        apps.setOnClickListener(v -> pickBypassApps());
        c.addView(apps);
        return c;
    }

    private View categoriesCard() {
        LinearLayout c = card("Block categories", "Lists download the first time you switch them on.");
        for (String[] cat : Blocklist.CATEGORIES)
            c.addView(switchRow(cat[1], cat[0], false, null, () -> setCategory(cat[0], cat[1])));
        return c;
    }

    private View blocklistCard() {
        LinearLayout c = card("Blocklist", null);
        listInfo = label("", 13, MUTED, false);
        c.addView(listInfo);
        updateBtn = actionButton("Update now");
        updateBtn.setOnClickListener(v -> updateLists());
        c.addView(updateBtn);
        Button clear = actionButton("Reset my allow/block rules");
        clear.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Remove all " + Blocklist.ruleCount() + " custom rules?")
                .setPositiveButton("Reset", (d, w) -> { Blocklist.clearRules(this); refresh(); })
                .setNegativeButton("Cancel", null).show());
        c.addView(clear);
        TextView credits = label("Lists: HaGeZi (GPL-3.0), StevenBlack (MIT), AdGuard DNS filter (GPL-3.0). "
                + "Sources: github.com/hagezi/dns-blocklists, github.com/StevenBlack/hosts, "
                + "github.com/AdguardTeam/AdGuardSDNSFilter", 11, DIM, false);
        credits.setPadding(0, px(10), 0, 0);
        c.addView(credits);
        return c;
    }

    private View logCard() {
        LinearLayout c = card("Live activity", "Tap a domain to allow or block it.");
        logFilter = actionButton("Showing: all");
        logFilter.setOnClickListener(v -> {
            blockedOnly = !blockedOnly;
            logFilter.setText(blockedOnly ? "Showing: blocked only" : "Showing: all");
            logVersion = -1;
            refreshLog();
        });
        c.addView(logFilter);
        logBox = new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        c.addView(logBox);
        return c;
    }

    // ---- building blocks --------------------------------------------------------------------

    private SharedPreferences prefs() { return getSharedPreferences("vanta", 0); }

    private int px(int v) { return (int) (v * dp); }

    private TextView label(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private LinearLayout card(String title, String subtitle) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = round(CARD, 18);
        cardBg.setStroke(px(1), Color.parseColor("#1F2126"));
        c.setBackground(cardBg);
        c.setPadding(px(16), px(14), px(16), px(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(px(4), px(12), px(4), 0);
        c.setLayoutParams(lp);
        c.addView(label(title, 16, TEXT, true));
        if (subtitle != null) {
            TextView s = label(subtitle, 12, MUTED, false);
            s.setPadding(0, px(2), 0, px(10));
            c.addView(s);
        } else {
            c.addView(new View(this), new LinearLayout.LayoutParams(1, px(8)));
        }
        return c;
    }

    private Button flatButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(TEXT);
        b.setTextSize(14);
        b.setStateListAnimator(null);
        b.setPadding(0, 0, 0, 0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        return b;
    }

    private Button actionButton(String text) {
        Button b = flatButton(text);
        b.setBackground(round(CARD2, 12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, px(44));
        lp.setMargins(0, px(8), 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    /** A switch bound to a pref; onChange (if any) runs after the pref is saved. */
    private View switchRow(String title, String key, boolean def, String help, Runnable onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, px(6), 0, px(6));
        Switch s = new Switch(this);
        s.setText(title);
        s.setTextColor(TEXT);
        s.setTextSize(15);
        s.setChecked(prefs().getBoolean(key, def));
        s.setOnCheckedChangeListener((v, on) -> {
            if (silentSwitch) return; // programmatic reset, not a user change
            prefs().edit().putBoolean(key, on).apply();
            applyPrefs(this);
            if (onChange != null) onChange.run();
        });
        switches.put(key, s);
        row.addView(s);
        if (help != null) row.addView(label(help, 12, MUTED, false));
        return row;
    }

    private GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(px(radiusDp));
        g.setColor(color);
        return g;
    }

    // ---- actions ----------------------------------------------------------------------------

    /**
     * Restarts the tunnel to apply settings. Coalesced: several quick changes (or repeated taps)
     * cause one restart 400 ms after the last one, instead of a pile of tunnel restarts.
     */
    private void restartTunnel() {
        ui.removeCallbacks(doRestart);
        ui.postDelayed(doRestart, 400);
    }

    private final Runnable doRestart = () -> {
        if (BlockerService.running)
            startService(new Intent(this, BlockerService.class).setAction(BlockerService.ACTION_RESTART));
    };

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }

    private void background(Runnable r) { new Thread(r).start(); }

    private void speedTest() {
        speedBtn.setEnabled(false);
        speedBtn.setText("Testing...");
        background(() -> {
            String report = Resolver.speedTest();
            runOnUiThread(() -> {
                speedBtn.setEnabled(true);
                speedBtn.setText("Run speed test");
                speedResult.setText(report);
            });
        });
    }

    private void setCategory(String key, String name) {
        boolean on = prefs().getBoolean(key, false);
        if (on) toast("Downloading list...");
        background(() -> {
            String msg;
            try {
                Blocklist.setCategory(this, key, on);
                msg = String.format("%s %s - %,d domains blocked", name, on ? "on" : "off", Blocklist.size());
            } catch (Exception e) {
                prefs().edit().putBoolean(key, false).apply();
                msg = "Could not download list: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> toast(m));
        });
    }

    /** Multi-select of launchable apps; chosen apps skip the tunnel entirely (e.g. banking apps). */
    private void pickBypassApps() { pickApps("Apps that skip the filter", "bypassApps"); }

    /**
     * App picker. Loading every installed app's label is slow on phones with many apps, so it runs
     * off the UI thread (the screen no longer freezes) and only one picker can be open or loading.
     */
    private void pickApps(String title, String prefKey) {
        if (pickerLoading || (pickerDialog != null && pickerDialog.isShowing())) return;
        pickerLoading = true;
        Toast loading = Toast.makeText(this, "Loading apps...", Toast.LENGTH_SHORT);
        loading.show();
        background(() -> {
            if (SmartApps.KEY.equals(prefKey)) SmartApps.chosen(this); // fill the automatic picks first
            PackageManager pm = getPackageManager();
            TreeMap<String, String> byLabel = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            try {
                List<ResolveInfo> found = pm.queryIntentActivities(
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
                for (ResolveInfo r : found) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(getPackageName())) continue;
                    String label = String.valueOf(r.loadLabel(pm));
                    // Two apps can share a label: keep both by disambiguating with the package.
                    byLabel.put(byLabel.containsKey(label) ? label + " (" + pkg + ")" : label, pkg);
                }
            } catch (RuntimeException ignored) {
            }
            runOnUiThread(() -> {
                pickerLoading = false;
                loading.cancel();
                if (isFinishing() || isDestroyed()) return;
                String[] labels = byLabel.keySet().toArray(new String[0]);
                String[] pkgs = byLabel.values().toArray(new String[0]);
                Set<String> chosen = new HashSet<>(prefs().getStringSet(prefKey, new HashSet<>()));
                Set<String> before = new HashSet<>(chosen);
                boolean[] checked = new boolean[pkgs.length];
                for (int i = 0; i < pkgs.length; i++) checked[i] = chosen.contains(pkgs[i]);
                pickerDialog = new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setMultiChoiceItems(labels, checked, (d, i, on) -> {
                            if (on) chosen.add(pkgs[i]); else chosen.remove(pkgs[i]);
                        })
                        .setPositiveButton("Save", (d, w) -> {
                            if (SmartApps.KEY.equals(prefKey)) SmartApps.saveChoice(this, before, chosen);
                            else prefs().edit().putStringSet(prefKey, chosen).apply();
                            restartTunnel();
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        });
    }

    private void updateLists() {
        updateBtn.setEnabled(false);
        updateBtn.setText("Downloading latest lists...");
        background(() -> {
            String msg;
            try {
                msg = String.format("Updated - %,d domains blocked", Blocklist.update(this));
                Resolver.clearCache();
            } catch (Exception e) {
                msg = "Update failed: " + e.getMessage();
            }
            final String m = msg;
            runOnUiThread(() -> {
                updateBtn.setEnabled(true);
                updateBtn.setText("Update now");
                toast(m);
            });
        });
    }

    private void refreshLog() {
        if (QueryLog.version == logVersion) return;
        logVersion = QueryLog.version;
        logBox.removeAllViews();
        int shown = 0;
        for (QueryLog.Entry e : QueryLog.snapshot()) {
            if (blockedOnly && !e.blocked) continue;
            // Entries read "name", "name -> target" (cloaked) or "[strict] sni name (why)".
            String[] parts = e.name.split(" ");
            String domain = parts[0].equals("[strict]") && parts.length > 2 && parts[1].equals("sni") ? parts[2] : parts[0];
            // Classify what was blocked: category and the company behind it (cloaked: the target).
            String tracked = parts.length > 2 && parts[1].equals("→") ? parts[2] : domain;
            String kind = e.blocked && !e.name.contains("⚠") && Blocklist.validDomain(tracked)
                    ? "   · " + Trackers.describe(tracked, Blocklist.why(tracked)) : "";
            TextView t = label((e.blocked ? "✕   " : "✓   ") + e.name + kind, 13,
                    e.blocked ? TEXT : MUTED, false);
            t.setSingleLine(true);
            t.setPadding(px(2), px(7), px(2), px(7));
            t.setOnClickListener(v -> toast(Blocklist.toggleRule(this, domain, e.blocked)));
            logBox.addView(t);
            shown++;
        }
        if (shown == 0) logBox.addView(label(BlockerService.running
                ? "Waiting for activity..." : "Turn protection on to see live activity.", 13, DIM, false));
    }

    private void start() {
        if (!prefs().getBoolean("vpn_disclosed", false)) {
            Legal.showVpnDisclosure(this, this::startVpn);
            return;
        }
        startVpn();
    }

    private void startVpn() {
        Intent consent = VpnService.prepare(this);
        if (consent != null) startActivityForResult(consent, 1);
        else onActivityResult(1, RESULT_OK, null);
    }

    private void stop() {
        prefs().edit().putBoolean("on", false).apply();
        startService(new Intent(this, BlockerService.class).setAction(BlockerService.ACTION_STOP));
    }

    private static final int REQ_BACKUP = 10, REQ_RESTORE = 11;

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_BACKUP || req == REQ_RESTORE) {
            if (res != RESULT_OK || data == null || data.getData() == null) return;
            try {
                if (req == REQ_BACKUP) { backup(data.getData()); toast("Settings backed up"); }
                else {
                    // Reading/parsing a (possibly slow, up to 2 MB) file happens off the UI thread.
                    android.net.Uri uri = data.getData();
                    background(() -> {
                        try {
                            java.util.Map<String, Object> ok = readBackup(uri);
                            runOnUiThread(() -> { applyBackup(ok); toast("Settings restored"); });
                        } catch (Exception e) {
                            runOnUiThread(() -> toast("Restore failed: " + e.getMessage()));
                        }
                    });
                }
            } catch (Exception e) {
                toast((req == REQ_BACKUP ? "Backup" : "Restore") + " failed: " + e.getMessage());
            }
            return;
        }
        if (res != RESULT_OK) { toast("VPN permission is needed to block ads."); return; }
        prefs().edit().putBoolean("on", true).apply();
        startService(new Intent(this, BlockerService.class));
        askNotificationPermission();
    }

    private void refresh() {
        boolean on = BlockerService.running;
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(on ? GREEN_DARK : CARD);
        ring.setStroke(px(4), on ? GREEN : OFF);
        power.setBackground(ring);
        powerIcon.setColor(on ? GREEN : MUTED);
        powerLabel.setText(on ? "Protected" : "Not protected");
        powerLabel.setTextColor(on ? GREEN : TEXT);
        String eco = Power.reason();
        status.setText(on && BlockerService.privateDnsBypass
                ? "⚠ Private DNS is on, so lookups skip VantaDNS. Tap here and set Private DNS to Off."
                : BlockerService.thermalPaused ? "Paused while the phone cools down"
                : on && BlockerService.strictActive
                        ? "Ad-Strict is on: ONLY your " + prefs().getStringSet("strictApps", new HashSet<>()).size()
                        + " chosen app(s) are filtered. Other apps (YouTube, browsers...) are not. Change it in Shield."
                : on ? (BlockerService.smartCount > 0 ? "Ads & trackers blocked in " + BlockerService.smartCount + " ad-heavy apps" : "Ads, trackers & threats blocked in every app") + (eco != null ? "  \u2022  eco (" + eco + ")" : "")
                : "Tap the button to start");

        long t = BlockerService.total.get(), bl = BlockerService.blocked.get();
        long n = Resolver.resolved.get(), hits = Resolver.cacheHits.get();
        statBlocked.setText(String.format("%,d", bl));
        statTotal.setText(t == 0 ? "0" : String.format("%,d  (%d%%)", t, bl * 100 / t));
        statCache.setText(String.format("%,d", hits));
        statSpeed.setText(n == 0 ? "-" : (Resolver.latencySum.get() / n) + " ms");

        for (int i = 0; i < profileButtons.length; i++) {
            boolean sel = i == Resolver.profile;
            profileButtons[i].setBackground(sel ? round(GREEN, 10) : null);
            profileButtons[i].setTextColor(sel ? BG : TEXT);
        }
        profileInfo.setText(Resolver.PROFILE_INFO[Resolver.profile]
                + (on && n > 0 ? "\nFastest right now: " + Resolver.lastUpstream : ""));

        // Only the visible tab is refreshed each second; the others refresh when they are shown.
        if (currentTab == 3) {
            long upd = prefs().getLong("updated", 0);
            listInfo.setText(String.format("%,d domains blocked  •  %d custom rules\nUpdated: %s%s",
                    Blocklist.size(), Blocklist.ruleCount(),
                    upd == 0 ? "built-in" : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(upd)),
                    bool(prefs(), "list_auto", false) ? " (auto weekly)" : ""));
            refreshLog();
        }
        if (currentTab == 0) refreshInsights();
        if (currentTab == 2) refreshShield();
    }

    private void refreshShield() {
        int n = prefs().getStringSet("strictApps", new HashSet<>()).size();
        strictInfo.setText(BlockerService.strictActive ? "Active for " + n + " app(s). Other apps are unfiltered."
                : prefs().getBoolean("strict", false) && n == 0 ? "Choose at least one app to start Ad-Strict."
                : n + " app(s) chosen. Normal mode protects all apps.");
        decoyText.setText(Decoys.sent.get() == 0 ? "" : String.format("%,d decoys for %,d real lookups (%d%% overhead)",
                Decoys.sent.get(), Decoys.real.get(), Decoys.overheadPercent()));
        StringBuilder sb = new StringBuilder();
        for (TunnelDetector.Alert a : TunnelDetector.alerts()) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("\u26A0 ").append(a.domain).append(a.app != null ? " (" + a.app + ")" : "")
                    .append(": ").append(a.reason);
            if (sb.length() > 600) break;
        }
        alertsText.setText(sb.length() == 0 ? "No suspicious DNS activity seen." : sb);
        alertsText.setTextColor(sb.length() == 0 ? MUTED : TEXT);
        String why = Power.reason();
        ecoText.setText(BlockerService.thermalPaused ? "Paused: phone is very hot. Resumes when cool."
                : why != null ? "Eco mode active (" + why + ")." : "Normal mode.");
        if (diagText != null) diagText.setText(Diag.report());
        if (smartText != null) {
            int smartN = BlockerService.smartCount;
            smartText.setText(!bool(prefs(), "smart", false) ? "Off: every app is filtered (best ad blocking)."
                    : !BlockerService.running ? "Turn protection on to start."
                    : BlockerService.smartLockdown ? "Paused: Android's \"Block connections without VPN\" is on, which "
                            + "would cut off every other app. All apps are protected instead."
                    : smartN > 0 ? "Protecting " + smartN + " ad-heavy app(s). Resting while you use anything else."
                    : "No ad-heavy apps found yet, so all apps are protected.");
        }
    }

    private long insightVersion = -1;

    private void refreshInsights() {
        long week = Stats.weekBlocked(this), month = Stats.monthBlocked(this);
        insightText.setText(String.format("%,d blocked this week\n~%s of ad traffic skipped this month (estimate)",
                week, Stats.formatBytes(month * Stats.AVG_BLOCKED_BYTES)));
        if (week == insightVersion) return;
        insightVersion = week;
        companyBox.removeAllViews();
        List<java.util.Map.Entry<String, Long>> co = Stats.weekCompanies(this);
        if (co.isEmpty()) {
            companyBox.addView(label("Tracker companies appear here as they get blocked.", 12, DIM, false));
            return;
        }
        long max = co.get(0).getValue();
        for (int i = 0; i < Math.min(8, co.size()); i++)
            companyBox.addView(companyRow(co.get(i).getKey(), co.get(i).getValue(), max));
    }

    @Override protected void onResume() {
        super.onResume();
        AppUpdater.inForeground = true;
        ui.post(tick);
        AppUpdater.checkOnLaunch(this);
        ui.postDelayed(this::maybeAskEco, 900);
        // Re-test settings that can change while protection runs (VPN lockdown, Private DNS).
        if (BlockerService.running) {
            try { startService(new Intent(this, BlockerService.class).setAction(BlockerService.ACTION_RECHECK)); }
            catch (RuntimeException ignored) { }
        }
    }

    private AlertDialog ecoDialog;

    /**
     * One-time prompt offering "Always use eco mode". Shown once, never on top of the required
     * update screen or another dialog; either answer is remembered.
     */
    private void maybeAskEco() {
        if (isFinishing() || isDestroyed()) return;
        SharedPreferences sp = prefs();
        if (sp.getBoolean("eco_asked", false) || bool(sp, "eco", false)) return;
        if (AppUpdater.pending(this) != null) return;
        if ((ecoDialog != null && ecoDialog.isShowing()) || (strictDialog != null && strictDialog.isShowing())
                || (pickerDialog != null && pickerDialog.isShowing()) || !sp.getBoolean("vpn_disclosed", false)) return;
        android.text.SpannableString title = new android.text.SpannableString("Save battery with Eco mode?");
        title.setSpan(new android.text.style.ForegroundColorSpan(TEXT), 0, title.length(), 0);
        ecoDialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Eco mode keeps ads and trackers blocked but uses less battery: it skips "
                        + "decoy lookups, prefetching and parallel requests.\n\nTurn on \"Always use eco "
                        + "mode\"? You can change this any time in Shield → Always use eco mode.")
                .setPositiveButton("Turn on", (d, w) -> {
                    sp.edit().putBoolean("eco_asked", true).apply();
                    setSwitchSilently("eco", true);
                    toast("Eco mode is on");
                })
                .setNegativeButton("Not now", (d, w) -> sp.edit().putBoolean("eco_asked", true).apply())
                .show();
    }
    @Override protected void onPause() { super.onPause(); AppUpdater.inForeground = false; ui.removeCallbacks(tick); }
}
