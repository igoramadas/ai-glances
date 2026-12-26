package net.ramadas.aiglances.refresh

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PersistableBundle
import android.os.PowerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import net.ramadas.aiglances.App
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import java.util.concurrent.ConcurrentHashMap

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

    /** Also true while Android keeps this app off the network, which looks like no connection to [isOnline]. */
    @Suppress("DEPRECATION") // Nothing newer tells the two apart without waiting.
    val hasNetwork: Boolean get() = connectivity.activeNetworkInfo != null

    /** Jobs for a tap that haven't started yet. */
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()

    /**
     * Like [isOnline], but gives Android a moment to let this app on the network. It is blocked in the background, and a
     * job can start before that ends.
     */
    suspend fun awaitOnline(): Boolean {
        if (isOnline) return true
        if (!hasNetwork) return false
        val unblocked = CompletableDeferred<Unit>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (!blocked) unblocked.complete(Unit)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        return try {
            withTimeoutOrNull(UNBLOCK_TIMEOUT) { unblocked.await() } != null
        } finally {
            connectivity.unregisterNetworkCallback(callback)
        }
    }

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

    /**
     * Refreshes [ids] in a job that runs at once, also on battery saver and in Doze. False when it can't start: then there
     * is no such job anymore.
     */
    suspend fun refreshNow(ids: Collection<ProviderId>, force: Boolean = false): Boolean {
        val extras = PersistableBundle().apply {
            putStringArray(EXTRA_IDS, ids.map { it.name }.toTypedArray())
            putBoolean(EXTRA_FORCE, force)
        }
        // One job per set of providers, so a second tap elsewhere doesn't replace the first.
        val id = NOW + 2 * ids.sumOf { 1 shl it.ordinal } + if (force) 1 else 0
        val started = CompletableDeferred<Boolean>()
        // A second tap before the first one's job started waits for the same job.
        waiting.putIfAbsent(id, started)?.let { return it.await() }
        scheduleOnline(id, extras, expedited = true)
        withTimeoutOrNull(START_TIMEOUT) { started.await() }
        // Not there anymore when it did start.
        if (!waiting.remove(id, started)) return true
        scheduler.cancel(id)
        started.complete(false)
        return false
    }

    fun onStarted(id: Int) {
        waiting.remove(id)?.complete(true)
    }

    /** Catches up once there is a connection again, instead of trying in vain until then. With [force], in place of a tap. */
    fun refreshWhenOnline(force: Boolean = false) {
        val current = scheduler.getPendingJob(WHEN_ONLINE)
        if (current != null && (current.extras.getBoolean(EXTRA_FORCE) || !force)) return
        scheduleOnline(WHEN_ONLINE, PersistableBundle().apply { putBoolean(EXTRA_FORCE, force) }, expedited = force)
    }

    /**
     * A job that needs a connection. Android 15 and later let an [expedited] job on the network during battery saver and
     * Doze only when it says that it needs one.
     */
    private fun scheduleOnline(id: Int, extras: PersistableBundle, expedited: Boolean) {
        fun schedule(expedited: Boolean) = scheduler.schedule(
            job(id).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExpedited(expedited).setExtras(extras).build(),
        )
        // The system limits how many expedited jobs an app gets.
        if (schedule(expedited) == JobScheduler.RESULT_FAILURE && expedited) schedule(expedited = false)
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(context, RefreshJobService::class.java))

    companion object {
        const val PERIODIC = 1
        const val WHEN_ONLINE = 2
        const val NOW = 1000
        const val EXTRA_IDS = "ids"
        const val EXTRA_FORCE = "force"
        private const val START_TIMEOUT = 3_000L
        private const val UNBLOCK_TIMEOUT = 2_000L
    }
}

class RefreshJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as App
        app.jobs.onStarted(params.jobId)
        app.scope.launch {
            var again = false
            try {
                val state = app.store.data.first()
                val tapped = params.extras.getStringArray(RefreshJobs.EXTRA_IDS)?.map(ProviderId::valueOf)
                val ids = tapped ?: when (params.jobId) {
                    RefreshJobs.WHEN_ONLINE -> state.usage.filterValues { it.error == UsageError.OFFLINE }.keys
                    else -> RefreshPolicy.due(state, app.jobs.isBatterySaver, System.currentTimeMillis())
                }
                app.refresh(ids, force = params.extras.getBoolean(RefreshJobs.EXTRA_FORCE))
                // While this job runs, [RefreshJobs.refreshWhenOnline] takes it for one that is still to come.
                again = params.jobId == RefreshJobs.WHEN_ONLINE &&
                    app.store.data.first().usage.values.any { it.error == UsageError.OFFLINE }
            } finally {
                jobFinished(params, again)
            }
            // Battery saver may have been switched since. Rescheduling a running job would stop it, so do it last.
            app.jobs.update(app.store.data.first())
        }
        return true
    }

    /**
     * The connection was lost, for example. What runs still ends, so that a widget doesn't stay in its refreshing state.
     * The periodic job comes back by itself.
     */
    override fun onStopJob(params: JobParameters): Boolean = params.jobId != RefreshJobs.PERIODIC
}
