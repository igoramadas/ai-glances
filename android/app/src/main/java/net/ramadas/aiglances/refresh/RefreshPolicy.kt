package net.ramadas.aiglances.refresh

import net.ramadas.aiglances.data.AppState
import net.ramadas.aiglances.data.ProviderId
import net.ramadas.aiglances.data.UsageError

/** Decides what to refresh and how often. Pure, so that the battery rules are easy to test. */
object RefreshPolicy {
    /** On battery saver every interval doubles. */
    fun effectiveMinutes(minutes: Int, batterySaver: Boolean): Int = if (batterySaver) minutes * 2 else minutes

    /**
     * How often each provider is refreshed, in minutes: as often as the most eager widget showing it asks for.
     * Providers no widget shows are not polled, nor are those waiting for a new key or server token.
     */
    fun intervals(state: AppState, batterySaver: Boolean): Map<ProviderId, Int> = buildMap {
        state.widgets.values.forEach { widget ->
            val minutes = effectiveMinutes(widget.intervalMinutes, batterySaver)
            widget.providers
                .filter { it in state.accounts && state.usage[it]?.error != UsageError.SIGN_IN }
                .forEach { merge(it, minutes, ::minOf) }
        }
    }

    /** How often to wake up, or null when there is nothing to poll. */
    fun periodMinutes(state: AppState, batterySaver: Boolean): Int? = intervals(state, batterySaver).values.minOrNull()

    /**
     * Providers whose interval has passed. The system may run a period up to a quarter early to batch work, so
     * slightly early counts as due.
     */
    fun due(state: AppState, batterySaver: Boolean, now: Long): Set<ProviderId> =
        intervals(state, batterySaver).filter { (id, minutes) ->
            val last = state.usage[id]?.attemptedAt ?: 0
            // A clock that was set back must not stop the refreshes.
            now < last || now - last >= minutes * 60_000L * 7 / 10
        }.keys
}
