package dev.airhand.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Android may defer this job. Startup and each export also retry expired files. */
class ExportCleanup : JobService() {
    companion object {
        private const val ID = 4201

        fun schedule(context: Context) {
            runCatching {
                val jobs = context.getSystemService(JobScheduler::class.java)
                if (jobs.getPendingJob(ID) == null) {
                    jobs.schedule(JobInfo.Builder(ID, ComponentName(context, ExportCleanup::class.java))
                        .setPeriodic(60 * 60_000L).build())
                }
            }
        }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val phone = application as PhoneApp
        phone.io.execute {
            phone.recorder.sweep(phone.exports)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true
}
