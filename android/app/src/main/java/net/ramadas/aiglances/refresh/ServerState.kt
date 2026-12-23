package net.ramadas.aiglances.refresh

import net.ramadas.aiglances.data.Account
import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError
import net.ramadas.aiglances.data.UsageRecord
import net.ramadas.aiglances.providers.ServerReading

/** Takes over an answer from the server. Providers with their own key are left alone. */
fun AppState.withServerReadings(readings: Map<ProviderId, ServerReading>, time: Long): AppState {
    val server = server ?: return this
    val own = accounts.filterValues { !it.fromServer }
    val ours = readings.filterKeys { it !in own }
    val present = ours.filterValues { !it.isMissing }
    return copy(
        server = server.copy(
            attemptedAt = time,
            fetchedAt = time,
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

fun AppState.withoutServerAccounts(): AppState {
    val own = accounts.filterValues { !it.fromServer }
    return copy(accounts = own, usage = usage.filterKeys { it in own })
}
