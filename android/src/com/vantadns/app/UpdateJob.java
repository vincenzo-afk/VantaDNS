package com.vantadns.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/** Refreshes the blocklists about once a week, only on Wi-Fi/unmetered networks. */
public class UpdateJob extends JobService {
    private static final int ID = 7;

    static void schedule(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null || js.getPendingJob(ID) != null) return;
        try {
            js.schedule(new JobInfo.Builder(ID, new ComponentName(ctx, UpdateJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(7L * 24 * 60 * 60 * 1000)
                .setPersisted(true)
                .build());
        } catch (RuntimeException ignored) {
            // Never let background-update scheduling take the app down.
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        new Thread(() -> {
            boolean ok;
            try {
                if (getSharedPreferences("vanta", 0).getBoolean("list_auto", false)) Blocklist.update(this);
                Resolver.clearCache();
                ok = true;
            } catch (Exception e) {
                ok = false;
            }
            try {
                AppUpdater.backgroundCheck(this);
            } catch (Throwable ignored) {
            }
            jobFinished(params, !ok);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
