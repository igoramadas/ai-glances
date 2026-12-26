package net.ramadas.aiglances.providers

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import net.ramadas.aiglances.R
import net.ramadas.aiglances.data.ProviderId

/** How this app may read a provider's usage without the companion server. */
enum class Route { OFFICIAL, UNOFFICIAL, SERVER_ONLY }

/**
 * What the app shows about a provider. [monogram] is the fallback for [logo]. [adapter] is null
 * when only the companion server can read it, with the provider's own command line tool; [notes] then says why.
 */
class ProviderInfo(
    val id: ProviderId,
    val name: String,
    val monogram: String,
    @param:DrawableRes val logo: Int?,
    val defaultColor: Int,
    val route: Route,
    val adapter: UsageAdapter?,
    /** Where to create a key, or for providers without an adapter, where to see the usage. */
    val link: String,
    @param:StringRes val notes: Int,
    @param:StringRes val steps: Int? = null,
    /** The only server the key is sent to. */
    val host: String = "",
    /** Whether the user can type in a monthly allowance the provider doesn't report. */
    val asksAllowance: Boolean = false,
)

object Providers {
    val all: List<ProviderInfo> = listOf(
        ProviderInfo(
            ProviderId.CLAUDE, "Claude", "Cl", R.drawable.ic_provider_claude, 0xB65434,
            Route.SERVER_ONLY, null,
            "https://claude.ai/settings/usage", R.string.notes_claude,
        ),
        ProviderInfo(
            ProviderId.CHATGPT, "ChatGPT", "Ch", R.drawable.ic_provider_chatgpt, 0x00856F,
            Route.SERVER_ONLY, null,
            "https://chatgpt.com/codex/settings/usage", R.string.notes_chatgpt,
        ),
        ProviderInfo(
            ProviderId.ANTIGRAVITY, "Antigravity", "An", R.drawable.ic_provider_antigravity, 0x356BDD,
            Route.SERVER_ONLY, null,
            "https://antigravity.google/docs/plans", R.string.notes_antigravity,
        ),
        ProviderInfo(
            ProviderId.META, "Meta Muse Code", "Me", R.drawable.ic_provider_meta, 0x0866FF,
            Route.SERVER_ONLY, null,
            "https://dev.meta.ai/docs/muse-code/subscriptions", R.string.notes_meta,
        ),
        ProviderInfo(
            ProviderId.COPILOT, "GitHub Copilot", "Co", R.drawable.ic_provider_copilot, 0x7853BA,
            Route.OFFICIAL, Copilot,
            "https://github.com/settings/personal-access-tokens/new?name=AI+Glances&description=Reads+Copilot+usage+for+widgets&expires_in=366&plan=read", R.string.notes_copilot, R.string.steps_copilot,
            host = "api.github.com", asksAllowance = true,
        ),
        ProviderInfo(
            ProviderId.OPENCODE_GO, "OpenCode Go", "Go", R.drawable.ic_provider_opencode_go, 0x544F5D,
            Route.OFFICIAL, OpenCodeGo,
            "https://opencode.ai/console", R.string.notes_opencode, R.string.steps_opencode,
            host = "opencode.ai",
        ),
        ProviderInfo(
            ProviderId.COMMAND_CODE, "Command Code", "CC", R.drawable.ic_provider_command_code, 0x515BC9,
            Route.UNOFFICIAL, CommandCode,
            "https://commandcode.ai/settings/keys", R.string.notes_commandcode, R.string.steps_commandcode,
            host = "api.commandcode.ai",
        ),
        ProviderInfo(
            ProviderId.DEEPSEEK, "DeepSeek", "De", R.drawable.ic_provider_deepseek, 0x4D63E9,
            Route.OFFICIAL, DeepSeek,
            "https://platform.deepseek.com/api_keys", R.string.notes_deepseek, R.string.steps_deepseek,
            host = "api.deepseek.com",
        ),
        ProviderInfo(
            ProviderId.ZAI, "Z.ai", "Z", R.drawable.ic_provider_zai, 0x536E81,
            Route.UNOFFICIAL, Zai,
            "https://z.ai/manage-apikey/apikey-list", R.string.notes_zai, R.string.steps_zai,
            host = "api.z.ai",
        ),
        ProviderInfo(
            ProviderId.DEVIN, "Devin", "Dv", R.drawable.ic_provider_devin, 0x16807C,
            Route.UNOFFICIAL, Devin,
            "https://app.devin.ai/settings/devin-api", R.string.notes_devin, R.string.steps_devin,
            host = "server.codeium.com",
        ),
        ProviderInfo(
            ProviderId.CAPY, "Capy", "Ca", R.drawable.ic_provider_capy, 0xA7651F,
            Route.OFFICIAL, Capy,
            "https://capy.ai/settings/api", R.string.notes_capy, R.string.steps_capy,
            host = "api.capy.ai",
        ),
        ProviderInfo(
            ProviderId.GROK, "Grok Build", "GB", R.drawable.ic_provider_grok, 0x475065,
            Route.SERVER_ONLY, null,
            "https://grok.com/dashboard", R.string.notes_grok,
        ),
        ProviderInfo(
            ProviderId.OPENROUTER, "OpenRouter", "OR", R.drawable.ic_provider_openrouter, 0x6467F2,
            Route.OFFICIAL, OpenRouter,
            "https://openrouter.ai/settings/keys", R.string.notes_openrouter, R.string.steps_openrouter,
            host = "openrouter.ai",
        ),
    )

    operator fun get(id: ProviderId): ProviderInfo = all.first { it.id == id }
}
