// shared/src/iosMain/kotlin/com/varuna/rustify/platform/IosProxy.kt
package com.varuna.rustify.platform

import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_proxy_config_create_http_connect
import platform.Network.nw_proxy_config_create_socksv5
import platform.Network.nw_proxy_config_set_username_and_password
import platform.Network.nw_proxy_config_t
import platform.Network.setProxyConfigurations
import platform.UIKit.UIDevice
import kotlin.concurrent.Volatile

/** The way out of what iOS asks by itself: Ktor's sessions, Swift's and the sign-in pages. */
object IosProxy {
    /** Moves with every change: a session keeps the proxy it was made with. */
    @Volatile var turn = 0
        internal set

    private val modern get() = UIDevice.currentDevice.systemVersion.substringBefore('.').toIntOrNull()?.let { it >= 17 } == true

    /** What the pages take (`WKWebsiteDataStore`), from iOS 17; null where they would go straight out and must not open. */
    fun forPages(): List<nw_proxy_config_t>? = if (modern || !NetworkProxy.now.value.on) configurations() else null

    private fun configurations(): List<nw_proxy_config_t> {
        val choice = NetworkProxy.now.value
        if (!choice.on) return emptyList()
        val at = nw_endpoint_create_host(choice.host, choice.port.toString())
        val config = if (choice.kind == ProxyChoice.Kind.HTTP) nw_proxy_config_create_http_connect(at, null) else nw_proxy_config_create_socksv5(at)
        if (choice.user.isNotEmpty()) nw_proxy_config_set_username_and_password(config, choice.user, choice.password)
        return listOf(config)
    }

    fun set(on: NSURLSessionConfiguration) {
        val choice = NetworkProxy.now.value
        if (!choice.on) return
        if (modern) return on.setProxyConfigurations(configurations())
        on.connectionProxyDictionary = buildMap<Any?, Any?> {
            for (name in if (choice.kind == ProxyChoice.Kind.HTTP) listOf("HTTP", "HTTPS") else listOf("SOCKS")) {
                put("${name}Enable", 1)
                put("${name}Proxy", choice.host)
                put("${name}Port", choice.port)
                if (choice.user.isNotEmpty()) {
                    put("${name}User", choice.user)
                    put("${name}Password", choice.password)
                }
            }
        }
    }

    private var made: Pair<Int, NSURLSession>? = null

    /** For Swift's covers, in place of `URLSession.shared`. */
    fun session(): NSURLSession {
        made?.takeIf { it.first == turn }?.let { return it.second }
        val config = NSURLSessionConfiguration.defaultSessionConfiguration
        set(config)
        return NSURLSession.sessionWithConfiguration(config).also { made = turn to it }
    }
}

actual fun applyProxy(choice: ProxyChoice) {
    IosProxy.turn++
}
