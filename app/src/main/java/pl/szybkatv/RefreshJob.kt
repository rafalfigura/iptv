package pl.szybkatv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import pl.szybkatv.data.Vpn
import kotlin.concurrent.thread

/** A nightly refresh when the box is idle. Without a confirmed Surfshark it ends without downloading anything. */
class RefreshJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as App
        thread {
            // A tunnel that has been up for a while reports within a fraction of a second after the process starts; the check takes a few seconds.
            var n = 0
            while (app.vpn.state != Vpn.State.CONFIRMED && n++ < 30) Thread.sleep(1000)
            if (app.vpn.state != Vpn.State.CONFIRMED || app.playing) jobFinished(p, true)
            else app.refreshDue { app.publishNow(); jobFinished(p, false) }
        }
        return true
    }

    override fun onStopJob(p: JobParameters) = true

    companion object {
        fun schedule(context: Context) {
            val jobs = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            if (jobs.allPendingJobs.any { it.id == 1 }) return
            jobs.schedule(JobInfo.Builder(1, ComponentName(context, RefreshJob::class.java))
                .setPeriodic(24 * 3600_000L).setRequiresDeviceIdle(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
        }
    }
}
