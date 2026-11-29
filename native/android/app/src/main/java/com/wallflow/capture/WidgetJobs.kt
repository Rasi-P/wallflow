package com.wallflow.capture

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.TimeUnit

internal object WidgetJobs {
    private const val REFRESH = 4140
    private const val PERIODIC = 4141

    private fun job(context: Context, id: Int) =
        JobInfo.Builder(id, ComponentName(context, WidgetRefreshService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)

    fun request(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(REFRESH) == null) {
            scheduler.schedule(job(context, REFRESH).setMinimumLatency(1_000)
                .setBackoffCriteria(30_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        }
    }

    fun maintain(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!CaptureWidget.hasRecentLayouts(context)) {
            scheduler.cancel(PERIODIC)
        } else if (scheduler.getPendingJob(PERIODIC) == null) {
            scheduler.schedule(job(context, PERIODIC).setPeriodic(TimeUnit.MINUTES.toMillis(45)).build())
        }
    }
}

class WidgetRefreshService : JobService() {
    private val running = mutableSetOf<JobParameters>()

    override fun onStartJob(params: JobParameters): Boolean {
        running.add(params)
        (application as WallflowApplication).refreshWidgets { synced ->
            if (running.remove(params)) jobFinished(params, !synced)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params)
        return true
    }
}
