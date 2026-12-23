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
import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageException
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.data.UsageReport
import net.ramadas.aiglances.providers.Providers
import net.ramadas.aiglances.providers.UsageAdapter
import net.ramadas.aiglances.providers.UsageRequest

/** Connects providers and keeps one shared reading per provider, however many widgets show it. */
class UsageRepository(
    private val store: DataStore<AppState>,
    private val credentials: CredentialStore,
    private val http: Http,
    private val scope: CoroutineScope,
    private val isOnline: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    private val adapter: (ProviderId) -> UsageAdapter? = { Providers[it].adapter },
) {
    private val lock = Mutex()
    private val running = mutableMapOf<ProviderId, Deferred<Unit>>()

    private val _refreshing = MutableStateFlow(emptySet<ProviderId>())
    val refreshing: StateFlow<Set<ProviderId>> = _refreshing.asStateFlow()

    /**
     * Refreshes [ids] and returns when all are done. A provider that is already being refreshed is not asked twice;
     * this call waits for that answer instead.
     */
    suspend fun refresh(ids: Collection<ProviderId>) {
        lock.withLock {
            ids.distinct().map { id ->
                running[id]?.takeIf { it.isActive } ?: scope.async { refreshOne(id) }.also { running[id] = it }
            }
        }.awaitAll()
    }

    /** Checks [key] with the provider and saves it only when it works. Returns what went wrong, or null. */
    suspend fun connect(id: ProviderId, key: String, monthlyAllowance: Int?): UsageError? {
        if (!isOnline()) return UsageError.OFFLINE
        val time = now()
        val report = try {
            adapter(id)!!.fetch(UsageRequest(key, time, monthlyAllowance = monthlyAllowance), http)
        } catch (e: UsageException) {
            return e.error
        }
        credentials.set(id, key)
        store.updateData {
            it.copy(
                accounts = it.accounts + (id to Account(connectedAt = time, monthlyAllowance = monthlyAllowance)),
                usage = it.usage + (id to UsageRecord(report, fetchedAt = time, attemptedAt = time)),
            )
        }
        return null
    }

    suspend fun disconnect(id: ProviderId) {
        credentials.remove(id)
        store.updateData { it.copy(accounts = it.accounts - id, usage = it.usage - id) }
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
        val key = credentials.get(id) ?: throw UsageException(UsageError.SIGN_IN)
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
