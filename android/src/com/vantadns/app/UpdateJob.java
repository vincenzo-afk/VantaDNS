package com.vantadns.app;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

/**
 * Two periodic jobs:
 * - BLOCKLISTS (weekly, any network): refreshes blocklists if the user enabled it.
 * - APP_UPDATE (every ~12 h, any network): checks for a required app update and notifies.
 */
public class UpdateJob extends JobService {
    static { Resolver.configureHttp(); } // before any HTTP connection is made
    private static final int BLOCKLISTS = 7;
    private static final int APP_UPDATE = 9; // 8 is DigestJob's id

    static void schedule(Context ctx) {
        JobScheduler js = (JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        try {
            // Weekly blocklist refresh runs on Wi-Fi OR mobile data (a few MB a week).
            // Phones that scheduled the old Wi-Fi-only job get it replaced once.
            JobInfo old = js.getPendingJob(BLOCKLISTS);
            @SuppressWarnings("deprecation")
            boolean wifiOnly = old != null && old.getNetworkType() == JobInfo.NETWORK_TYPE_UNMETERED;
            if (wifiOnly) js.cancel(BLOCKLISTS);
            if (old == null || wifiOnly) {
                js.schedule(new JobInfo.Builder(BLOCKLISTS, new ComponentName(ctx, UpdateJob.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(7L * 24 * 60 * 60 * 1000)
                        .setPersisted(true)
                        .build());
            }
            if (BuildFlags.UPDATER_ENABLED && js.getPendingJob(APP_UPDATE) == null) {
                js.schedule(new JobInfo.Builder(APP_UPDATE, new ComponentName(ctx, UpdateJob.class))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(12L * 60 * 60 * 1000)
                        .setPersisted(true)
                        .build());
            }
        } catch (RuntimeException ignored) {
            // Never let background-update scheduling take the app down.
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        int id = params.getJobId();
        new Thread(() -> {
            boolean retry = false;
            if (id == BLOCKLISTS) {
                try {
                    if (getSharedPreferences("vanta", 0).getBoolean("list_auto", false)) Blocklist.update(this);
                    Resolver.clearCache();
                } catch (Exception e) {
                    retry = true;
                }
            } else {
                try {
                    AppUpdater.backgroundCheck(this);
                } catch (Throwable ignored) {
                }
            }
            jobFinished(params, retry);
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) { return true; }
}
