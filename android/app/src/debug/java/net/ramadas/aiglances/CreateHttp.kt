package net.ramadas.aiglances

import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.PlatformHttp

/** In the demo, [DemoHttp] stands in for the providers' servers. A companion server on plain HTTP is a real one. */
fun createHttp(app: App): Http = Http { url, headers, body ->
    val http = if (Demo.isOn(app) && url.startsWith("https:")) DemoHttp else PlatformHttp
    http.request(url, headers, body)
}
