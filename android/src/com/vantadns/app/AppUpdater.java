package com.vantadns.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Checks GitHub Releases (tag prefix "app-v") for newer signed APK releases.
 * Uses only HttpURLConnection + org.json with no token or telemetry.
 */
final class AppUpdater {
    private static final String RELEASES_URL =
            "https://api.github.com/repos/vincenzo-afk/VantaDNS/releases?per_page=15";
    private static final String USER_AGENT = "VantaDNS-app";
    private static final String ACCEPT_GITHUB = "application/vnd.github+json";
    private static final long CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000;
    private static final int TIMEOUT_MS = 10_000;
    private static final int MAX_NOTES_CHARS = 600;

    static final class ReleaseInfo {
        final String version;
        final String notes;
        final String apkName;
        final String apkUrl;
        final String shaUrl;

        ReleaseInfo(String version, String notes, String apkName, String apkUrl, String shaUrl) {
            this.version = version;
            this.notes = notes;
            this.apkName = apkName;
            this.apkUrl = apkUrl;
            this.shaUrl = shaUrl;
        }
    }

    static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "0";
        } catch (Exception e) {
            return "0";
        }
    }

    /** Numeric dot-separated version compare (e.g. 1.10 > 1.9; missing parts = 0). */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? parsePart(pa[i]) : 0;
            int vb = i < pb.length ? parsePart(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parsePart(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Queries GitHub Releases on a background thread.
     * Returns the newest valid ReleaseInfo newer than installed, or null if up to date / skipped.
     */
    static ReleaseInfo fetchLatest(Context ctx, boolean recordTimestamp) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(RELEASES_URL).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("Accept", ACCEPT_GITHUB);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        int code;
        try {
            code = conn.getResponseCode();
            if (recordTimestamp && (code == 200 || code == 403 || code == 429)) {
                ctx.getSharedPreferences("vanta", 0).edit()
                        .putLong("upd_last_check", System.currentTimeMillis()).apply();
            }
            if (code == 403 || code == 429 || code >= 500) {
                throw new HttpQuietException("HTTP " + code);
            }
            if (code != 200) {
                throw new Exception("HTTP " + code);
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                char[] buf = new char[4096];
                for (int n; (n = r.read(buf)) > 0; ) {
                    sb.append(buf, 0, n);
                    if (sb.length() > 1_000_000) break;
                }
            }
            return pickNewest(currentVersion(ctx), new JSONArray(sb.toString()));
        } finally {
            conn.disconnect();
        }
    }

    private static ReleaseInfo pickNewest(String current, JSONArray releases) {
        ReleaseInfo best = null;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject rel = releases.optJSONObject(i);
            if (rel == null) continue;
            if (rel.optBoolean("draft", false) || rel.optBoolean("prerelease", false)) continue;
            String tag = rel.optString("tag_name", "");
            if (!tag.startsWith("app-v")) continue;
            String ver = tag.substring("app-v".length());
            if (ver.isEmpty() || compareVersions(ver, current) <= 0) continue;

            JSONArray assets = rel.optJSONArray("assets");
            if (assets == null) continue;
            String apkName = null, apkUrl = null, shaUrl = null;
            for (int j = 0; j < assets.length(); j++) {
                JSONObject a = assets.optJSONObject(j);
                if (a == null) continue;
                String name = a.optString("name", "");
                String url = a.optString("browser_download_url", "");
                if (!url.startsWith("https://")) continue;
                if (name.endsWith(".apk")) {
                    String expectedSha = name + ".sha256";
                    String foundSha = findAssetUrl(assets, expectedSha);
                    if (foundSha != null) {
                        apkName = name;
                        apkUrl = url;
                        shaUrl = foundSha;
                        break;
                    }
                }
            }
            if (apkUrl == null) continue;
            if (best == null || compareVersions(ver, best.version) > 0) {
                String notes = rel.optString("body", "").trim();
                if (notes.length() > MAX_NOTES_CHARS) {
                    notes = notes.substring(0, MAX_NOTES_CHARS) + "...";
                }
                best = new ReleaseInfo(ver, notes, apkName, apkUrl, shaUrl);
            }
        }
        return best;
    }

    private static String findAssetUrl(JSONArray assets, String targetName) {
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            if (targetName.equals(a.optString("name", ""))) {
                String url = a.optString("browser_download_url", "");
                return url.startsWith("https://") ? url : null;
            }
        }
        return null;
    }

    /** Cached automatic check on MainActivity.onCreate (at most once per 6 hours). */
    static void checkOnLaunch(Activity activity) {
        if (!BuildFlags.UPDATER_ENABLED) return;
        SharedPreferences sp = activity.getSharedPreferences("vanta", 0);
        if (!sp.getBoolean("upd_auto", true)) return;
        long last = sp.getLong("upd_last_check", 0);
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return;

        new Thread(() -> {
            try {
                ReleaseInfo info = fetchLatest(activity, true);
                if (info == null) return;
                if (sp.getBoolean("upd_skip_" + info.version, false)) return;
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        showUpdateDialog(activity, info);
                    }
                });
            } catch (Exception e) {
                L.w("auto update check skipped: " + e.getMessage());
            }
        }, "vanta-upd-check").start();
    }

    /** Manual check triggered by the user from "Check for app update". */
    static void checkManual(Activity activity, Runnable onDone) {
        new Thread(() -> {
            ReleaseInfo info = null;
            String err = null;
            try {
                info = fetchLatest(activity, true);
            } catch (HttpQuietException e) {
                err = "Update check unavailable (" + e.getMessage() + ")";
            } catch (Exception e) {
                err = "Update check failed";
                L.w("manual update check failed: " + e.getMessage());
            }
            final ReleaseInfo found = info;
            final String fail = err;
            activity.runOnUiThread(() -> {
                if (onDone != null) onDone.run();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (fail != null) {
                    android.widget.Toast.makeText(activity, fail, android.widget.Toast.LENGTH_SHORT).show();
                } else if (found == null) {
                    android.widget.Toast.makeText(activity,
                            "You're on the latest version (v" + currentVersion(activity) + ")",
                            android.widget.Toast.LENGTH_LONG).show();
                } else {
                    showUpdateDialog(activity, found);
                }
            });
        }, "vanta-upd-manual").start();
    }

    static void showUpdateDialog(Activity activity, ReleaseInfo info) {
        String msg = info.notes.isEmpty()
                ? "A new version of VantaDNS is available."
                : info.notes;
        new AlertDialog.Builder(activity)
                .setTitle("Update available: v" + info.version)
                .setMessage(msg)
                .setPositiveButton("Update", (d, w) -> startDownload(activity, info))
                .setNegativeButton("Later", (d, w) -> activity.getSharedPreferences("vanta", 0)
                        .edit().putBoolean("upd_skip_" + info.version, true).apply())
                .show();
    }

    static void startDownload(Activity activity, ReleaseInfo info) {
        android.widget.Toast.makeText(activity, "Downloading v" + info.version + "...",
                android.widget.Toast.LENGTH_SHORT).show();
    }

    private static final class HttpQuietException extends Exception {
        HttpQuietException(String msg) { super(msg); }
    }
}
