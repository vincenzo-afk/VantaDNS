package com.vantadns.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import java.util.List;
import java.util.Map;

/** Weekly "You blocked N trackers" notification, then starts a fresh week. */
public class DigestJob extends JobService {
    private static final int ID = 8;
    private static final String CHANNEL = "digest";

    static void schedule(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        android.app.job.JobInfo existing = js.getPendingJob(ID);
        if (existing != null) {
            // v3.0 mistakenly registered the app-update job under this id; reclaim it.
            if (DigestJob.class.getName().equals(existing.getService().getClassName())) return;
            js.cancel(ID);
        }
        try {
            js.schedule(new JobInfo.Builder(ID, new ComponentName(ctx, DigestJob.class))
                    .setPeriodic(7L * 24 * 60 * 60 * 1000)
                    .setPersisted(true)
                    .build());
        } catch (RuntimeException ignored) { }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        Stats.flush(this);
        if (getSharedPreferences("vanta", 0).getBoolean("digest", true)) notifyDigest(this);
        Stats.resetWeek(this);
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return false; }

    static void notifyDigest(Context ctx) {
        long n = Stats.weekBlocked(ctx);
        if (n == 0) return;
        StringBuilder top = new StringBuilder();
        List<Map.Entry<String, Long>> co = Stats.weekCompanies(ctx);
        for (int i = 0; i < Math.min(3, co.size()); i++)
            top.append(i == 0 ? "" : "  ·  ").append(co.get(i).getKey()).append(' ').append(co.get(i).getValue());
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Weekly digest",
                NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(ctx, 0, new Intent(ctx, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        String saved = Stats.formatBytes(n * Stats.AVG_BLOCKED_BYTES);
        Notification note = new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(String.format("You blocked %,d ads & trackers this week", n))
                .setContentText(top.length() > 0 ? top.toString() : "~" + saved + " of ad traffic skipped")
                .setStyle(new Notification.BigTextStyle().bigText(
                        (top.length() > 0 ? top + "\n" : "") + "~" + saved + " of ad traffic skipped (estimate)"))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build();
        try { nm.notify(ID, note); } catch (SecurityException ignored) { } // notifications denied
    }
}
