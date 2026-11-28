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
    private static final int BG = Color.parseColor("#0A0E1A"), CARD = Color.parseColor("#131A2B"),
            CARD2 = Color.parseColor("#1C2540"), GREEN = Color.parseColor("#22C55E"),
            GREEN_DARK = Color.parseColor("#14532D"), RED = Color.parseColor("#F87171"),
            TEXT = Color.parseColor("#F1F5F9"), MUTED = Color.parseColor("#8B97AD"),
            DIM = Color.parseColor("#5B6780"), OFF = Color.parseColor("#2A3450");

    private float dp;
    private FrameLayout power;
    private PowerIcon powerIcon;
    private TextView powerLabel, status, profileInfo, listInfo, speedResult;
    private TextView statBlocked, statTotal, statCache, statSpeed;
    private final Button[] profileButtons = new Button[Resolver.PROFILES.length];
    private Button updateBtn, speedBtn, logFilter;
    private LinearLayout logBox;
    private long logVersion = -1;
    private boolean blockedOnly;
    private final Handler ui = new Handler();
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); ui.postDelayed(this, 1000); }
    };

    /** Copies saved settings into the resolver; called by the activity, service and boot receiver. */
    static void applyPrefs(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        Resolver.profile = Math.min(sp.getInt("profile", 1), Resolver.PROFILES.length - 1);
        Resolver.plainFallback = sp.getBoolean("plain", false);
        Resolver.bypassGuard = sp.getBoolean("guard", true);
        Resolver.prefetch = sp.getBoolean("prefetch", true);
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
        new Thread(() -> { try { Blocklist.load(this); } catch (Exception ignored) { } }).start();
        dp = getResources().getDisplayMetrics().density;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(16), px(20), px(16), px(28));

        TextView brand = label("VantaDNS", 26, TEXT, true);
        brand.setGravity(Gravity.CENTER);
        root.addView(brand);
        TextView tag = label("Ad blocker  •  Privacy  •  Fast DNS", 13, DIM, false);
        tag.setGravity(Gravity.CENTER);
        root.addView(tag);

        root.addView(hero());
        root.addView(statsGrid());
        root.addView(resolverCard());
        root.addView(privacyCard());
        root.addView(categoriesCard());
        root.addView(blocklistCard());
        root.addView(logCard());

        TextView tip = label("For full coverage: Settings > Network > Private DNS > Off, and "
                + "Settings > VPN > VantaDNS > Always-on. Everything runs on your phone; nothing is logged.",
                12, DIM, false);
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(px(8), px(16), px(8), 0);
        root.addView(tip);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        // Android 15 draws apps edge-to-edge: keep content clear of the status and navigation bars.
        sv.setOnApplyWindowInsetsListener((v, in) -> {
            root.setPadding(px(16), in.getSystemWindowInsetTop() + px(16), px(16),
                    in.getSystemWindowInsetBottom() + px(28));
            return in;
        });
        sv.addView(root);
        setContentView(sv);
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
        c.addView(switchRow("Prefetch popular sites", "prefetch", true,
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
        c.addView(switchRow("Allow unencrypted fallback", "plain", false,
                "Only if a network blocks encrypted DNS. Your ISP could see lookups.", null));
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
        c.setBackground(round(CARD, 18));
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
            prefs().edit().putBoolean(key, on).apply();
            applyPrefs(this);
            if (onChange != null) onChange.run();
        });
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

    private void restartTunnel() {
        if (BlockerService.running)
            startService(new Intent(this, BlockerService.class).setAction(BlockerService.ACTION_RESTART));
    }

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
    private void pickBypassApps() {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
        TreeMap<String, String> byLabel = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ResolveInfo r : found) {
            String pkg = r.activityInfo.packageName;
            if (!pkg.equals(getPackageName())) byLabel.put(r.loadLabel(pm) + "", pkg);
        }
        String[] labels = byLabel.keySet().toArray(new String[0]);
        String[] pkgs = byLabel.values().toArray(new String[0]);
        Set<String> chosen = new HashSet<>(prefs().getStringSet("bypassApps", new HashSet<>()));
        boolean[] checked = new boolean[pkgs.length];
        for (int i = 0; i < pkgs.length; i++) checked[i] = chosen.contains(pkgs[i]);
        new AlertDialog.Builder(this)
                .setTitle("Apps that skip the filter")
                .setMultiChoiceItems(labels, checked, (d, i, on) -> {
                    if (on) chosen.add(pkgs[i]); else chosen.remove(pkgs[i]);
                })
                .setPositiveButton("Save", (d, w) -> {
                    prefs().edit().putStringSet("bypassApps", chosen).apply();
                    restartTunnel();
                })
                .setNegativeButton("Cancel", null)
                .show();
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
            TextView t = label((e.blocked ? "✕   " : "✓   ") + e.name, 13,
                    e.blocked ? RED : Color.parseColor("#C7D2E4"), false);
            t.setSingleLine(true);
            t.setPadding(px(2), px(7), px(2), px(7));
            t.setOnClickListener(v -> toast(Blocklist.toggleRule(this, e.name, e.blocked)));
            logBox.addView(t);
            shown++;
        }
        if (shown == 0) logBox.addView(label(BlockerService.running
                ? "Waiting for activity..." : "Turn protection on to see live activity.", 13, DIM, false));
    }

    private void start() {
        Intent consent = VpnService.prepare(this);
        if (consent != null) startActivityForResult(consent, 1);
        else onActivityResult(1, RESULT_OK, null);
    }

    private void stop() {
        prefs().edit().putBoolean("on", false).apply();
        startService(new Intent(this, BlockerService.class).setAction(BlockerService.ACTION_STOP));
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (res != RESULT_OK) { toast("VPN permission is needed to block ads."); return; }
        prefs().edit().putBoolean("on", true).apply();
        startService(new Intent(this, BlockerService.class));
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
        status.setText(on ? "Ads, trackers & threats blocked in every app" : "Tap the button to start");

        long t = BlockerService.total.get(), bl = BlockerService.blocked.get();
        long n = Resolver.resolved.get(), hits = Resolver.cacheHits.get();
        statBlocked.setText(String.format("%,d", bl));
        statTotal.setText(t == 0 ? "0" : String.format("%,d  (%d%%)", t, bl * 100 / t));
        statCache.setText(String.format("%,d", hits));
        statSpeed.setText(n == 0 ? "-" : (Resolver.latencySum.get() / n) + " ms");

        for (int i = 0; i < profileButtons.length; i++) {
            boolean sel = i == Resolver.profile;
            profileButtons[i].setBackground(sel ? round(GREEN, 10) : null);
            profileButtons[i].setTextColor(sel ? Color.parseColor("#04210F") : TEXT);
        }
        profileInfo.setText(Resolver.PROFILE_INFO[Resolver.profile]
                + (on && n > 0 ? "\nFastest right now: " + Resolver.lastUpstream : ""));

        long upd = prefs().getLong("updated", 0);
        listInfo.setText(String.format("%,d domains blocked  •  %d custom rules\nUpdated: %s (auto weekly on Wi-Fi)",
                Blocklist.size(), Blocklist.ruleCount(),
                upd == 0 ? "built-in" : DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(upd))));
        refreshLog();
    }

    @Override protected void onResume() { super.onResume(); ui.post(tick); }
    @Override protected void onPause() { super.onPause(); ui.removeCallbacks(tick); }
}
