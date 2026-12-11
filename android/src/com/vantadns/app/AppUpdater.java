package com.vantadns.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 30_000;
    private static final int MAX_NOTES_CHARS = 600;
    private static final int MAX_REDIRECTS = 5;
    private static final long MAX_APK_BYTES = 100L * 1024 * 1024;
    static volatile boolean inForeground;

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
        Diag.contact("Updates: api.github.com");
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
                if (!url.startsWith(ASSET_PREFIX)) continue;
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
                return url.startsWith(ASSET_PREFIX) ? url : null;
            }
        }
        return null;
    }

    // ---- Mandatory updates (v3.0+) -------------------------------------------------------
    // A newer release is remembered in prefs so the "Update required" screen and the home banner
    // appear immediately on every open, even offline, until the update is installed.

    private static final String P_VER = "upd_pending_ver", P_APK = "upd_pending_apk",
            P_NAME = "upd_pending_name", P_SHA = "upd_pending_sha", P_NOTES = "upd_pending_notes";
    /** Network re-check on app open/resume at most this often (GitHub allows 60 req/h per IP). */
    private static final long RESUME_CHECK_MS = 60L * 60 * 1000; // fewer third-party contacts
    private static AlertDialog requiredDialog;
    private static Activity requiredOwner;

    static void savePending(Context ctx, ReleaseInfo info) {
        ctx.getSharedPreferences("vanta", 0).edit()
                .putString(P_VER, info.version).putString(P_APK, info.apkUrl)
                .putString(P_NAME, info.apkName).putString(P_SHA, info.shaUrl)
                .putString(P_NOTES, info.notes).apply();
    }

    /** The remembered newer release, or null when the installed app is already up to date. */
    static ReleaseInfo pending(Context ctx) {
        if (!BuildFlags.UPDATER_ENABLED) return null;
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        String ver = sp.getString(P_VER, null), apk = sp.getString(P_APK, null), sha = sp.getString(P_SHA, null);
        if (ver == null || apk == null || sha == null) return null;
        if (compareVersions(ver, currentVersion(ctx)) <= 0) return null;
        if (!apk.startsWith(ASSET_PREFIX) || !sha.startsWith(ASSET_PREFIX)) return null;
        return new ReleaseInfo(ver, sp.getString(P_NOTES, ""), sp.getString(P_NAME, "update.apk"), apk, sha);
    }

    /**
     * Called whenever MainActivity is shown. Re-shows a remembered required update at once, and
     * re-checks GitHub (throttled) so a newly published release is picked up on the next open.
     */
    static void checkOnLaunch(Activity activity) {
        if (!BuildFlags.UPDATER_ENABLED) return;
        ReleaseInfo known = pending(activity);
        if (resumePendingUpdate(activity)) return; // back from the permission screen: just continue
        if (known != null && !deferred(activity)) showUpdateDialog(activity, known);
        refreshBanner(activity);

        SharedPreferences sp = activity.getSharedPreferences("vanta", 0);
        long last = sp.getLong("upd_last_check", 0);
        if (System.currentTimeMillis() - last < RESUME_CHECK_MS) return;

        new Thread(() -> {
            try {
                ReleaseInfo info = fetchLatest(activity, true);
                if (info == null) return;
                savePending(activity, info);
                activity.runOnUiThread(() -> {
                    if (!activity.isFinishing() && !activity.isDestroyed()) {
                        refreshBanner(activity);
                        if (!deferred(activity)) showUpdateDialog(activity, info);
                    }
                });
            } catch (Exception e) {
                L.w("auto update check skipped: " + e.getMessage());
            }
        }, "vanta-upd-check").start();
    }

    // Recovery path: release metadata is not signed, so a broken or bogus release must not be
    // able to lock users out. After 2 failed downloads/verifications of the same version the
    // gate offers "Not now", which defers it for 24 h (the banner stays visible meanwhile).
    private static final int FAILS_BEFORE_DEFER = 2;
    private static final long DEFER_MS = 24L * 60 * 60 * 1000;

    static boolean deferred(Context ctx) {
        return System.currentTimeMillis() < ctx.getSharedPreferences("vanta", 0).getLong("upd_defer_until", 0);
    }

    private static int failures(Context ctx, String version) {
        return ctx.getSharedPreferences("vanta", 0).getInt("upd_fail_" + version, 0);
    }

    static void recordFailure(Context ctx, String version) {
        if (version == null || version.isEmpty()) return;
        SharedPreferences sp = ctx.getSharedPreferences("vanta", 0);
        sp.edit().putInt("upd_fail_" + version, sp.getInt("upd_fail_" + version, 0) + 1).apply();
    }

    private static void refreshBanner(Activity activity) {
        if (activity instanceof MainActivity) ((MainActivity) activity).refreshUpdateBanner();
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
                    savePending(activity, found);
                    refreshBanner(activity);
                    showUpdateDialog(activity, found);
                }
            });
        }, "vanta-upd-manual").start();
    }

    /** Called from UpdateJob's background thread; never throws. */
    static void backgroundCheck(Context ctx) {
        if (!BuildFlags.UPDATER_ENABLED) return;
        try {
            ReleaseInfo info = fetchLatest(ctx, true);
            if (info == null) return;
            savePending(ctx, info); // the app shows "Update required" on next open even if offline
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            // New channel id: an existing channel's importance can't be raised after creation.
            nm.createNotificationChannel(new NotificationChannel("updates_required", "Required app updates",
                    NotificationManager.IMPORTANCE_HIGH));
            PendingIntent open = PendingIntent.getActivity(ctx, 0,
                    new Intent(ctx, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            Notification note = new Notification.Builder(ctx, "updates_required")
                    .setSmallIcon(R.drawable.ic_mark)
                    .setContentTitle("Update required: VantaDNS v" + info.version)
                    .setContentText("Tap to install the latest version.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build();
            try { nm.notify(30, note); } catch (SecurityException ignored) { }
        } catch (Exception e) {
            L.w("background update check failed: " + e.getMessage());
        }
    }

    /**
     * Blocking "Update required" screen: no Later/skip and not cancelable. Protection keeps
     * running in the background; only the app UI is held until the update is installed.
     */
    static void showUpdateDialog(Activity activity, ReleaseInfo info) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (requiredDialog != null && requiredOwner == activity && requiredDialog.isShowing()) return;
        requiredOwner = activity;
        String notes = info.notes.isEmpty() ? "" : "\n\nWhat's new\n" + info.notes;
        boolean canDefer = failures(activity, info.version) >= FAILS_BEFORE_DEFER;
        AlertDialog.Builder b = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("VantaDNS v" + info.version + " is ready")
                .setMessage("Please update to keep using the app. It takes about a minute and ad blocking "
                        + "keeps working meanwhile. At the end Android asks you to confirm: just tap Install."
                        + notes
                        + (canDefer ? "\n\nThe update could not be installed. You can try again, or continue "
                        + "for now and you'll be asked again tomorrow." : ""))
                .setCancelable(false)
                .setPositiveButton("Update now", (d, w) -> startDownload(activity, info));
        if (canDefer) {
            b.setNegativeButton("Not now", (d, w) -> activity.getSharedPreferences("vanta", 0).edit()
                    .putLong("upd_defer_until", System.currentTimeMillis() + DEFER_MS).apply());
        }
        requiredDialog = b.show();
    }

    /** Update waiting for the user to grant "install unknown apps"; resumed automatically on return. */
    private static volatile ReleaseInfo resumeAfterPermission;

    /** Called from MainActivity.onResume: continue an update once the permission was granted. */
    static boolean resumePendingUpdate(Activity activity) {
        ReleaseInfo info = resumeAfterPermission;
        if (info == null || !activity.getPackageManager().canRequestPackageInstalls()) return false;
        resumeAfterPermission = null;
        startDownload(activity, info);
        return true;
    }

    /** Step 1 (only the first time): explain, then open Android's "install unknown apps" page. */
    private static void askInstallPermission(Activity activity, ReleaseInfo info) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("One-time step: allow updates")
                .setMessage("Android needs your permission once before VantaDNS can install its own updates.\n\n"
                        + "1. Tap \"Open settings\".\n"
                        + "2. Turn on \"Allow from this source\".\n"
                        + "3. Come back (press Back). The update continues by itself.")
                .setCancelable(false)
                .setPositiveButton("Open settings", (d, w) -> {
                    resumeAfterPermission = info;
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        Toast.makeText(activity, "Open Settings > Apps > VantaDNS > Install unknown apps, allow it, "
                                + "then come back.", Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("Not now", (d, w) -> {
                    refreshBanner(activity);
                    if (!deferred(activity)) showUpdateDialog(activity, info); // still required
                })
                .show();
    }

    /** Plain-language message for a failed update attempt. */
    private static String friendlyError(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
        if (m.contains("checksum") || m.contains("signed") || m.contains("signature"))
            return "The downloaded update could not be verified as genuine, so it was not installed. Please try again.";
        if (e instanceof java.net.UnknownHostException || e instanceof java.io.IOException && !m.contains("refused"))
            return "Couldn't download the update. Check your internet connection and try again.";
        if (m.contains("too large") || m.contains("refused download host") || m.contains("refused non-https"))
            return "The update file looked wrong, so it was not installed. Please try again later.";
        return "Couldn't download the update. Check your internet connection and try again.";
    }

    /** Only one download at a time (e.g. after a screen rotation the gate can be tapped again). */
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);

    static void startDownload(Activity activity, ReleaseInfo info) {
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            askInstallPermission(activity, info);
            return;
        }
        if (!DOWNLOADING.compareAndSet(false, true)) {
            Toast.makeText(activity, "The update is already downloading\u2026", Toast.LENGTH_SHORT).show();
            return;
        }

        float dp = activity.getResources().getDisplayMetrics().density;
        int pad = (int) (20 * dp);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        TextView status = new TextView(activity);
        status.setText("Downloading the update…");
        status.setTextSize(14);
        box.addView(status);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = (int) (12 * dp);
        box.addView(bar, bp);

        AtomicBoolean cancelled = new AtomicBoolean(false);
        AlertDialog dlg = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Updating to v" + info.version)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> {
                    cancelled.set(true);
                    showUpdateDialog(activity, info); // the update is mandatory: back to the gate
                })
                .show();

        new Thread(() -> { try {
            File apk = apkFile(activity);
            if (apk.exists()) apk.delete();
            try {
                String expectedSha = downloadSha256(info.shaUrl);
                String actualSha = downloadApk(info.apkUrl, apk, cancelled, (read, total) ->
                        activity.runOnUiThread(() -> {
                            if (total > 0) {
                                bar.setIndeterminate(false);
                                bar.setMax(100);
                                bar.setProgress((int) ((read * 100L) / total));
                                status.setText(String.format(Locale.US, "Downloading the update… %d%%  (%.1f of %.1f MB)",
                                        (int) ((read * 100L) / total), read / 1048576.0, total / 1048576.0));
                            } else {
                                status.setText(String.format(Locale.US, "Downloading the update… (%.1f MB)",
                                        read / 1048576.0));
                            }
                        }));
                if (cancelled.get()) {
                    apk.delete();
                    return;
                }
                activity.runOnUiThread(() -> {
                    bar.setIndeterminate(true);
                    status.setText("Checking the update is genuine…");
                });
                if (!expectedSha.equalsIgnoreCase(actualSha)) {
                    apk.delete();
                    throw new Exception("Checksum mismatch; update aborted.");
                }
                // Independent of the release channel: the APK must be signed by the same
                // certificate as the installed app, otherwise refuse before the installer runs.
                if (!sameSigner(activity, apk)) {
                    apk.delete();
                    throw new Exception("Update is not signed by the VantaDNS release key; aborted.");
                }
                activity.runOnUiThread(() -> status.setText("Verified ✓\n\nAndroid will now ask \"Do you want to "
                        + "install this update?\" — tap Install. VantaDNS restarts by itself afterwards."));
                installApk(activity, apk, info.version);
                activity.runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                });
            } catch (Exception e) {
                apk.delete();
                if (cancelled.get()) return;
                String msg = friendlyError(e);
                L.w("app update download/install failed");
                recordFailure(activity, info.version);
                activity.runOnUiThread(() -> {
                    if (dlg.isShowing()) dlg.dismiss();
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show();
                    showUpdateDialog(activity, info); // let the user retry; no way around it
                });
            }
        } finally { DOWNLOADING.set(false); } }, "vanta-upd-dl").start();
    }

    private static File apkFile(Context ctx) {
        File ext = ctx.getExternalFilesDir(null);
        if (ext != null) new File(ext, "update.apk").delete(); // left by older builds
        return new File(ctx.getCacheDir(), "update.apk");
    }

    @SuppressWarnings("deprecation")
    static boolean sameSigner(Context ctx, File apk) {
        try {
            PackageManager pm = ctx.getPackageManager();
            String self = ctx.getPackageName();
            java.util.Set<String> mine = new java.util.HashSet<>(), theirs = new java.util.HashSet<>();
            PackageInfo archive;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo inst = pm.getPackageInfo(self, PackageManager.GET_SIGNING_CERTIFICATES);
                archive = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
                if (archive == null || archive.signingInfo == null || inst.signingInfo == null) return false;
                if (archive.signingInfo.hasMultipleSigners()) return false;
                for (android.content.pm.Signature s : inst.signingInfo.getApkContentsSigners()) mine.add(certSha256(s));
                for (android.content.pm.Signature s : archive.signingInfo.getApkContentsSigners()) theirs.add(certSha256(s));
            } else {
                PackageInfo inst = pm.getPackageInfo(self, PackageManager.GET_SIGNATURES);
                archive = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
                if (archive == null || archive.signatures == null) return false;
                for (android.content.pm.Signature s : inst.signatures) mine.add(certSha256(s));
                for (android.content.pm.Signature s : archive.signatures) theirs.add(certSha256(s));
            }
            // Same signer as the installed app AND the pinned VantaDNS release certificate, so
            // even a differently signed install never accepts an update from another key.
            return self.equals(archive.packageName) && !theirs.isEmpty() && mine.equals(theirs)
                    && theirs.size() == 1 && theirs.contains(RELEASE_CERT_SHA256);
        } catch (Exception e) {
            return false;
        }
    }

    private static String certSha256(android.content.pm.Signature s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.toByteArray());
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    private interface Progress {
        void onProgress(long read, long total);
    }

    /** Opens an HTTPS URL, following up to MAX_REDIRECTS HTTPS-only hops without leaking extra headers. */
    /** Release metadata and assets may only be fetched from GitHub's own hosts. */
    static boolean trustedHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("api.github.com") || h.equals("github.com")
                || h.equals("objects.githubusercontent.com")
                || h.equals("release-assets.githubusercontent.com");
    }

    /** Asset URLs advertised by release metadata must point at this repository's releases. */
    /** SHA-256 of the VantaDNS release signing certificate (CN=BHARANI KUMAR, OU=VANTA). */
    static final String RELEASE_CERT_SHA256 = "5c80b4280d2b993776197fd03ce97be3b804b42bef8485bfd15b0d2095d3d9bc";

    static final String ASSET_PREFIX = "https://github.com/vincenzo-afk/VantaDNS/releases/download/";

    private static HttpURLConnection openHttps(String startUrl, int readTimeoutMs) throws Exception {
        String current = startUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!current.startsWith("https://")) {
                throw new Exception("Refused non-HTTPS URL");
            }
            if (!trustedHost(new URL(current).getHost())) {
                throw new Exception("Refused download host");
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(TIMEOUT_MS);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            int code = conn.getResponseCode();
            if (code == 200) return conn;
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) throw new Exception("Empty redirect");
                current = new URL(new URL(current), loc).toString();
                continue;
            }
            conn.disconnect();
            throw new Exception("HTTP " + code);
        }
        throw new Exception("Too many redirects");
    }

    private static String downloadSha256(String shaUrl) throws Exception {
        HttpURLConnection conn = openHttps(shaUrl, TIMEOUT_MS);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
            String line = r.readLine();
            if (line == null) throw new Exception("Empty checksum file");
            String hash = line.trim().split("\\s+")[0];
            if (!hash.matches("[0-9a-fA-F]{64}")) throw new Exception("Invalid checksum format");
            return hash;
        } finally {
            conn.disconnect();
        }
    }

    private static String downloadApk(String apkUrl, File dest, AtomicBoolean cancelled, Progress cb) throws Exception {
        HttpURLConnection conn = openHttps(apkUrl, DOWNLOAD_READ_TIMEOUT_MS);
        try {
            long total = conn.getContentLengthLong();
            if (total > MAX_APK_BYTES) throw new Exception("Update file too large");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16384];
            long readTotal = 0;
            long lastUi = 0;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(dest)) {
                for (int n; (n = in.read(buf)) > 0; ) {
                    if (cancelled.get()) return "";
                    readTotal += n;
                    if (readTotal > MAX_APK_BYTES) throw new Exception("Update file too large");
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                    long now = System.currentTimeMillis();
                    if (now - lastUi >= 150) {
                        lastUi = now;
                        cb.onProgress(readTotal, total);
                    }
                }
            }
            cb.onProgress(readTotal, total);
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(String.format(Locale.US, "%02x", b & 0xff));
            return hex.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static void installApk(Context ctx, File apk, String version) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int sessionId = pi.createSession(params);
        PackageInstaller.Session session = null;
        try {
            session = pi.openSession(sessionId);
            try (InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("VantaDNS.apk", 0, apk.length())) {
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent cb = new Intent(ctx, InstallReceiver.class).putExtra("version", version);
            int flags = Build.VERSION.SDK_INT >= 31
                    ? PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pending = PendingIntent.getBroadcast(ctx, sessionId, cb, flags);
            session.commit(pending.getIntentSender());
        } catch (Exception e) {
            if (session != null) session.abandon();
            throw e;
        } finally {
            if (session != null) session.close();
        }
    }

    private static final class HttpQuietException extends Exception {
        HttpQuietException(String msg) { super(msg); }
    }
}
