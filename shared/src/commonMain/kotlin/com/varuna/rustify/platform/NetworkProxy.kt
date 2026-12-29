// shared/src/commonMain/kotlin/com/varuna/rustify/platform/NetworkProxy.kt
package com.varuna.rustify.platform

import com.varuna.rustify.bridge.NativeEngine
import com.varuna.rustify.bridge.RustifyJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** The proxy everything goes through (issue #15); [Kind.NONE] keeps what was typed for another day. */
@Serializable
data class ProxyChoice(val kind: Kind = Kind.NONE, val host: String = "", val port: Int = 0, val user: String = "", @kotlinx.serialization.Transient val password: String = "") {
    enum class Kind { NONE, SOCKS5, HTTP }

    val on: Boolean get() = kind != Kind.NONE

    /** `host:port`, as it is typed. */
    val address: String get() = if (host.isEmpty()) "" else "${bracketed()}:$port"

    private fun bracketed() = if (':' in host) "[$host]" else host

    /** For the core and for the programs that take one; [byName] is how those say that the proxy looks the names up. */
    fun url(byName: Boolean = false, secrets: Boolean = true): String {
        if (!on) return ""
        val scheme = if (kind == Kind.HTTP) "http" else if (byName) "socks5h" else "socks5"
        val who = if (user.isEmpty() || !secrets) "" else "${escaped(user)}:${escaped(password)}@"
        return "$scheme://$who$address"
    }

    private fun escaped(text: String) = buildString {
        for (b in text.encodeToByteArray()) {
            val c = (b.toInt() and 0xff).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c)
            else append('%').append((b.toInt() and 0xff).toString(16).uppercase().padStart(2, '0'))
        }
    }

    companion object {
        /** [address] (`host:port`) as a choice; null when it is not one. */
        fun of(kind: Kind, address: String, user: String = "", password: String = ""): ProxyChoice? {
            val clean = address.trim().substringAfter("://").trimEnd('/')
            val host = clean.substringBeforeLast(':', "").trim('[', ']')
            val port = clean.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (host.isEmpty() || host.any { it.isWhitespace() || it in "/@?#" }) return null
            return ProxyChoice(kind, host, port, user.trim(), password)
        }

        /** `socks5://user:password@host:port`, from the environment of a machine with no settings screen. */
        fun parse(url: String): ProxyChoice? {
            val kind = when (url.substringBefore("://").lowercase()) {
                "socks5", "socks5h" -> Kind.SOCKS5
                "http" -> Kind.HTTP
                else -> return null
            }
            val rest = url.substringAfter("://")
            val who = rest.substringBeforeLast('@', "")
            return of(kind, rest.substringAfterLast('@'), plain(who.substringBefore(':')), plain(who.substringAfter(':', "")))
        }

        private fun plain(text: String): String {
            val out = ArrayList<Byte>()
            var i = 0
            while (i < text.length) {
                val code = if (text[i] == '%') text.substring(i + 1, minOf(i + 3, text.length)).toIntOrNull(16) else null
                if (code != null) { out += code.toByte(); i += 3 } else { out.addAll(text[i].toString().encodeToByteArray().asList()); i++ }
            }
            return out.toByteArray().decodeToString()
        }
    }
}

/**
 * The way out of everything Rustify asks, this device's own choice. The core has its own hand in it (`proxy.rs`); here, what the
 * apps ask by themselves. Nothing goes straight because the proxy does not answer.
 */
object NetworkProxy {
    private const val KEY = "network_proxy"
    const val PASSWORD = "network_proxy_password"

    private val _now = MutableStateFlow(ProxyChoice())
    val now: StateFlow<ProxyChoice> = _now

    fun kept(prefs: KeyValueStore): ProxyChoice =
        prefs.getString(KEY)?.let { runCatching { RustifyJson.decodeFromString(ProxyChoice.serializer(), it) }.getOrNull() }
            ?.copy(password = prefs.getString(PASSWORD).orEmpty()) ?: ProxyChoice()

    /** At start, before anything is asked. [given] is the environment's, which wins and is not written down. */
    fun load(prefs: KeyValueStore, given: String? = null) = follow(given?.takeIf { it.isNotBlank() }?.let { requireNotNull(ProxyChoice.parse(it)) { "RUSTIFY_PROXY is not a proxy's address" } } ?: kept(prefs))

    fun choose(prefs: KeyValueStore, choice: ProxyChoice) {
        prefs.putString(KEY, RustifyJson.encodeToString(ProxyChoice.serializer(), choice))
        prefs.putString(PASSWORD, choice.password.ifEmpty { null })
        follow(choice)
    }

    private fun follow(choice: ProxyChoice) {
        val before = _now.value
        _now.value = choice
        applyProxy(choice)
        // Not for the many who have none: it loads the core, at start.
        if (choice.on || before.on) NativeEngine.setProxyNative(choice.url())
    }

    /** Whether [host] is this device or one of the house's, which no proxy leads to; as `proxy.rs` has it. */
    fun atHome(host: String): Boolean {
        val name = host.trim('[', ']').trimEnd('.').lowercase()
        if (':' in name) return name == "::1" || name == "::" || Regex("^(f[cd]|fe[89ab]).*").matches(name) || name.startsWith("::ffff:") && atHome(name.substringAfterLast(':'))
        val parts = name.split('.').map { it.toIntOrNull() }
        if (parts.size == 4 && parts.all { it != null && it in 0..255 }) {
            val (a, b) = parts.map { it!! }
            return a == 127 || a == 10 || a == 192 && b == 168 || a == 172 && b in 16..31 || a == 169 && b == 254 || parts.all { it == 0 }
        }
        return '.' !in name || listOf(".localhost", ".local", ".lan", ".home.arpa").any(name::endsWith)
    }
}

/** What this platform's own requests go through from now on. */
expect fun applyProxy(choice: ProxyChoice)
