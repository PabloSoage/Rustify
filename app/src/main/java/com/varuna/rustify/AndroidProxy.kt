// app/src/main/java/com/varuna/rustify/AndroidProxy.kt
package com.varuna.rustify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.webkit.HttpAuthHandler
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.NetworkProxy
import com.varuna.rustify.platform.ProxiedUrls
import com.varuna.rustify.platform.applyProxy

/** As the other reasons a page fails, which are the WebView's own words. */
internal const val NO_PROXY_HERE = "This Android System WebView is too old to go through a proxy. Update it, or turn the proxy off."

/** What the proxy needs of Android besides Java's part (`ProxyWay`): the web pages, and coming back when the network changes. */
object AndroidProxy {
    /** The WebViews were told of one, so they are to be told when there is none. */
    private var told = false

    fun start(context: Context, prefs: KeyValueStore) {
        ProxiedUrls.install()
        NetworkProxy.load(prefs)
        // Android puts its own selector back when the network's own proxy changes.
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = applyProxy(NetworkProxy.now.value)
        }, IntentFilter(android.net.Proxy.PROXY_CHANGE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /**
     * Calls [load] when the pages of this app go through the proxy, and [refused] when this WebView cannot be told of one: they
     * would go straight out. Before every page, since loading WebView at start would cost everybody.
     */
    fun forPages(refused: () -> Unit = {}, load: () -> Unit) {
        val choice = NetworkProxy.now.value
        if (!choice.on && !told) return load()
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return refused()
        val controller = ProxyController.getInstance()
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        told = choice.on
        if (!choice.on) return controller.clearProxyOverride(main::post, load)
        controller.setProxyOverride(ProxyConfig.Builder().addProxyRule(choice.url(secrets = false)).build(), main::post, load)
    }

    /** The proxy asks a page for its name and password; true when it was the one asking. A SOCKS one cannot: Chromium has no way. */
    fun answer(handler: HttpAuthHandler?, host: String?): Boolean {
        val choice = NetworkProxy.now.value
        if (!choice.on || choice.user.isEmpty() || host?.substringBeforeLast(':') != choice.host && host != choice.host) return false
        if (handler?.useHttpAuthUsernamePassword() == true) handler.proceed(choice.user, choice.password) else handler?.cancel()
        return true
    }
}
