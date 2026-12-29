package com.varuna.rustify.ui

import com.varuna.rustify.AndroidProxy
import com.varuna.rustify.NO_PROXY_HERE
import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.varuna.rustify.R
import com.varuna.rustify.bridge.YtmCookies

private const val MUSIC = "https://music.youtube.com/"
private const val SIGN_IN = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com%2F"
private const val PROFILE = "ytm-sign-in"

/**
 * Google's sign-in page for the YouTube Music account, and the cookies it leaves for
 * music.youtube.com.
 *
 * What is left behind matters more here than in the Spotify one: the jar holds a whole Google account,
 * in clear in the WebView's own files, and a session the page kept refreshing would outdate the copy
 * the app keeps. So it is a jar of its own, emptied as soon as the answer is out; a WebView without
 * profiles gets the shared one, with Google's and YouTube's cookies expired by name.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtmLoginWebView(onCookie: (String) -> Unit, onCancel: () -> Unit) {
    var failure by remember { mutableStateOf<String?>(null) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            webView?.let { view ->
                val jar = jarOf(view)
                view.stopLoading()
                forget(jar)
                view.destroy()
            }
        }
    }
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
        }
        failure?.let { Text(it, color = Color(0xFFDDBBBB), fontSize = 12.sp, modifier = Modifier.padding(12.dp)) }
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    if (hasProfiles()) {
                        ProfileStore.getInstance().getOrCreateProfile(PROFILE)
                        WebViewCompat.setProfile(this, PROFILE)
                    }
                    // Compose measures its child WRAP_CONTENT, and a WebView then lays the page out zero
                    // pixels tall (see SpotifyLoginWebView).
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // Nothing of this device's is for a page to open; until Android 11 the default says it is.
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    val jar = jarOf(this)
                    jar.setAcceptCookie(true)
                    jar.setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        private var done = false

                        override fun onReceivedHttpAuthRequest(view: WebView?, handler: android.webkit.HttpAuthHandler?, host: String?, realm: String?) {
                            if (!AndroidProxy.answer(handler, host)) super.onReceivedHttpAuthRequest(view, handler, host, realm)
                        }

                        private fun look(url: String?) {
                            // Only once back on the site: Google sets part of them before the sign-in ends.
                            if (done || url?.startsWith(MUSIC) != true) return
                            val cookies = jar.getCookie(MUSIC) ?: return
                            val whole = YtmCookies.whole(cookies, jar.getCookie("https://www.google.com/")) ?: return
                            done = true
                            onCookie(whole)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) = look(url)

                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) = look(url)

                        override fun onReceivedError(
                            view: WebView?,
                            request: android.webkit.WebResourceRequest?,
                            error: android.webkit.WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) failure = error?.description?.toString()
                        }

                        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                            onCancel()
                            return true
                        }
                    }
                    AndroidProxy.forPages({ failure = NO_PROXY_HERE }) { loadUrl(SIGN_IN) }
                    webView = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private fun hasProfiles() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

// Lint does not follow the check into hasProfiles().
@SuppressLint("RequiresFeature")
private fun jarOf(view: WebView): CookieManager =
    if (hasProfiles()) WebViewCompat.getProfile(view).cookieManager else CookieManager.getInstance()

private fun forget(jar: CookieManager) {
    if (hasProfiles()) {
        jar.removeAllCookies(null)
    } else {
        for (site in listOf("https://accounts.google.com", "https://www.google.com", "https://www.youtube.com", MUSIC)) {
            jar.getCookie(site)?.split(';')?.map { it.substringBefore('=').trim() }?.forEach { name ->
                for (domain in listOf("", "; Domain=.google.com", "; Domain=.youtube.com")) {
                    jar.setCookie(site, "$name=; Max-Age=0; Path=/; Secure$domain")
                }
            }
        }
    }
    jar.flush()
}
