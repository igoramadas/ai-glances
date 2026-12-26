package net.ramadas.aiglances.data

import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

/**
 * What `npm run link` puts in its QR code: `aiglances://server?url=…&token=…`. The one of `npm run relay` ends with
 * `&mode=relay` and has the relay code as its token.
 */
class SetupLink(val url: String, val token: String, val isRelay: Boolean) {
    companion object {
        const val SCHEME = "aiglances"
        const val HOST = "server"

        fun parse(text: String): SetupLink? {
            val link = text.trim().toUriOrNull()?.takeIf { it.scheme == SCHEME && it.host == HOST } ?: return null
            val values = link.rawQuery.orEmpty().split('&').associate {
                it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
            }
            return SetupLink(
                url = values["url"]?.takeIf { it.isNotBlank() } ?: return null,
                token = values["token"]?.takeIf { it.isNotBlank() } ?: return null,
                isRelay = when (values["mode"]) {
                    null -> false
                    "relay" -> true
                    // From a newer server: the token must not be sent in a way it isn't meant for.
                    else -> return null
                },
            )
        }
    }
}

private const val DEFAULT_PORT = 8377

/** Typed as the server's address, this starts the demo. A server with this name needs its full address: http://demo:8377. */
const val DEMO_ADDRESS = "demo"

/**
 * Completes what was typed to an address without a slash at the end, or returns null when it can't be one. Without
 * "http://" or "https://", a private address gets HTTP and the server's usual port, and any other one HTTPS.
 */
fun serverUrl(typed: String): String? {
    if (typed.trim().equals(DEMO_ADDRESS, ignoreCase = true)) return DEMO_ADDRESS
    val text = typed.trim().trimEnd('/')
    if ("://" !in text) {
        val url = "https://$text".toUriOrNull()?.takeIf { it.host != null } ?: return null
        if (!isLocalName(url.host)) return serverUrl("https://$text")
        return serverUrl("http://$text".let { if (url.port == -1 && url.rawPath.isNullOrEmpty()) "$it:$DEFAULT_PORT" else it })
    }
    val url = text.toUriOrNull() ?: return null
    val isAddress = url.host != null && (url.port == -1 || url.port in 1..65_535) &&
        url.rawUserInfo == null && url.rawQuery == null && url.rawFragment == null
    return if (isAddress && url.scheme.lowercase() in setOf("http", "https")) "${url.scheme.lowercase()}://${url.rawAuthority}${url.rawPath}" else null
}

/** Whether a host is clearly in a private network, without asking a name server. */
private fun isLocalName(host: String): Boolean {
    val name = host.trim('[', ']')
    val isIp = ':' in name || name.all { it.isDigit() || it == '.' }
    return if (isIp) runCatching { InetAddress.getByName(name).isPrivate }.getOrDefault(false)
    else '.' !in name || listOf(".local", ".lan", ".home.arpa", ".internal").any { name.endsWith(it, ignoreCase = true) }
}

/** This device, a home or office network, or a VPN such as Tailscale (100.64.0.0/10). */
val InetAddress.isPrivate: Boolean
    get() {
        val first = address[0].toInt() and 0xff
        val second = address[1].toInt() and 0xff
        return isLoopbackAddress || isSiteLocalAddress || isLinkLocalAddress ||
            (address.size == 4 && first == 100 && second in 64..127) ||
            (address.size == 16 && first and 0xfe == 0xfc)
    }

private fun String.toUriOrNull(): URI? = try {
    URI(this)
} catch (_: URISyntaxException) {
    null
}
