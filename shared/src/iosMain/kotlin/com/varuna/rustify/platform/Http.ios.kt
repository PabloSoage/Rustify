// shared/src/iosMain/kotlin/com/varuna/rustify/platform/Http.ios.kt
package com.varuna.rustify.platform

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.ProxyBuilder
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.InternalAPI

actual fun httpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(FollowsTheProxy()) { config(this) }

/** NSURLSession keeps the proxy it was made with: another one is made when the choice changes, and one more for the house's own. */
private class FollowsTheProxy(private val straight: HttpClientEngine = Darwin.create { noCookieJar() }) : HttpClientEngine by straight {
    private var through: Pair<Int, HttpClientEngine>? = null

    private fun engineFor(host: String): HttpClientEngine {
        if (!NetworkProxy.now.value.on || NetworkProxy.atHome(host)) return straight
        val turn = IosProxy.turn
        // The one before is left to whoever is still using it.
        return through?.takeIf { it.first == turn }?.second ?: Darwin.create {
            noCookieJar()
            configureSession { IosProxy.set(this) }
        }.also { through = turn to it }
    }

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData = engineFor(data.url.host).execute(data)

    @InternalAPI
    override fun install(client: HttpClient) = super<HttpClientEngine>.install(client)

    override fun close() {
        through?.second?.close()
        straight.close()
    }
}

actual fun httpClientOverSocks(host: String, port: Int, config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(Darwin) {
        engine {
            noCookieJar()
            proxy = ProxyBuilder.socks(host, port)
        }
        config(this)
    }

// NSURLSession keeps cookies and sends them by itself, over the `Cookie` header a request sets (Deezer's
// `arl`). The JVMs' OkHttp keeps none unless asked to.
private fun DarwinClientEngineConfig.noCookieJar() = configureSession {
    setHTTPCookieStorage(null)
    setHTTPShouldSetCookies(false)
}

/** No `HttpURLConnection` to match here: the app's name. */
actual fun systemHttpUserAgent(): String = "Rustify"
