// shared/src/jvmCommonMain/kotlin/com/varuna/rustify/platform/ProxyWay.kt
package com.varuna.rustify.platform

import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Java's own question of which way each address goes, so one answer serves OkHttp, `HttpURLConnection` and plain sockets, and a
 * client made before a change follows it. A SOCKS proxy is given the names, not what this device says they are.
 */
object ProxyWay : ProxySelector() {
    private var system: ProxySelector? = null

    /** Again when Android has put its own back, which it does when the network's proxy changes. */
    @Synchronized
    fun install() {
        val there = getDefault()
        if (there === this) return
        system = there
        // Without this the JDK gives an HTTP proxy no password for what goes through a tunnel, which is every https.
        if (System.getProperty("jdk.http.auth.tunneling.disabledSchemes") == null) System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "")
        setDefault(this)
        Authenticator.setDefault(Password)
    }

    override fun select(uri: URI?): List<Proxy> {
        requireNotNull(uri)
        val choice = NetworkProxy.now.value
        val straight = listOf(Proxy.NO_PROXY)
        if (!choice.on) return runCatching { system?.select(uri) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: straight
        if (NetworkProxy.atHome(uri.host ?: return straight)) return straight
        // A plain socket: also the one OkHttp opens to the HTTP proxy itself.
        if (uri.scheme == "socket" && choice.kind == ProxyChoice.Kind.HTTP) return straight
        return listOf(Proxy(if (choice.kind == ProxyChoice.Kind.HTTP) Proxy.Type.HTTP else Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(choice.host, choice.port)))
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit

    /** Given to the chosen proxy and to nobody else. */
    private object Password : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            val choice = NetworkProxy.now.value
            val proxy = requestorType == RequestorType.PROXY || requestingProtocol.orEmpty().startsWith("SOCKS", ignoreCase = true)
            if (!choice.on || choice.user.isEmpty() || !proxy || requestingPort != choice.port) return null
            return PasswordAuthentication(choice.user, choice.password.toCharArray())
        }
    }
}

/** For every OkHttp client: the way out, whenever it was made, and the proxy's password. */
fun OkHttpClient.Builder.proxied(): OkHttpClient.Builder = proxySelector(ProxyWay).proxyAuthenticator { _, response ->
    val choice = NetworkProxy.now.value
    if (choice.user.isEmpty() || response.request.header("Proxy-Authorization") != null) null
    else response.request.newBuilder().header("Proxy-Authorization", Credentials.basic(choice.user, choice.password, Charsets.UTF_8)).build()
}

actual fun applyProxy(choice: ProxyChoice) = ProxyWay.install()
