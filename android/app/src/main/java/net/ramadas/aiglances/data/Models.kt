package net.ramadas.aiglances.data

import kotlinx.serialization.Serializable

/** The AI services the app knows. Names are saved in the state file, so never rename an entry. */
@Serializable
enum class ProviderId { CLAUDE, CHATGPT, ANTIGRAVITY, META, COPILOT, OPENCODE_GO, COMMAND_CODE, DEEPSEEK, ZAI, DEVIN, CAPY, GROK, OPENROUTER }

@Serializable
enum class UsageWindow { FIVE_HOUR, DAILY, WEEKLY, MONTHLY, BALANCE }

/** An absolute figure, for providers that report no percentage. [currency] is null for credits. */
@Serializable
data class Amount(val value: Double, val currency: String? = null, val isUsed: Boolean = false)

/** One usage figure as the provider reported it. [percent] is null when it gave no limit to compare with. */
@Serializable
data class Meter(
    val window: UsageWindow,
    val percent: Double? = null,
    val amount: Amount? = null,
    val resetsAt: Long? = null,
    /** A separate allowance for tools (z.ai's MCP calls), not the main plan limit. */
    val toolsOnly: Boolean = false,
    /** What the limit covers when that isn't the whole plan, like a group of models. */
    val scope: String? = null,
)

/**
 * A successful reading. [identity] is what the provider calls the account behind the key (a login or organisation
 * ID), kept so that later refreshes can skip looking it up.
 */
@Serializable
data class UsageReport(val meters: List<Meter>, val identity: String? = null)

@Serializable
enum class UsageError {
    /** The key was rejected; only a new key helps. */
    SIGN_IN,

    /** The key is valid but can't read usage, for example because the plan ended. */
    NO_ACCESS,
    RATE_LIMITED,
    OFFLINE,

    /** The provider answered with an error or not at all. */
    UNAVAILABLE,

    /** The answer had a shape this version doesn't know. */
    UNREADABLE,

    /** Something has to be fixed on the companion server; [UsageRecord.message] says what. */
    ON_SERVER,

    /** Plain HTTP to an address outside private networks, which the app doesn't use. */
    INSECURE,
}

class UsageException(val error: UsageError, val retryAfterMillis: Long? = null) : Exception(error.name)

/** The last good [report] stays when a refresh fails; [error] then says why it is old. */
@Serializable
data class UsageRecord(
    val report: UsageReport? = null,
    val fetchedAt: Long = 0,
    val attemptedAt: Long = 0,
    val error: UsageError? = null,
    val retryAt: Long = 0,
    /** The companion server's own words about [error]. */
    val message: String? = null,
)

/** A connected provider. Its key, if it has one, is in [CredentialStore]. */
@Serializable
data class Account(
    val connectedAt: Long,
    /** Monthly allowance typed in by the user, for providers that report use but no limit. */
    val monthlyAllowance: Int? = null,
    /** Read by the companion server, not with a key on this device. */
    val fromServer: Boolean = false,
)

/** The connected companion server. Its token is in [CredentialStore]. The demo is one too, with [DEMO_ADDRESS] and no token. */
@Serializable
data class Server(
    val url: String,
    val connectedAt: Long,
    /** The last time it was asked, and the last time it answered. */
    val attemptedAt: Long = 0,
    val fetchedAt: Long = 0,
    val error: UsageError? = null,
    /** Providers that aren't set up on the server, with its reason. */
    val missing: Map<ProviderId, String> = emptyMap(),
    /** [url] is the relay, and the token is a relay code. */
    val isRelay: Boolean = false,
) {
    val isDemo: Boolean get() = url == DEMO_ADDRESS
}

/** The real server and its last figures, kept for when the demo ends. Its token stays in [CredentialStore]. */
@Serializable
data class PausedServer(val server: Server, val accounts: Map<ProviderId, Account>, val usage: Map<ProviderId, UsageRecord>)

@Serializable
enum class WidgetKind { SQUARE, BAR, LIST }

@Serializable
enum class WidgetTheme(val defaultTransparency: Int) { MATERIAL(0), GLASS(30) }

@Serializable
enum class SquareStyle { NUMBER, PIE }

@Serializable
enum class ListStyle { DEFAULT, COMPACT }

@Serializable
enum class BarColorMode { USAGE, PROVIDER }

@Serializable
enum class BorderStyle { DEFAULT, BLACK, NONE }

@Serializable
enum class AvatarStyle { LOGO, INITIALS }

@Serializable
enum class LogoColorMode { MONOCHROME, COLORED }

@Serializable
data class WidgetConfig(
    val kind: WidgetKind,
    /** In the order the widget shows them. */
    val providers: List<ProviderId> = emptyList(),
    /** Null shows the limit closest to running out. */
    val window: UsageWindow? = null,
    val style: SquareStyle = SquareStyle.PIE,
    val theme: WidgetTheme = WidgetTheme.MATERIAL,
    /** Opaque RGB color, or null to follow the system colors. */
    val background: Int? = null,
    /** Percent, or null for the theme's default. */
    val transparency: Int? = null,
    val intervalMinutes: Int = DEFAULT_INTERVAL,
    val showReset: Boolean = true,
    val listStyle: ListStyle = ListStyle.DEFAULT,
    val barColorMode: BarColorMode = BarColorMode.USAGE,
    val providerColors: Map<ProviderId, Int> = emptyMap(),
    val borderStyle: BorderStyle = BorderStyle.DEFAULT,
    val avatarStyle: AvatarStyle = AvatarStyle.LOGO,
    val logoColorMode: LogoColorMode = LogoColorMode.MONOCHROME,
) {
    val effectiveTransparency: Int get() = transparency ?: theme.defaultTransparency

    /** Adds [id] at the end, or takes it out. The others keep their order. */
    fun toggle(id: ProviderId) = copy(providers = if (id in providers) providers - id else providers + id)

    /** Puts [id] at [index], or at the nearest end. */
    fun move(id: ProviderId, index: Int): WidgetConfig {
        if (id !in providers) return this
        val others = providers - id
        val at = index.coerceIn(0, others.size)
        return copy(providers = others.take(at) + id + others.drop(at))
    }

    companion object {
        const val DEFAULT_INTERVAL = 30

        /** Android runs periodic work at most every 15 minutes. */
        val INTERVALS = listOf(15, 30, 60, 180, 360)
    }
}

@Serializable
data class AppState(
    val accounts: Map<ProviderId, Account> = emptyMap(),
    val usage: Map<ProviderId, UsageRecord> = emptyMap(),
    /** Keyed by app widget ID. */
    val widgets: Map<Int, WidgetConfig> = emptyMap(),
    val server: Server? = null,
    /** Only while the demo runs. */
    val paused: PausedServer? = null,
) {
    /** Whether the figures of [id] are made up. A provider with its own key shows real ones, also during the demo. */
    fun isDemo(id: ProviderId): Boolean = server?.isDemo == true && accounts[id]?.fromServer == true

    /** What a widget shows before it was set up: the first connected provider, or all of them in a list. */
    fun defaultConfig(kind: WidgetKind): WidgetConfig {
        val connected = accounts.entries.sortedBy { it.value.connectedAt }.map { it.key }
        return WidgetConfig(kind, if (kind == WidgetKind.LIST) connected else connected.take(1))
    }
}
