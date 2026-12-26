package net.ramadas.aiglances.refresh

import androidx.datastore.core.DataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.CredentialStore
import net.ramadas.aiglances.data.DEMO_ADDRESS
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.data.keyName
import net.ramadas.aiglances.providers.CompanionServer
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.providers.Relay
import net.ramadas.aiglances.providers.ServerReading
import net.ramadas.aiglances.providers.UsageAdapter
import net.ramadas.aiglances.providers.UsageRequest
import kotlin.random.Random

/**
 * Connects providers and the companion server, and keeps one shared reading per provider, however many widgets show it.
 * A key the user added for a provider wins over the server.
 */
class UsageRepository(
    private val store: DataStore<AppState>,
    private val credentials: CredentialStore,
    private val http: Http,
    private val scope: CoroutineScope,
    private val isOnline: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val adapter: (ProviderId) -> UsageAdapter? = { Providers[it].adapter },
) {
    private val lock = Mutex()

    /** The server is asked for all its providers at once, under the name null. */
    private val running = mutableMapOf<ProviderId?, Deferred<Unit>>()
    private var forcedServer: Deferred<Unit>? = null

    private val _refreshing = MutableStateFlow(emptySet<ProviderId>())
    val refreshing: StateFlow<Set<ProviderId>> = _refreshing.asStateFlow()

    /**
     * Refreshes [ids] and returns when all are done. A provider that is already being refreshed is not asked twice;
     * this call waits for that answer instead. One request covers all providers that come from the server.
     */
    suspend fun refresh(ids: Collection<ProviderId>, force: Boolean = false) {
        val accounts = store.data.first().accounts
        start(ids.map { id -> id.takeUnless { accounts[it]?.fromServer == true } }, force)
    }

    /** Asks the server, also when none of its providers is connected yet. */
    suspend fun refreshServer(force: Boolean = false) = start(listOf(null), force)

    private suspend fun start(names: List<ProviderId?>, force: Boolean = false) = lock.withLock {
        names.distinct().map { id ->
            val current = running[id]?.takeIf { it.isActive }
            if (id == null) {
                forcedServer?.takeIf { it.isActive } ?: if (force) {
                    scope.async {
                        current?.join()
                        askServer(force = true)
                    }.also { forcedServer = it }
                } else {
                    current ?: scope.async { askServer(force = false) }.also { running[id] = it }
                }
            } else {
                current ?: scope.async { refreshOne(id) }.also { running[id] = it }
            }
        }
    }.awaitAll()

    /** Checks [key] with the provider and saves it only when it works. Returns what went wrong, or null. */
    suspend fun connect(id: ProviderId, key: String, monthlyAllowance: Int?): UsageError? {
        if (!isOnline()) return UsageError.OFFLINE
        val time = now()
        val report = try {
            adapter(id)!!.fetch(UsageRequest(key, time, monthlyAllowance = monthlyAllowance), http)
        } catch (e: UsageException) {
            return e.error
        }
        credentials.set(id.keyName, key)
        store.updateData {
            it.copy(
                accounts = it.accounts + (id to Account(connectedAt = time, monthlyAllowance = monthlyAllowance)),
                usage = it.usage + (id to UsageRecord(report, fetchedAt = time, attemptedAt = time)),
            )
        }
        return null
    }

    /** Deletes the key for [id]. The server takes over when it has this provider. */
    suspend fun disconnect(id: ProviderId) {
        credentials.remove(id.keyName)
        val state = store.updateData { it.copy(accounts = it.accounts - id, usage = it.usage - id) }
        if (state.server != null) refreshServer()
    }

    /**
     * Checks the server at [url] and saves it only when it answers. Returns what went wrong, or null. The demo needs no
     * [token] and no connection. With [isRelay], [token] is a relay code.
     */
    suspend fun connectServer(url: String, token: String, isRelay: Boolean = false): UsageError? {
        if (url == DEMO_ADDRESS) {
            store.updateData { it.withDemo(now(), Random) }
            return null
        }
        if (!isOnline()) return UsageError.OFFLINE
        val time = now()
        // Our relay's address is never a server's own, and a relay code must not be sent there.
        val server = Server(url, connectedAt = time, isRelay = isRelay || url == Relay.URL)
        val readings = try {
            CompanionServer.fetch(url, token, server.isRelay, time, http)
        } catch (e: UsageException) {
            return e.error
        }
        val old = store.data.first()
        listOfNotNull(old.server, old.paused?.server).forEach { credentials.remove(it.keyName) }
        credentials.set(server.keyName, token)
        // The demo's figures are no last figures of this server.
        store.updateData { (if (it.server?.isDemo == true) it.withoutServer() else it).copy(server = server).withServerReadings(readings, time, fetchedAt(server, readings, time)) }
        return null
    }

    /** Deletes the server's token. The demo has none: when it ends, the server from before is connected again. */
    suspend fun disconnectServer() {
        store.data.first().server?.takeUnless { it.isDemo }?.let { credentials.remove(it.keyName) }
        store.updateData { it.withoutServer() }
    }

    /** Ends the demo and restores any server from before it. Calling it again after the demo has ended does nothing. */
    suspend fun leaveDemo() {
        store.updateData { if (it.server?.isDemo == true) it.withoutServer() else it }
    }

    /** The relay's answer is as old as its upload, which the newest reading is closest to. */
    private fun fetchedAt(server: Server, readings: Map<ProviderId, ServerReading>, time: Long) =
        if (server.isRelay) readings.values.maxOfOrNull { it.readAt }?.takeIf { it > 0 } ?: time else time

    private suspend fun askServer(force: Boolean) {
        val state = store.data.first()
        val server = state.server ?: return
        if (server.isDemo) {
            store.updateData { if (it.server?.isDemo == true) it.withNextDemoReadings(now(), Random) else it }
            return
        }
        val ids = state.accounts.filterValues { it.fromServer }.keys + server.missing.keys
        _refreshing.update { it + ids }
        try {
            val time = now()
            val outcome = runCatching {
                if (!isOnline()) throw UsageException(UsageError.OFFLINE)
                val token = credentials.get(server.keyName) ?: throw UsageException(UsageError.SIGN_IN)
                CompanionServer.fetch(server.url, token, server.isRelay, time, http, force = force)
            }
            val failure = outcome.exceptionOrNull()
            if (failure != null && failure !is UsageException) throw failure
            store.updateData {
                // The server was disconnected or replaced while this ran.
                if (it.server?.connectedAt != server.connectedAt) return@updateData it
                outcome.getOrNull()?.let { readings -> it.withServerReadings(readings, time, fetchedAt(server, readings, time)) }
                    ?: it.withServerFailure((failure as UsageException).error, time)
            }
        } finally {
            _refreshing.update { it - ids }
        }
    }

    private suspend fun refreshOne(id: ProviderId) {
        _refreshing.update { it + id }
        try {
            val state = store.data.first()
            val account = state.accounts[id] ?: return
            val previous = state.usage[id] ?: UsageRecord()
            // The provider asked for a pause; asking again sooner only makes it longer.
            if (now() < previous.retryAt) return
            val time = now()
            val outcome = runCatching { fetch(id, account, previous.report?.identity, time) }
            val failure = outcome.exceptionOrNull()
            if (failure != null && failure !is UsageException) throw failure
            store.updateData {
                // The provider was disconnected, or connected with another key, while this ran.
                if (it.accounts[id]?.connectedAt != account.connectedAt) return@updateData it
                it.copy(usage = it.usage + (id to previous.after(outcome.getOrNull(), failure as UsageException?, time)))
            }
        } finally {
            _refreshing.update { it - id }
        }
    }

    private suspend fun fetch(id: ProviderId, account: Account, identity: String?, time: Long): UsageReport {
        if (!isOnline()) throw UsageException(UsageError.OFFLINE)
        val key = credentials.get(id.keyName) ?: throw UsageException(UsageError.SIGN_IN)
        return adapter(id)!!.fetch(UsageRequest(key, time, identity, account.monthlyAllowance), http)
    }

    private companion object {
        const val DEFAULT_PAUSE = 15 * 60_000L

        fun UsageRecord.after(report: UsageReport?, failure: UsageException?, time: Long): UsageRecord =
            if (report != null) {
                UsageRecord(report, fetchedAt = time, attemptedAt = time)
            } else {
                copy(
                    attemptedAt = time,
                    error = failure!!.error,
                    retryAt = if (failure.error == UsageError.RATE_LIMITED) {
                        time + (failure.retryAfterMillis ?: DEFAULT_PAUSE)
                    } else {
                        0
                    },
                )
            }
    }
}
