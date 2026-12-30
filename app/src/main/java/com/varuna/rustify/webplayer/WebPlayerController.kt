package com.varuna.rustify.webplayer

import com.varuna.rustify.webplayer.WebPlayerScripts.JS_AUTOPLAY
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_BUILD_PROBE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_DESKTOP_SHIM
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_DISMISS_CONSENT
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_EME_RELAX
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_ERROR_HOOK
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_MEDIA_FN
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_MEDIA_HOOK
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_QUIET
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_MEDIA_REPORT
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_NET_HOOK
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PAGE_NOTICE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PAGE_STATE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PAGE_TAG
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PAUSE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PLAY
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_POINTER_BRIDGE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_PROMISE_TRACE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_READ_STATE
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_TAP_TO_PLAY
import com.varuna.rustify.webplayer.WebPlayerScripts.JS_VISIBLE_SHIM
import com.varuna.rustify.webplayer.WebPlayerScripts.click
import com.varuna.rustify.webplayer.WebPlayerScripts.pointerJs
import com.varuna.rustify.webplayer.WebPlayerScripts.viewportJs
import android.annotation.SuppressLint
import android.content.Context
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.edit
import com.varuna.rustify.bridge.JniCore
import com.varuna.rustify.webplayer.WebPlayerController.mainHandler
import com.varuna.rustify.webplayer.WebPlayerController.run
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * Drives Spotify's web player inside a WebView so Rustify's own controls can operate it.
 *
 * This is the "experimental backend" mode: audio is produced by the page (nothing is captured or
 * re-streamed) while the app supplies the UI. Two things make it work:
 *
 *  - **Reading state.** Rather than scraping the DOM for labels, it reads what the page already
 *    publishes: `navigator.mediaSession.metadata` (title / artist / artwork) and the media element's
 *    `currentTime` / `duration` / `paused`. Those are stable APIs, unlike Spotify's markup.
 *  - **Sending commands.** The page's own transport buttons are clicked by `data-testid`, and seeking
 *    writes straight to the media element. Button ids are the one part that Spotify can break, so each
 *    lookup falls back through several selectors.
 *
 * The WebView is held here, created with the application context, so leaving the screen does not stop
 * playback — the screen only attaches and detaches the same instance.
 */
object WebPlayerController {

    const val SPOTIFY_WEB = "https://open.spotify.com/"

    data class WebState(
        val available: Boolean = false,
        /**
         * The page has a media element of its own, i.e. it is the thing producing sound.
         *
         * Without this, a page showing track metadata is indistinguishable from a page *playing* it —
         * and Spotify's transport bar mirrors whatever device your account last used, so it happily
         * shows a title, an artist and artwork while this browser is only acting as a remote control
         * with nothing local to press play on. Metadata but no element means exactly that.
         */
        val hasLocalMedia: Boolean = false,
        val isPlaying: Boolean = false,
        /** It should be sounding and has nothing to play. */
        val starved: Boolean = false,
        /** Spotify's licence server said no to this device: what is encrypted, nearly the whole song, will never play here. */
        val refused: Boolean = false,
        val title: String = "",
        val artist: String = "",
        val artworkUrl: String = "",
        val positionMs: Long = 0L,
        val durationMs: Long = 0L
    )

    private val _state = MutableStateFlow(WebState())
    val state: StateFlow<WebState> = _state

    /** Bumped on every navigation so in-flight state reads from the outgoing page are discarded. */
    @Volatile private var stateGeneration = 0

    /**
     * Invoked on the main thread whenever the polled page state actually changes. The MediaSession
     * facade uses it to refresh the notification; nothing else observes it.
     */
    @Volatile var onStateChanged: (() -> Unit)? = null

    /** The page's process died, crashed or killed for memory, and nothing is left of what it was playing. Main thread. */
    @Volatile var onGone: (() -> Unit)? = null

    /** The last page crashed on its own, which an old WebView does with Spotify's page of today. */
    @Volatile var crashed: Boolean = false
        private set

    @Volatile private var webView: WebView? = null

    /**
     * Every call into the WebView goes through here, and **never** through `WebView.post`.
     *
     * A `View` that is not attached to a window has no handler of its own, so `View.post` does not
     * run the action — it parks it in a queue that is only drained when the view is next attached:
     *
     * ```java
     * public boolean post(Runnable action) {
     *   final AttachInfo attachInfo = mAttachInfo;
     *   if (attachInfo != null) return attachInfo.mHandler.post(action);
     *   getRunQueue().post(action);   // deferred until attach
     * }
     * ```
     *
     * This WebView is deliberately detached whenever its screen closes, so that audio survives
     * navigating away — which meant every command sent while the screen was closed (play, pause,
     * seek, state polling, opening a track, the Settings self-test) was silently queued and never
     * executed. Posting to the main looper instead runs regardless of attachment, and the main
     * thread is where the WebView was created, which is the thread it actually requires.
     */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** True once a WebView exists, i.e. the web player can accept commands. */
    val isReady: Boolean get() = webView != null

    // -------------------------------------------------------------------------------------------
    // Desktop vs mobile page
    // -------------------------------------------------------------------------------------------

    private const val PREFS = "rustify_settings"
    private const val KEY_LAYOUT_WIDTH = "web_player_layout_width"
    private const val KEY_ADBLOCK = "web_player_adblock"

    /**
     * Hosts the player is *built out of*. Never filtered, whatever the lists say.
     *
     * The filter lists are uBlock Origin's, and uBO ships privacy rules that match Spotify's own
     * telemetry and session endpoints — which is fine in a browser where the page still works
     * without them, and not fine here, where the page *is* the audio backend. Worse, the source
     * URL handed to the matcher is `open.spotify.com`, so everything on `scdn.co` /
     * `spotifycdn.com` counts as third-party and is exposed to every `$third-party` rule in
     * EasyPrivacy. Nothing is gained by filtering the site we are logged into, so it is exempt.
     */
    private val FIRST_PARTY_HOSTS = listOf(
        "spotify.com", "spotifycdn.com", "spotifycdn.net", "scdn.co", "pscdn.co",
        "spoti.fi", "byspotify.com", "spotify.net"
    )

    private fun isFirstParty(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return FIRST_PARTY_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /**
     * Third parties that are answered with an empty resource instead of being allowed to **fail**.
     *
     * This is not filtering, and it is deliberately not behind the ad-blocker switch. It exists
     * because of one measured chain, end to end:
     *
     * 1. `cdn.cookielaw.org/scripttemplates/otSDKStub.js` does not load. Measured, in every log since
     *    the first console was ever captured.
     * 2. Its `<script>` fires `error`, the player's loader rejects a promise with `undefined`, and the
     *    startup ends there — `reject(undefined) @ … < HTMLScriptElement.onError`, with the
     *    MediaSource built and never attached.
     * 3. And **we were not the ones blocking it**: the same run reported `blocked 1 hosts, 0 scripts:
     *    o22381.ingest.sentry.io`. The request went to the network and failed on its own, somewhere
     *    between the device's DNS and the CDN.
     *
     * Which finally explains Firefox. uBlock Origin *does* carry cookie-consent lists, so there the
     * script is blocked — and uBO neutralises a script by serving an **empty script**, which fires
     * `load`. Same page, same phone, same failing third party: it plays because the load succeeds
     * emptily instead of failing. Our lists do not carry that host, so the request went out and died.
     *
     * So it is answered here, before the network, with an empty script. Kept to consent managers,
     * which are the ones a player has no business waiting on, and short: a list like this is a
     * liability the moment it starts collecting hosts nobody measured.
     */
    private val NEUTRALISED_HOSTS = listOf(
        "cookielaw.org", "onetrust.com", "optanon.blob.core.windows.net"
    )

    private fun isNeutralised(host: String?): Boolean {
        val h = host?.lowercase() ?: return false
        return NEUTRALISED_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /** Whether third-party requests are filtered at all. On by default; a kill switch for testing. */
    @Volatile private var cachedAdblock = true

    fun adblockEnabled(context: Context): Boolean {
        cachedAdblock = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ADBLOCK, true)
        return cachedAdblock
    }

    /** Persists the choice and applies it immediately — the interceptor reads the cache per request. */
    fun setAdblockEnabled(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_ADBLOCK, on) }
        cachedAdblock = on
    }

    /**
     * Layout widths the page can be laid out at, in CSS pixels, cycled from the screen's top bar —
     * the equivalent of Chrome DevTools' device emulation. `0` means "don't pretend": mobile user
     * agent and the phone's own width, which gets Spotify's mobile page (no player, but browsable).
     *
     * A narrower desktop width is the usable default: the player is responsive, so at 1024 it still
     * shows everything while being scaled down far less than at 1280.
     */
    val LAYOUT_WIDTHS = listOf(1024, 1280, 800, 0)

    private const val DEFAULT_LAYOUT_WIDTH = 1024

    @Volatile private var cachedLayoutWidth = DEFAULT_LAYOUT_WIDTH

    /** The WebView's own user agent, kept so the Chrome version survives our overrides. */
    @Volatile private var systemUserAgent: String? = null

    /** Current layout width, read from prefs and cached. `0` = mobile page. */
    fun layoutWidth(context: Context): Int {
        cachedLayoutWidth = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_LAYOUT_WIDTH, DEFAULT_LAYOUT_WIDTH)
        return cachedLayoutWidth
    }

    /**
     * Moves to the next width and applies it, returning the new value. The user agent is read when a
     * request is made and the page branches on it at load time, so switching to or from the mobile
     * page reloads; a pure width change only needs the viewport re-injected.
     */
    fun cycleLayoutWidth(context: Context): Int {
        val current = layoutWidth(context)
        val next = LAYOUT_WIDTHS[(LAYOUT_WIDTHS.indexOf(current).coerceAtLeast(0) + 1) % LAYOUT_WIDTHS.size]
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { putInt(KEY_LAYOUT_WIDTH, next) }
        cachedLayoutWidth = next

        val wv = webView ?: return next
        mainHandler.post {
            runCatching {
                // Compare against the agent the WebView is *actually* carrying, not against the
                // previous preference: playback switches it to the phone agent behind the screen's
                // back (see [playSpotifyUrl]), so the two can disagree.
                val want = userAgentFor(next != 0, systemUserAgent ?: wv.settings.userAgentString)
                if (wv.settings.userAgentString != want) {
                    wv.settings.userAgentString = want
                    wv.reload()
                } else {
                    wv.evaluateJavascript(viewportJs(next), null)
                }
            }
        }
        return next
    }

    /**
     * Spotify serves a cut-down page to phone user agents: the library turns into a "get the app"
     * pitch instead of a browsable library, which is what made the embed useless on a phone. Driving
     * it with a desktop UA gets the real player. The Chrome major version is taken from the system
     * WebView's own UA so it never goes stale as the device updates.
     */
    private fun userAgentFor(desktop: Boolean, systemUa: String): String =
        if (desktop) WebUserAgents.desktop(systemUa) else WebUserAgents.mobile(systemUa)

    // -------------------------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------------------------

    /**
     * Returns the shared WebView, creating it on first use. Uses the application context on purpose:
     * the instance outlives the screen so audio keeps playing after navigating away.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreate(context: Context): WebView {
        webView?.let { return it }
        val width = layoutWidth(context)
        adblockEnabled(context)
        val wv = WebView(context.applicationContext).apply {
            // See the note in SpotifyLoginWebView: Compose's AndroidView would otherwise leave this
            // on WRAP_CONTENT, which makes WebView force Blink's layout height to zero and breaks
            // every `vh`/`inset:0` rule the page has.
            layoutParams = android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // Nothing of this device's is for a page to open; until Android 11 the default says it is.
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                val systemUa = userAgentString
                systemUserAgent = systemUa
                userAgentString = userAgentFor(width != 0, systemUa)
                // Honour the viewport meta that [viewportJs] writes; without this the desktop markup
                // is laid out in a phone-width viewport and its columns collapse into vertical
                // strips of text. The fit-to-screen zoom comes from the `initial-scale` in that meta
                // rather than from loadWithOverviewMode, which only applies at load time. Zoom stays
                // available for whatever ends up too small.
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webChromeClient = object : WebChromeClient() {
                // Widevine/EME. Without this the player dies with "No supported keysystem was found".
                override fun onPermissionRequest(request: PermissionRequest?) {
                    val resources = request?.resources ?: return
                    if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in resources) {
                        request.grant(resources)
                        return
                    }
                    super.onPermissionRequest(request)
                }

                // The page's own errors, which until now went nowhere. "No media element" says the
                // player was never built; it cannot say why. Whatever threw on the way to building it
                // said so here, and the self-test can now quote it instead of guessing.
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    val m = consoleMessage ?: return false
                    if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        val source = m.sourceId().orEmpty().substringAfterLast('/').take(28)
                        // Full text to the log — the self-test's copy is cut to fit on screen, and the
                        // part that names the failing API is often past the cut.
                        android.util.Log.w(
                            "WebPlayerController",
                            "page error: ${m.message()} (${m.sourceId()}:${m.lineNumber()})"
                        )
                        // 200, not 120: the message that matters now carries a stack, and a stack cut
                        // at 120 characters is one frame — which is the frame inside the shim.
                        recordPageError("${m.message().take(200)} ($source:${m.lineNumber()})")
                    }
                    return false
                }
            }

            webViewClient = object : WebViewClient() {
                override fun onReceivedHttpAuthRequest(view: WebView?, handler: android.webkit.HttpAuthHandler?, host: String?, realm: String?) {
                    if (!com.varuna.rustify.AndroidProxy.answer(handler, host)) super.onReceivedHttpAuthRequest(view, handler, host, realm)
                }

                // The media hook has to be in place before the page's own code calls play(), so it
                // goes in as early as the WebView will let us rather than waiting for the load to
                // finish. Idempotent, so re-running it later costs nothing.
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    runCatching {
                        // The shim has to beat the bundle's own feature detection, so it goes first
                        // and at the earliest hook there is.
                        if (view?.settings?.userAgentString?.contains("Windows") == true) {
                            view.evaluateJavascript(JS_DESKTOP_SHIM, null)
                            view.evaluateJavascript(JS_BUILD_PROBE, null)
                            view.evaluateJavascript(JS_VISIBLE_SHIM, null)
                            view.evaluateJavascript(JS_NET_HOOK, null)
                            view.evaluateJavascript(JS_DISMISS_CONSENT, null)
                            view.evaluateJavascript(JS_PROMISE_TRACE, null)
                        }
                        view?.evaluateJavascript(JS_ERROR_HOOK, null)
                        view?.evaluateJavascript(JS_EME_RELAX, null)
                        view?.evaluateJavascript(JS_MEDIA_HOOK, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    applyPageTweaks(view)
                }

                // The renderer is a separate process, and in the background it is the first thing
                // the system kills for memory. Unhandled, its death takes the app down with it;
                // handled, only the web player stops, and opening it again builds a new one.
                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: android.webkit.RenderProcessGoneDetail?
                ): Boolean {
                    android.util.Log.w(
                        "WebPlayerController",
                        "renderer gone (crashed=${detail?.didCrash()}); the web player is rebuilt on next open"
                    )
                    // Qualified: inside this `apply` a bare destroy() is the WebView's own, and until 6.3 that is what ran. The
                    // dead page stayed in `webView`, and every song after it was sent there.
                    if (view != null && view === webView) {
                        crashed = detail?.didCrash() == true
                        this@WebPlayerController.destroy()
                        onGone?.invoke()
                    }
                    else runCatching { (view?.parent as? ViewGroup)?.removeView(view); view?.destroy() }
                    return true
                }

                // The player is a single-page app: after the first load it swaps the DOM without
                // ever finishing another page, so the tweaks have to be re-applied here too.
                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    applyPageTweaks(view)
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val req = request ?: return null
                    if (req.isForMainFrame) return null
                    // Before the switch on purpose: this is a stub for a resource that fails, not a
                    // filter, and turning filtering off must not put the page back into the state
                    // where a dead consent script stops playback. See [NEUTRALISED_HOSTS].
                    if (isNeutralised(req.url?.host)) {
                        val t = resourceTypeOf(req)
                        android.util.Log.d("WebPlayerController", "stubbed $t ${req.url}")
                        recordBlocked(t, req.url?.host)
                        return blockedResponse(blockedMimeFor(t))
                    }
                    if (!cachedAdblock) return null
                    // Spotify's own infrastructure is never filtered — see [FIRST_PARTY_HOSTS].
                    if (isFirstParty(req.url?.host)) return null
                    val url = req.url?.toString() ?: return null
                    if (!url.startsWith("http")) return null
                    val type = resourceTypeOf(req)
                    val blocked = runCatching {
                        JniCore.adblockMatchesNative(url, SPOTIFY_WEB, type)
                    }.getOrDefault(false)
                    if (!blocked) return null
                    // Logged, because a blocked request that breaks the page is indistinguishable
                    // from one that does not until something breaks — and one of these cost fourteen
                    // rounds. Settings → Logs.
                    android.util.Log.d("WebPlayerController", "blocked $type $url")
                    recordBlocked(type, req.url?.host)
                    return blockedResponse(blockedMimeFor(type))
                }
            }
        }
        webView = wv
        return wv
    }

    /** Detaches the WebView from its parent without destroying it (playback continues). */
    fun detachFromParent() {
        val wv = webView ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
    }

    /** Stops playback and tears the WebView down. Call when leaving web-player mode for good. */
    fun destroy() {
        val wv = webView ?: return
        runCatching { wv.evaluateJavascript(JS_PAUSE, null) }
        detachFromParent()
        runCatching { wv.stopLoading() }
        runCatching { wv.destroy() }
        webView = null
        stateGeneration++
        _state.value = WebState()
        // Nothing left to filter; free the compiled rule set.
        AdblockFilters.release()
    }

    /**
     * Loads the player unless a real page is already open. `about:blank` counts as "no page": a fresh
     * WebView sits on it with a non-null url, so testing for null alone left the blank document in
     * place and everything that needs a secure context failed against it.
     */
    fun loadHomeIfNeeded() {
        val wv = webView ?: return
        val url = wv.url
        if (url.isNullOrBlank() || url == BLANK) {
            mainHandler.post { com.varuna.rustify.AndroidProxy.forPages { runCatching { wv.loadUrl(SPOTIFY_WEB) } } }
        }
    }

    /** The phone page, the one that plays, so the first song finds it loaded. A page already open is left alone. */
    fun warmUp() {
        val wv = webView ?: return
        val url = wv.url
        if (!url.isNullOrBlank() && url != BLANK) return
        crashed = false
        asPhone(wv)
        loadHomeIfNeeded()
    }

    private fun asPhone(wv: WebView) {
        runCatching {
            val ua = userAgentFor(false, systemUserAgent ?: wv.settings.userAgentString)
            if (wv.settings.userAgentString != ua) wv.settings.userAgentString = ua
        }
    }

    /** Empties the page. Paused is not enough for one that never started: it can still start by itself, over the song that took its place. */
    fun leave() {
        val wv = webView ?: return
        stateGeneration++
        _state.value = WebState()
        mainHandler.post { runCatching { wv.stopLoading(); wv.loadUrl(BLANK) } }
    }

    private const val BLANK = "about:blank"

    // -------------------------------------------------------------------------------------------
    // Commands
    // -------------------------------------------------------------------------------------------

    private fun run(js: String) {
        val wv = webView ?: return
        mainHandler.post { runCatching { wv.evaluateJavascript(js, null) } }
    }

    fun play() = run(JS_PLAY)
    fun pause() = run(JS_PAUSE)

    /**
     * Presses play only if nothing is playing yet. Used while waiting for a freshly opened track to
     * start: the SPA renders its transport asynchronously, so the first click can land before the
     * button exists. Safe to repeat — it is a no-op once the media element is running.
     */
    fun nudgePlay() = run(JS_AUTOPLAY)

    /**
     * What the last attempt to press play actually did — which selector matched, or that none did.
     *
     * "Playback did not start" has several causes that look the same from outside: the button was
     * never found, it was found and pressed and the page still refused (no Premium, region block),
     * or the page was not the one we thought. The self-test reports this so they can be told apart.
     */
    @Volatile var lastPlayAttempt: String? = null
        private set

    /**
     * The last few distinct JavaScript errors the page reported, newest last.
     *
     * A page that throws on the way to building its player looks, from here, exactly like a page that
     * simply has not built it yet — both answer "no media element". Keeping the console errors turns
     * that dead end into a name and a line number. Distinct only: a broken bundle repeats the same
     * error hundreds of times and the interesting one is rarely the last.
     */
    private val pageErrorLog = ArrayDeque<String>()

    /**
     * Errors that have been chased down and are not it, kept out of the handful the self-test can
     * show. The reCAPTCHA frame belongs to a login widget that is not on the path to audio, and it
     * was taking one of the few slots.
     *
     * **`cookielaw.org` is no longer on this list**, and its removal is the correction worth keeping.
     * It was dismissed on the reasoning that Firefox blocks the same script and plays anyway — true,
     * and irrelevant: uBlock Origin also removes the *element*, and our filtering is network-level
     * only, so here the banner rendered with no script left to dismiss it and sat on top of the page.
     * The device picker eventually found it: the only labelled control on the page was "Configuración
     * de cookies". A filter list for "errors already explained" is exactly where a wrong explanation
     * goes to hide, so this one stays short.
     *
     * Nothing is lost either way — every console error still goes to the log in full
     * (Settings → Logs).
     */
    private val KNOWN_NOISE = listOf("requestStorageAccess")

    private fun recordPageError(message: String) {
        if (KNOWN_NOISE.any { it in message }) return
        synchronized(pageErrorLog) {
            if (message in pageErrorLog) return
            pageErrorLog.addLast(message)
            while (pageErrorLog.size > 8) pageErrorLog.removeFirst()
        }
    }

    fun pageErrors(): List<String> = synchronized(pageErrorLog) { pageErrorLog.toList() }

    fun clearPageErrors() {
        synchronized(pageErrorLog) { pageErrorLog.clear() }
        synchronized(blockedLog) { blockedLog.clear(); blockedScripts = 0 }
    }

    /**
     * What the filter engine actually stopped during the last attempt.
     *
     * The MIME fix for blocked scripts changed nothing, and there are two very different reasons it
     * might not have: either we never blocked that script and it failed on the network on its own, or
     * we did and an empty script is not enough. The self-test cannot tell them apart from the page's
     * side — a request that was refused and one that was answered with nothing both end at the same
     * `resource failed` line — but this side knows exactly which requests it stopped.
     *
     * Hosts rather than URLs, deduplicated: the interesting question is *which third parties*, and a
     * page load blocks the same tracker a dozen times.
     */
    private val blockedLog = LinkedHashSet<String>()
    @Volatile private var blockedScripts = 0

    private fun recordBlocked(type: String, host: String?) {
        val h = host ?: return
        if (type == "script") blockedScripts++
        synchronized(blockedLog) {
            if (blockedLog.size < 10) blockedLog.add(h)
        }
    }

    fun blockedSummary(): String = synchronized(blockedLog) {
        if (blockedLog.isEmpty()) return "none blocked"
        "${blockedLog.size} hosts, $blockedScripts scripts: ${blockedLog.joinToString(" ")}"
    }

    fun togglePlayPause() = run(click("control-button-playpause"))
    // No next/previous here on purpose: opening a track URL leaves Spotify's own context holding
    // that single song, so its skip buttons have nowhere to go. Queue navigation belongs to
    // AudioPlayerService, which then opens the next track in the page with playSpotifyUrl.

    /** Seeks the underlying media element directly — far more reliable than dragging its slider. */
    fun seekTo(positionMs: Long) = run(
        "(function(){$JS_MEDIA_FN var m=__rmMedia(); if(m){m.currentTime=${positionMs / 1000.0};}})();"
    )

    /**
     * Opens a Spotify entity in the page and starts it. [url] is a plain https Spotify URL; the page
     * is a SPA, so this navigates and then autoplays once the transport button appears.
     *
     * **Playback always uses the phone page**, whatever layout the screen is browsing in. Since 4.2
     * there is no switch: the desktop page is refused by the server (docs 101 §12), measured.
     *
     * The desktop page was the obvious choice — it is the one with a real library — but measured, it
     * does not play here. The self-test reached the point of reporting
     * `clicked [data-testid="action-bar-row"] [data-testid="play-button"]` on the correct track
     * address, with WebView, session and Widevine all passing, and nothing ever started. The phone
     * page, by contrast, starts instantly on a plain tap, so it is the default.
     */
    fun playSpotifyUrl(url: String) {
        val wv = webView ?: return
        // Clear the mirrored state first. It still describes the *previous* track, and until the new
        // page loads it would read as "already playing" — which is exactly what awaitPlaybackStart
        // is looking for, so the watchdog would declare success before anything had happened.
        stateGeneration++
        crashed = false
        _state.value = WebState()
        mainHandler.post {
            asPhone(wv)
            com.varuna.rustify.AndroidProxy.forPages { runCatching { wv.loadUrl(url) } }
            // The SPA needs a moment to render its transport before the click lands.
            mainHandler.postDelayed(
                { runCatching { wv.evaluateJavascript(JS_AUTOPLAY, null) } }, 2500
            )
        }
    }

    // -------------------------------------------------------------------------------------------
    // State polling
    // -------------------------------------------------------------------------------------------

    /**
     * Reads the page's current playback state. Called on a timer by the player service; results feed
     * the app's own UI. Silently keeps the last known state if the page isn't ready.
     */
    fun refreshState() {
        val wv = webView ?: return
        // `evaluateJavascript` answers asynchronously, so a reply issued before a navigation can land
        // after it and resurrect the previous track's state. Stamp each read and drop stale replies.
        val generation = stateGeneration
        mainHandler.post {
            runCatching {
                wv.evaluateJavascript(JS_READ_STATE) { raw ->
                    if (generation != stateGeneration) return@evaluateJavascript
                    val json = unquote(raw) ?: return@evaluateJavascript
                    runCatching {
                        val o = JSONObject(json)
                        val previous = _state.value
                        _state.value = WebState(
                            available = o.optBoolean("available", false),
                            hasLocalMedia = o.optBoolean("local", false),
                            isPlaying = o.optBoolean("playing", false),
                            starved = o.optBoolean("starved", false),
                            refused = o.optBoolean("refused", false),
                            title = o.optString("title"),
                            artist = o.optString("artist"),
                            artworkUrl = o.optString("artwork"),
                            positionMs = (o.optDouble("position", 0.0) * 1000).toLong(),
                            durationMs = (o.optDouble("duration", 0.0) * 1000).toLong()
                        )
                        // Only nudge the session when something it displays actually moved; the
                        // position changes on every poll, so compare the rest separately.
                        val now = _state.value
                        val meaningful = previous.isPlaying != now.isPlaying ||
                            previous.title != now.title ||
                            previous.available != now.available ||
                            kotlin.math.abs(previous.positionMs - now.positionMs) > 900
                        if (meaningful) onStateChanged?.invoke()
                    }
                }
            }
        }
    }

    /**
     * Runs [js] and returns its result, or null if the page never answered within [timeoutMs] (no
     * WebView, navigation in flight, script threw). Suspending counterpart of [run], used by the
     * playback watchdog and by [WebPlayerDiagnostics].
     */
    suspend fun eval(js: String, timeoutMs: Long = 5_000): String? = withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<String?> { cont ->
            val wv = webView
            if (wv == null) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            mainHandler.post {
                runCatching {
                    wv.evaluateJavascript(js) { raw ->
                        if (cont.isActive) cont.resume(unquote(raw))
                    }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    /**
     * Waits until a **real, secure** document has been parsed.
     *
     * `loadUrl` is asynchronous, so evaluating JavaScript straight after asking for a page runs
     * against no document and comes back `null` — which reads as "JavaScript is broken" when it only
     * means "too early". Anything that inspects the page has to go through here first.
     *
     * Readiness alone is not enough, and getting that wrong was a real bug: `about:blank` reports
     * `readyState === "complete"` immediately, so waiting only for that succeeded against the empty
     * document the WebView starts on. Scripts run there, so a self-test would tick "JavaScript works"
     * and then fail everything that needs the page — `about:blank` is **not a secure context**, so
     * `requestMediaKeySystemAccess` (Widevine) is simply not available on it. Hence the secure-context
     * requirement here.
     */
    suspend fun awaitPageReady(timeoutMs: Long = 20_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val parts = eval(JS_PAGE_STATE, timeoutMs = 2_000)?.split('|')
            val ready = parts?.getOrNull(0) == "interactive" || parts?.getOrNull(0) == "complete"
            val secure = parts?.getOrNull(1) == "1"
            if (ready && secure) return true
            delay(300)
        }
        return false
    }

    /**
     * One line describing the media elements the page holds, for the self-test.
     *
     * "Playback started" is now decided from an element that may be detached, may be one of several,
     * and may be a silent placeholder — so when the test passes, this is the evidence that it passed
     * on something real, and when it fails, it says whether there was anything to look at.
     */
    suspend fun mediaReport(): String = eval(JS_MEDIA_REPORT, timeoutMs = 2_000) ?: "no answer"

    /**
     * What the page is telling the user, if anything.
     *
     * Eleven rounds have gone into reading the page's machinery — its requests, its counters, its
     * console — and none into reading the page. A web player that cannot play usually says so, in a
     * sentence, in the language of the account: a toast, an inline notice, a dialog. If Spotify is
     * refusing this for a reason it has a name for, that name is on screen and nowhere else, because
     * a refusal the product expects is not an error the console reports.
     */
    suspend fun pageNotice(): String = eval(JS_PAGE_NOTICE, timeoutMs = 2_000).orEmpty()

    /** Current page address, for diagnostics. Null when the page cannot be asked. */
    suspend fun currentUrl(): String? =
        eval(JS_PAGE_STATE, timeoutMs = 2_000)?.split('|')?.getOrNull(2)

    /**
     * Waits until the page is actually producing audio, re-pressing play periodically while it is
     * not. Returns false on timeout, which is what tells the caller the web player could not serve
     * this track and the normal engine should take over.
     *
     * Both conditions matter: `isPlaying` alone can be true for a beat before the stream really
     * starts, so the position has to have moved off zero as well.
     */
    suspend fun awaitPlaybackStart(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var polls = 0
        var presses = 0
        lastPlayAttempt = null
        val page = webView ?: return false
        while (System.currentTimeMillis() < deadline) {
            delay(POLL_INTERVAL_MS)
            // It died, and another one would know nothing of this song.
            if (webView !== page) return false
            refreshState()
            polls++
            val s = _state.value
            // The first polls are ignored: a navigation that has not committed yet can still be
            // answered by the outgoing page, which reads as "already playing".
            if (polls > 2 && s.refused) return false
            if (polls > 2 && s.available && s.isPlaying && s.positionMs > 0) return true
            // Pressed at ~1.6 s, when the transport has usually rendered, and once more at ~4.8 s.
            // Not gated on `available` ("there is a media element or media-session metadata"), which
            // is false on a page that has never played — exactly when play needs pressing.
            //
            // Twice and no more (T11). This used to press every 1.6 s for the whole wait: about nine
            // play commands in eleven seconds at a server that was not going to answer, which is the
            // kind of pattern an anti-abuse system penalises — and the session was lost once during
            // the 3.7.4 investigation. Read rather than fired and forgotten: it is the only evidence of
            // whether the button was even there, and it is what the self-test reports on failure.
            if (presses < MAX_PLAY_PRESSES && polls % 8 == 4) {
                presses++
                lastPlayAttempt = eval(JS_AUTOPLAY, timeoutMs = 2_000) ?: "no answer"
            }
        }
        return false
    }

    private const val MAX_PLAY_PRESSES = 2

    private const val POLL_INTERVAL_MS = 400L

    /** `evaluateJavascript` hands back a JSON-encoded string; unwrap it to the raw payload. */
    private fun unquote(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            if (raw.startsWith("\"")) JSONObject("{\"v\":$raw}").getString("v") else raw
        }.getOrNull()
    }

    /** Re-applies the layout width and the tap/pointer bridges. Cheap and idempotent. */
    private fun applyPageTweaks(view: WebView?) {
        val wv = view ?: return
        runCatching {
            // Only widen a page that was actually served as the desktop one. Playback switches the
            // agent to the phone (see [playSpotifyUrl]), so the stored width can outlive the layout
            // it belongs to — and laying the phone page out at 1024px just shrinks it to nothing.
            val desktopPage = wv.settings.userAgentString.contains("Windows")
            if (cachedLayoutWidth != 0 && desktopPage) wv.evaluateJavascript(viewportJs(cachedLayoutWidth), null)
            if (desktopPage) {
                wv.evaluateJavascript(JS_DESKTOP_SHIM, null)
                wv.evaluateJavascript(JS_BUILD_PROBE, null)
                wv.evaluateJavascript(JS_VISIBLE_SHIM, null)
                wv.evaluateJavascript(JS_NET_HOOK, null)
                wv.evaluateJavascript(JS_DISMISS_CONSENT, null)
                wv.evaluateJavascript(JS_PROMISE_TRACE, null)
            }
            wv.evaluateJavascript(JS_ERROR_HOOK, null)
            wv.evaluateJavascript(JS_EME_RELAX, null)
            wv.evaluateJavascript(JS_MEDIA_HOOK, null)
            if (cachedAdblock) wv.evaluateJavascript(JS_QUIET, null)
            wv.evaluateJavascript(JS_TAP_TO_PLAY, null)
            wv.evaluateJavascript(JS_POINTER_BRIDGE, null)
        }
    }

    // -------------------------------------------------------------------------------------------
    // Virtual mouse
    // -------------------------------------------------------------------------------------------

    /**
     * Moves the virtual cursor to ([fx], [fy]) — fractions of the visible page, 0..1 — and sends the
     * hover events that go with it. Spotify's desktop layout hides the per-row play button until the
     * row is hovered, which a touchscreen never does.
     */
    fun pointerMove(fx: Float, fy: Float) = run(pointerJs(fx, fy, "move"))

    /** Clicks at ([fx], [fy]). [double] sends the double-click that plays a track row. */
    fun pointerClick(fx: Float, fy: Float, double: Boolean) =
        run(pointerJs(fx, fy, if (double) "dblclick" else "click"))

    /** Scrolls the scrollable element under ([fx], [fy]) by [dx]/[dy] CSS pixels. */
    fun pointerScroll(fx: Float, fy: Float, dx: Float, dy: Float) =
        run(pointerJs(fx, fy, "scroll", dx, dy))

    /**
     * What a blocked request answers. Shared with WebPlayerScreen.
     *
     * An empty body is not enough on its own. A cross-origin `fetch()` answered without CORS headers
     * does not fail as "nothing came back" — it fails as a **security violation**, and the promise
     * rejects with a `TypeError` the caller never expected. Measured on the desktop page: blocking
     * Spotify's error sink produced *Access to fetch at 'https://…sentry.io/…' has been blocked*,
     * and an `Uncaught (in promise) undefined` from the bundle right behind it.
     *
     * A blocked tracker should look like a request that worked and returned nothing: an empty `200`
     * with permissive CORS headers. It stays blocked — nothing leaves the device — but the page's own
     * error handling gets an answer it knows how to deal with.
     *
     * **And the content type has to match what was asked for.** This answered everything as
     * `text/plain`, which for a `<script>` is not "empty", it is *refused*: Chromium will not execute
     * a script served with a non-executable MIME type, and the element fires **`error`**. Fourteen
     * rounds of measurement ended on that event —
     * `reject(undefined) @ … < HTMLScriptElement.onError (vendor~web-player…)` — with the player
     * abandoning its startup before it ever attached the MediaSource. The blocked script was
     * `cdn.cookielaw.org/otSDKStub.js`, in every log since the first one, dismissed as noise twice.
     *
     * So a blocked script is answered as empty JavaScript, a stylesheet as empty CSS, and an image as
     * a real 1×1 GIF — an empty body would fail to decode and fire `error` just the same. This is why
     * Firefox with uBlock Origin plays the same page while blocking the same script: uBO neutralises a
     * script by serving an empty *script*, not by making the load fail.
     */
    internal fun blockedResponse(mime: String = "text/plain"): WebResourceResponse {
        val body = if (mime == "image/gif") TRANSPARENT_GIF else ByteArray(0)
        val res = WebResourceResponse(mime, "utf-8", ByteArrayInputStream(body))
        runCatching {
            res.setStatusCodeAndReasonPhrase(200, "OK")
            res.responseHeaders = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Methods" to "GET, POST, OPTIONS",
                "Access-Control-Allow-Headers" to "*",
                "Cache-Control" to "no-store"
            )
        }
        return res
    }

    /**
     * The MIME type a blocked request should be answered with, from what it asked for.
     *
     * Anything not listed keeps `text/plain`: `fetch`/XHR callers read the body, not the header, and an
     * empty one is what they should see.
     */
    internal fun blockedMimeFor(resourceType: String): String = when (resourceType) {
        "script" -> "application/javascript"
        "stylesheet" -> "text/css"
        "image" -> "image/gif"
        else -> "text/plain"
    }

    /** Smallest valid GIF there is: 1×1, fully transparent. Decodes, so it fires `load`. */
    private val TRANSPARENT_GIF = byteArrayOf(
        0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00, 0x01, 0x00, 0x80.toByte(), 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x21, 0xF9.toByte(), 0x04, 0x01, 0x00, 0x00, 0x00,
        0x00, 0x2C, 0x00, 0x00, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02, 0x02, 0x44,
        0x01, 0x00, 0x3B
    )

    internal fun resourceTypeOf(request: WebResourceRequest): String {
        if (request.isForMainFrame) return "document"
        val accept = request.requestHeaders?.get("Accept").orEmpty()
        val path = request.url.path.orEmpty().lowercase()
        return when {
            accept.contains("text/css") || path.endsWith(".css") -> "stylesheet"
            accept.contains("image/") ||
                Regex("\\.(png|jpe?g|gif|webp|svg|ico)$").containsMatchIn(path) -> "image"
            path.endsWith(".js") || accept.contains("javascript") -> "script"
            Regex("\\.(mp3|mp4|m4a|ogg|webm|aac)$").containsMatchIn(path) -> "media"
            else -> "xmlhttprequest"
        }
    }
}
