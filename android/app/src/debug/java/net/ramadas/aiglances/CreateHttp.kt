package net.ramadas.aiglances

import net.ramadas.aiglances.data.Http
import net.ramadas.aiglances.data.PlatformHttp

/** In the demo, [DemoHttp] stands in for the providers' servers. */
fun createHttp(app: App): Http = Http { url, headers ->
    if (Demo.isOn(app)) DemoHttp.get(url, headers) else PlatformHttp.get(url, headers)
}
