package com.vantadns.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Smart battery mode: the VPN covers only ad-heavy apps (games, social, video, music, photo,
 * news, browsers, and anything the user adds). Every other app's lookups go straight to the
 * network without touching VantaDNS, so it sleeps while those apps are in use: no DNS work, no
 * radio wake-ups, no heat.
 *
 * The chosen set is stored in prefs ("smartApps") so the user can edit it; it is first filled
 * automatically and newly installed ad-heavy apps are added automatically.
 */
final class SmartApps {
    static final String KEY = "smartApps", AUTO_DONE = "smartAutoDone";

    /** Well-known ad-heavy apps whose Play category is not always set. */
    private static final Set<String> KNOWN = new HashSet<>(Arrays.asList(
            "com.instagram.android", "com.google.android.youtube", "com.facebook.katana", "com.facebook.lite",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.snapchat.android", "com.twitter.android",
            "com.reddit.frontpage", "com.pinterest", "in.mohalla.sharechat", "com.truecaller",
            "com.google.android.apps.youtube.music", "com.spotify.music", "com.mxtech.videoplayer.ad",
            "com.jio.media.jiobeats", "com.gaana", "com.opera.browser", "com.opera.mini.native",
            "com.UCMobile.intl", "com.android.chrome", "com.sec.android.app.sbrowser", "com.mi.globalbrowser",
            "com.vivo.browser", "com.heytap.browser", "com.daily.hunt", "com.eterno", "com.newsbreak.app"));

    /** Never routed (VantaDNS itself and system plumbing that must not depend on it). */
    private static final Set<String> NEVER = new HashSet<>(Arrays.asList(
            "com.google.android.gms", "com.android.vending", "com.google.android.gsf", "android"));

    private SmartApps() { }

    static boolean enabled(Context ctx) {
        // Off by default (as in 3.1): every app is filtered unless the user opts into Smart mode.
        try { return ctx.getSharedPreferences("vanta", 0).getBoolean("smart", false); }
        catch (ClassCastException e) { return false; }
    }

    /** True if the app looks ad-heavy by its Play category, browser role or a known package name. */
    static boolean adHeavy(PackageManager pm, String pkg, Set<String> browsers) {
        if (NEVER.contains(pkg)) return false;
        if (KNOWN.contains(pkg) || browsers.contains(pkg)) return true;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            switch (ai.category) {
                case ApplicationInfo.CATEGORY_GAME:
                case ApplicationInfo.CATEGORY_AUDIO:
                case ApplicationInfo.CATEGORY_VIDEO:
                case ApplicationInfo.CATEGORY_IMAGE:
                case ApplicationInfo.CATEGORY_SOCIAL:
                case ApplicationInfo.CATEGORY_NEWS:
                    return true;
                default:
                    return (ai.flags & ApplicationInfo.FLAG_IS_GAME) != 0;
            }
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    static Set<String> browsers(PackageManager pm) {
        Set<String> out = new HashSet<>();
        try {
            Intent web = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                    .addCategory(Intent.CATEGORY_BROWSABLE);
            List<ResolveInfo> rs = pm.queryIntentActivities(web, PackageManager.MATCH_ALL);
            for (ResolveInfo r : rs) out.add(r.activityInfo.packageName);
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Installed launcher apps that look ad-heavy. */
    static Set<String> detect(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        Set<String> browsers = browsers(pm), out = new HashSet<>();
        try {
            List<ResolveInfo> apps = pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            for (ResolveInfo r : apps) {
                String pkg = r.activityInfo.packageName;
                if (!pkg.equals(ctx.getPackageName()) && adHeavy(pm, pkg, browsers)) out.add(pkg);
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    /** Apps the user deliberately removed from the protected set: never re-added automatically. */
    static final String REMOVED = "smartRemoved";

    /**
     * The apps the VPN should cover in smart mode. Re-detected each time protection starts, so
     * ad-heavy apps installed while VantaDNS was off are picked up too; apps the user removed in
     * the picker stay removed.
     */
    static Set<String> chosen(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        Set<String> set = safeSet(sp, KEY), removed = safeSet(sp, REMOVED);
        Set<String> auto = detect(ctx);
        if (sp.getBoolean(AUTO_DONE, false) && !sp.contains(REMOVED)) {
            // One-time migration from <= 3.6 (no removal tracking): ad-heavy apps missing from
            // the saved set were removed by the user, so remember them instead of re-adding.
            for (String p : auto) if (!set.contains(p)) removed.add(p);
            sp.edit().putStringSet(REMOVED, removed).apply();
        }
        auto.removeAll(removed);
        boolean changed = set.addAll(auto) || !sp.getBoolean(AUTO_DONE, false);
        if (changed) sp.edit().putStringSet(KEY, set).putBoolean(AUTO_DONE, true).apply();
        return set;
    }

    /** Records the user's picker choice: removals are remembered so detection won't undo them. */
    static void saveChoice(Context ctx, Set<String> before, Set<String> after) {
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        Set<String> removed = safeSet(sp, REMOVED);
        for (String p : before) if (!after.contains(p)) removed.add(p);
        removed.removeAll(after);
        sp.edit().putStringSet(KEY, new HashSet<>(after)).putStringSet(REMOVED, removed).apply();
    }

    /** Adds a newly installed app if it is ad-heavy. Returns true if the set changed. */
    static boolean onInstalled(Context ctx, String pkg) {
        if (pkg == null || pkg.equals(ctx.getPackageName())) return false;
        PackageManager pm = ctx.getPackageManager();
        if (!adHeavy(pm, pkg, browsers(pm))) return false;
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        if (safeSet(sp, REMOVED).contains(pkg)) return false; // the user removed it before
        Set<String> s = safeSet(sp, KEY);
        if (!s.add(pkg)) return false;
        sp.edit().putStringSet(KEY, s).apply();
        return true;
    }

    private static Set<String> safeSet(SharedPreferences sp, String key) {
        try { return new HashSet<>(sp.getStringSet(key, new HashSet<>())); }
        catch (ClassCastException e) { return new HashSet<>(); }
    }
}
