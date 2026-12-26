package net.ramadas.aiglances

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.net.ConnectivityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.WidgetConfig
import net.ramadas.aiglances.data.WidgetKind
import net.ramadas.aiglances.refresh.RefreshJobs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities

/** What the widget's refresh button asks of Android. */
@RunWith(RobolectricTestRunner::class)
@Config(application = App::class, sdk = [36])
class RefreshJobsTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val zai = listOf(ProviderId.ZAI)

    private val whenOnline: JobInfo? get() = scheduler.getPendingJob(RefreshJobs.WHEN_ONLINE)
    private val tapped: JobInfo? get() = scheduler.allPendingJobs.firstOrNull { it.id >= RefreshJobs.NOW }
    private val JobInfo.isForced get() = extras.getBoolean(RefreshJobs.EXTRA_FORCE)

    @Before
    fun setUp() = runBlocking<Unit> {
        app.store.updateData {
            AppState(
                accounts = mapOf(ProviderId.ZAI to Account(connectedAt = 1)),
                usage = mapOf(ProviderId.ZAI to UsageRecord(fetchedAt = 1, attemptedAt = 1)),
                widgets = mapOf(1 to WidgetConfig(WidgetKind.BAR, zai)),
            )
        }
    }

    /** What an app sees of the phone's connection while Android keeps it off the network. */
    private fun block() = shadowOf(connectivity).run {
        setNetworkCapabilities(connectivity.activeNetwork, ShadowNetworkCapabilities.newInstance())
    }

    private suspend fun waitForTapped(): JobInfo = withTimeout(2_000) {
        while (tapped == null) delay(10)
        tapped!!
    }

    @Test
    fun `a tap runs in an expedited job that says it needs the network`() = runBlocking {
        val call = async(Dispatchers.Default) { app.refreshNow(zai, force = true) }
        val job = waitForTapped()
        // Without the network, Android 15 and later keep the job offline on battery saver and in Doze.
        assertNotNull(job.requiredNetwork)
        assertEquals(true, job.isExpedited)
        assertEquals(true, job.isForced)
        app.jobs.onStarted(job.id)
        call.await()
        assertNull(app.store.data.first().usage[ProviderId.ZAI]?.error)
        assertNull(whenOnline)
    }

    @Test
    fun `without a connection a tap says so at once and is made up for later`() = runBlocking {
        shadowOf(connectivity).setActiveNetworkInfo(null)
        withTimeout(1_500) { app.refreshNow(zai, force = true) }
        assertEquals(UsageError.OFFLINE, app.store.data.first().usage[ProviderId.ZAI]?.error)
        assertNull(tapped)
        assertEquals(true, whenOnline?.isForced)
        assertEquals(true, whenOnline?.isExpedited)
        assertNotNull(whenOnline?.requiredNetwork)
    }

    @Test
    fun `a tap whose job can't start doesn't wait for it`() = runBlocking {
        block()
        withTimeout(8_000) { app.refreshNow(zai, force = true) }
        assertEquals(UsageError.OFFLINE, app.store.data.first().usage[ProviderId.ZAI]?.error)
        assertNull(tapped)
        assertEquals(true, whenOnline?.isForced)
    }

    @Test
    fun `an app that Android keeps off the network waits for it a moment`() = runBlocking {
        block()
        assertEquals(false, app.jobs.isOnline)
        assertEquals(true, app.jobs.hasNetwork)
        val call = async(Dispatchers.Default) { app.refresh(zai) }
        val callbacks = shadowOf(connectivity).networkCallbacks
        withTimeout(1_000) { while (callbacks.isEmpty()) delay(10) }
        callbacks.first().onBlockedStatusChanged(connectivity.activeNetwork!!, false)
        call.await()
        // It got past the check of the connection: there is no key here.
        assertEquals(UsageError.SIGN_IN, app.store.data.first().usage[ProviderId.ZAI]?.error)
        assertEquals(0, callbacks.size)
    }

    @Test
    fun `two taps in a row share one job`() = runBlocking {
        val calls = List(2) { async(Dispatchers.Default) { app.jobs.refreshNow(zai, force = true) } }
        val job = waitForTapped()
        delay(200)
        app.jobs.onStarted(job.id)
        assertEquals(listOf(true, true), withTimeout(1_000) { calls.map { it.await() } })
        val late = List(2) { async(Dispatchers.Default) { app.jobs.refreshNow(zai, force = true) } }
        assertEquals(listOf(false, false), late.map { it.await() })
        assertNull(tapped)
    }

    @Test
    fun `a forced catch-up replaces a plain one, not the other way round`() {
        app.jobs.refreshWhenOnline()
        assertEquals(false, whenOnline?.isForced)
        app.jobs.refreshWhenOnline(force = true)
        assertEquals(true, whenOnline?.isForced)
        app.jobs.refreshWhenOnline()
        assertEquals(true, whenOnline?.isForced)
    }
}
