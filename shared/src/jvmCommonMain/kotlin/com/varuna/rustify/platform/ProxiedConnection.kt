package com.varuna.rustify.platform

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.concurrent.TimeUnit

/**
 * Android's own `HttpURLConnection` goes straight out when a proxy fails it, whatever `ProxyWay` answers, and the player, the
 * notification's cover and the yt-dlp updater use it. While a proxy is chosen, OkHttp makes those connections instead.
 */
object ProxiedUrls {
    /** Once, before anything opens a connection. */
    fun install() {
        // Made before the factory is there, so what is read against them keeps the system's handler.
        val own = listOf("http", "https").associateWith { URL("$it://localhost/") }
        URL.setURLStreamHandlerFactory { scheme -> own[scheme]?.let { Handler(it, if (scheme == "https") 443 else 80) } }
    }

    private class Handler(private val own: URL, private val port: Int) : URLStreamHandler() {
        override fun getDefaultPort() = port
        override fun openConnection(url: URL): URLConnection =
            if (NetworkProxy.now.value.on && !NetworkProxy.atHome(url.host)) ProxiedConnection(url) else system(url).openConnection()

        /** Whoever names a way of its own has chosen it. */
        override fun openConnection(url: URL, proxy: Proxy?): URLConnection = system(url).openConnection(proxy)
        private fun system(url: URL) = URL(own, url.toExternalForm())
    }
}

/** As much of `HttpURLConnection` as its users here ask for, over OkHttp. */
internal class ProxiedConnection(url: URL) : HttpURLConnection(url) {
    private val asked = okhttp3.Headers.Builder()
    private var sent: ByteArrayOutputStream? = null
    private var answer: Response? = null

    override fun setRequestProperty(key: String, value: String?) { if (value == null) asked.removeAll(key) else asked[key] = value }
    override fun addRequestProperty(key: String, value: String?) { if (value != null) asked.add(key, value) }
    override fun getRequestProperty(key: String?): String? = key?.let { asked[it] }
    override fun getRequestProperties(): Map<String, List<String>> = asked.build().toMultimap()

    override fun connect() { if (!doOutput) answer() }

    private fun answer(): Response = answer ?: run {
        val verb = if (doOutput && method == "GET") "POST" else method
        val body = sent?.toByteArray()?.toRequestBody() ?: if (verb == "POST" || verb == "PUT") ByteArray(0).toRequestBody() else null
        val client = shared.newBuilder().followRedirects(instanceFollowRedirects).followSslRedirects(false)
            .connectTimeout(connectTimeout.toLong(), TimeUnit.MILLISECONDS).readTimeout(readTimeout.toLong(), TimeUnit.MILLISECONDS).build()
        client.newCall(Request.Builder().url(url).headers(asked.build()).method(verb, body).build()).execute().also {
            answer = it
            connected = true
            url = it.request.url.toUrl()
        }
    }

    override fun getOutputStream(): OutputStream = sent ?: ByteArrayOutputStream().also { sent = it }

    override fun getInputStream(): InputStream = answer().let {
        if (it.code >= 400) throw FileNotFoundException("${it.code} from ${url.host}")
        it.body.byteStream()
    }

    override fun getErrorStream(): InputStream? = answer?.takeIf { it.code >= 400 }?.body?.byteStream()
    override fun getResponseCode() = answer().code
    override fun getResponseMessage(): String = answer().message
    override fun getHeaderFields(): Map<String?, List<String>> = answer().headers.toMultimap().toSortedMap(String.CASE_INSENSITIVE_ORDER)
    private fun line(name: String) = runCatching { answer().header(name) }.getOrNull()
    override fun getHeaderField(name: String?): String? = name?.let(::line)
    override fun getHeaderField(n: Int): String? = runCatching { answer().headers }.getOrNull()?.takeIf { n in 0 until it.size }?.value(n)
    override fun getHeaderFieldKey(n: Int): String? = runCatching { answer().headers }.getOrNull()?.takeIf { n in 0 until it.size }?.name(n)
    override fun disconnect() { answer?.close() }
    override fun usingProxy() = true

    private companion object {
        val shared by lazy { OkHttpClient.Builder().proxied().build() }
    }
}
