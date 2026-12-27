package com.ettiancoder.xinghe;

import android.app.job.*;
import android.content.ComponentName;
import android.content.Context;

/** A periodic trigger only. It never starts the door service or submits an action. */
public final class DoorSyncJob extends JobService {
    static final int JOB = 8021;
    static final long INTERVAL = 4 * 60 * 60_000L;
    private JobParameters current;

    static boolean reconcile(Context c) {
        try {
            JobScheduler jobs = c.getSystemService(JobScheduler.class);
            if (!DoorSync.configured(c)) {
                jobs.cancel(JOB);
                return true;
            }
            if (jobs.getPendingJob(JOB) != null) return true;
            JobInfo spec = new JobInfo.Builder(JOB,new ComponentName(c,DoorSyncJob.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true).setPeriodic(INTERVAL)
                    .setBackoffCriteria(15 * 60_000L,JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build();
            return jobs.schedule(spec) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException unavailable) { return false; }
    }

    @Override public boolean onStartJob(JobParameters p) {
        current = p;
        getMainExecutor().execute(() -> {
            if (current != p) return;
            DoorSync.periodic(this, retry -> {
                if (current != p) return;
                current = null;
                jobFinished(p,retry);
            });
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters p) {
        if (current == null || current.getJobId() != p.getJobId()) return false;
        current = null;
        DoorSync.cancelScheduled();
        return DoorSync.configured(this);
    }
}
