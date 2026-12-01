package com.vantadns.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;
import java.io.File;
import java.util.Locale;

/** Receives PackageInstaller session results for self-updates. */
public class InstallReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "updates";
    private static final int NOTE_ID = 31;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String ver = intent.getStringExtra("version");

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (AppUpdater.inForeground) {
                try {
                    ctx.startActivity(confirm);
                    return;
                } catch (RuntimeException ignored) {
                    // Fall back to notification below.
                }
            }
            notifyConfirm(ctx, confirm, ver);
            return;
        }

        cleanupApk(ctx);
        if (status == PackageInstaller.STATUS_SUCCESS) {
            // Process may be killed by the update itself; handle quietly.
            L.i("app update installed");
            return;
        }

        String text = mapFailure(status, msg);
        L.w("app update install status=" + status + " msg=" + msg);
        if (status != PackageInstaller.STATUS_FAILURE_ABORTED) AppUpdater.recordFailure(ctx, ver);
        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show();
    }

    private static void notifyConfirm(Context ctx, Intent confirm, String ver) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "App updates",
                NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent pi = PendingIntent.getActivity(ctx, NOTE_ID, confirm,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String title = "Tap to finish installing VantaDNS" + (ver != null && !ver.isEmpty() ? " v" + ver : "");
        Notification note = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText("Android needs your confirmation to complete the update.")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        try { nm.notify(NOTE_ID, note); } catch (SecurityException ignored) { }
    }

    private static String mapFailure(int status, String msg) {
        String lower = msg == null ? "" : msg.toLowerCase(Locale.US);
        if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
            return "Update cancelled.";
        }
        if (lower.contains("incompatible") || lower.contains("signatures") || lower.contains("certificate")) {
            return "Installed build has a different signing key (old debug build). Uninstall once and install the release APK; future updates will work automatically.";
        }
        if (lower.contains("downgrade") || lower.contains("version")) {
            return "Cannot install: the installed version is newer or conflicts.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_CONFLICT) {
            return "Installed build has a different signing key (old debug build). Uninstall once and install the release APK; future updates will work automatically.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE) {
            return "Update is incompatible with this device or installed version.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_STORAGE) {
            return "Not enough storage space to install the update.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) {
            return "Installation was blocked by system or device policy.";
        }
        if (status == PackageInstaller.STATUS_FAILURE_INVALID) {
            return "Update package is invalid.";
        }
        return "Update failed" + (msg != null && !msg.isEmpty() ? ": " + msg : ".");
    }

    private static void cleanupApk(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir != null) new File(dir, "update.apk").delete();
        new File(ctx.getCacheDir(), "update.apk").delete();
    }
}
