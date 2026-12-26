package net.ramadas.aiglances.refresh

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PersistableBundle
import android.os.PowerManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.ramadas.aiglances.App
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError

/**
 * Background refreshes on the platform's JobScheduler: one inexact periodic job for all widgets, which the system
 * batches with other apps' work. There are no alarms and no services that stay running.
 */
class RefreshJobs(private val context: Context) {
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    val isBatterySaver: Boolean get() = power.isPowerSaveMode

    val isOnline: Boolean
        get() = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

    /** Makes the periodic job match what is on the home screen. Does nothing when it already does. */
    fun update(state: AppState) {
        val minutes = RefreshPolicy.periodMinutes(state, isBatterySaver)
        val current = scheduler.getPendingJob(PERIODIC)
        if (minutes == null) {
            if (current != null) scheduler.cancel(PERIODIC)
            scheduler.cancel(WHEN_ONLINE)
            return
        }
        val period = minutes * 60_000L
        if (current?.intervalMillis == period) return
        // No network condition: a run without a connection just marks the widgets offline, see [refreshWhenOnline].
        scheduler.schedule(job(PERIODIC).setPeriodic(period, period / 4).setPersisted(true).build())
    }

    /** Refreshes [ids] as soon as possible, for a tap on a widget. */
    fun refreshNow(ids: Collection<ProviderId>, force: Boolean = false) {
        val extras = PersistableBundle().apply {
            putStringArray(EXTRA_IDS, ids.map { it.name }.toTypedArray())
            putBoolean(EXTRA_FORCE, force)
        }
        // One job per set of providers, so a second tap elsewhere doesn't replace the first.
        val id = NOW + 2 * ids.sumOf { 1 shl it.ordinal } + if (force) 1 else 0
        val expedited = scheduler.schedule(job(id).setExpedited(true).setExtras(extras).build())
        // The system limits how many expedited jobs an app gets.
        if (expedited == JobScheduler.RESULT_FAILURE) scheduler.schedule(job(id).setExtras(extras).build())
    }

    /** Catches up once there is a connection again, instead of trying in vain until then. */
    fun refreshWhenOnline() {
        if (scheduler.getPendingJob(WHEN_ONLINE) != null) return
        scheduler.schedule(job(WHEN_ONLINE).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(context, RefreshJobService::class.java))

    companion object {
        const val PERIODIC = 1
        const val WHEN_ONLINE = 2
        const val NOW = 1000
        const val EXTRA_IDS = "ids"
        const val EXTRA_FORCE = "force"
    }
}

class RefreshJobService : JobService() {
    private val work = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as App
        work[params.jobId] = app.scope.launch {
            try {
                val state = app.store.data.first()
                val tapped = params.extras.getStringArray(RefreshJobs.EXTRA_IDS)?.map(ProviderId::valueOf)
                val ids = tapped ?: when (params.jobId) {
                    RefreshJobs.WHEN_ONLINE -> state.usage.filterValues { it.error == UsageError.OFFLINE }.keys
                    else -> RefreshPolicy.due(state, app.jobs.isBatterySaver, System.currentTimeMillis())
                }
                app.refresh(ids, force = params.extras.getBoolean(RefreshJobs.EXTRA_FORCE))
            } finally {
                jobFinished(params, false)
            }
            // Battery saver may have been switched since. Rescheduling a running job would stop it, so do it last.
            app.jobs.update(app.store.data.first())
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work.remove(params.jobId)?.cancel()
        // The periodic job comes back by itself.
        return params.jobId != RefreshJobs.PERIODIC
    }
}
