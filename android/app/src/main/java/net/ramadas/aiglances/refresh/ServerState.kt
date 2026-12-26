package net.ramadas.aiglances.refresh

import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.DEMO_ADDRESS
import net.ramadas.aiglances.data.PausedServer
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.Server
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.providers.ServerReading
import kotlin.random.Random

/** Takes over an answer from the server. Providers with their own key are left alone. */
fun AppState.withServerReadings(readings: Map<ProviderId, ServerReading>, time: Long, fetchedAt: Long = time): AppState {
    val server = server ?: return this
    val own = accounts.filterValues { !it.fromServer }
    val ours = readings.filterKeys { it !in own }
    val present = ours.filterValues { !it.isMissing }
    return copy(
        server = server.copy(
            attemptedAt = time,
            fetchedAt = fetchedAt,
            error = null,
            missing = ours.filterValues { it.isMissing }.mapValues { it.value.message.orEmpty() },
        ),
        accounts = own + present.mapValues { Account(connectedAt = server.connectedAt, fromServer = true) },
        usage = usage.filterKeys { it in own } + present.mapValues { (id, reading) ->
            // A server that was restarted has no old figures, but this device may.
            val previous = usage[id]?.takeIf { reading.report == null && accounts[id]?.fromServer == true }
            UsageRecord(
                report = reading.report ?: previous?.report,
                fetchedAt = previous?.fetchedAt ?: reading.readAt,
                attemptedAt = time,
                error = reading.error,
                message = reading.message,
            )
        },
    )
}

/** Keeps the last figures of all the server's providers and marks them with [error]. */
fun AppState.withServerFailure(error: UsageError, time: Long): AppState = copy(
    server = server?.copy(attemptedAt = time, error = error),
    usage = usage.mapValues { (id, record) ->
        if (accounts[id]?.fromServer == true) record.copy(attemptedAt = time, error = error, message = null) else record
    },
)

/** Starts the demo in place of the server. A real one is kept for [withoutServer]. */
fun AppState.withDemo(time: Long, random: Random): AppState {
    val real = server?.takeUnless { it.isDemo }
    val ids = accounts.filterValues { it.fromServer }.keys
    return withoutServerAccounts().copy(
        server = Server(DEMO_ADDRESS, connectedAt = time),
        paused = if (real == null) paused else PausedServer(real, accounts.filterKeys { it in ids }, usage.filterKeys { it in ids }),
    ).withNextDemoReadings(time, random)
}

fun AppState.withNextDemoReadings(time: Long, random: Random): AppState =
    withServerReadings(DemoServer.readings(usage.filterKeys { isDemo(it) }, time, random), time)

/** Disconnects the server. After the demo, the real one is back with the figures it had. */
fun AppState.withoutServer(): AppState {
    val own = withoutServerAccounts().copy(server = null, paused = null)
    val back = paused ?: return own
    return own.copy(server = back.server, accounts = back.accounts + own.accounts, usage = back.usage + own.usage)
}

private fun AppState.withoutServerAccounts(): AppState {
    val own = accounts.filterValues { !it.fromServer }
    return copy(accounts = own, usage = usage.filterKeys { it in own })
}
