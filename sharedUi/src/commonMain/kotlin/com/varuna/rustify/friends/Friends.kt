// sharedUi/src/commonMain/kotlin/com/varuna/rustify/friends/Friends.kt
package com.varuna.rustify.friends

import com.varuna.rustify.bridge.ChatMessage
import com.varuna.rustify.bridge.Contact
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.Friend
import com.varuna.rustify.bridge.FriendsConfig
import com.varuna.rustify.bridge.FriendsLink
import com.varuna.rustify.bridge.FriendsNews
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.Standing
import com.varuna.rustify.engine.PrivateSession
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.platform.Log
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppPlatform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * People one chose, over Nostr: no account and no server of ours (docs serie-4.x/30 §4). The keys, the encryption and who may
 * be heard are the core's (`core_engine/src/friends`).
 *
 * It is connected only while the app is open or playing. There are no notifications with it closed, and there cannot be
 * without a server that knows of everybody; what was sent meanwhile is there on opening.
 *
 * Runs on the main thread.
 */
object Friends {
    data class Ui(
        val on: Boolean = false,
        /** Of [relays], how many answer. */
        val open: Int = 0,
        val relays: List<String> = emptyList(),
        val name: String = "",
        val friends: List<Friend> = emptyList(),
        val link: FriendsLink? = null,
    ) {
        val unread: Int get() = friends.sumOf { if (it.standing == Standing.ASKING) 1 else it.unread }
        fun of(id: String): Friend? = friends.firstOrNull { it.id == id }
    }

    /** Somebody's link was opened. Nothing is done until the person says so. */
    data class Invitation(val who: Contact, val link: String)

    /** Large, of different people, and free to use. */
    val RELAYS = listOf("wss://nos.lol", "wss://relay.damus.io", "wss://relay.primal.net")

    private const val TAG = "Friends"
    private const val ON = "friends_on"
    private const val KEY = "friends_key"
    private const val NAME = "friends_name"
    private const val MINE = "friends_relays"
    private const val TOP_AT = "friends_top_at"
    private const val LINGER_MS = 120_000L
    /** Said again before the others stop believing it. */
    private const val AGAIN_MS = 5 * 60_000L
    private const val TOP_EVERY_MS = 24 * 3_600_000L

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui
    private val _invited = MutableStateFlow<Invitation?>(null)
    val invited: StateFlow<Invitation?> = _invited
    private val _chat = MutableStateFlow<List<ChatMessage>>(emptyList())
    /** What was said with the friend whose chat is open. */
    val chat: StateFlow<List<ChatMessage>> = _chat

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private lateinit var platform: AppPlatform
    private lateinit var player: PlayerController
    /** Something came from somebody, to be said on screen. */
    private var tell: (FriendsNews) -> Unit = {}
    private var running: Job? = null
    private var listening: Job? = null
    private var joined: FriendsConfig? = null
    private var talkingTo: String? = null
    private var foreground = true
    private var lastNeeded = 0L
    private var saidNow: JsonObject? = null
    private var saidAt = 0L

    private val prefs: KeyValueStore get() = platform.prefs()

    fun start(platform: AppPlatform, player: PlayerController, tell: (FriendsNews) -> Unit) {
        this.platform = platform
        this.player = player
        this.tell = tell
        if (running?.isActive == true) return
        running = scope.launch {
            launch { player.state.map { it.currentTrack?.id to it.isPlaying }.distinctUntilChanged().collect { wake.trySend(Unit) } }
            run()
        }
    }

    fun setForeground(value: Boolean) {
        foreground = value
        wake.trySend(Unit)
    }

    private fun config(): FriendsConfig? {
        if (!prefs.getBoolean(ON, false)) return null
        val key = prefs.getString(KEY)?.takeIf { it.isNotBlank() } ?: return null
        return FriendsConfig(key, prefs.getString(NAME).orEmpty(), relays())
    }

    private fun relays(): List<String> = prefs.getString(MINE)?.lines()?.filter { it.isNotBlank() }?.ifEmpty { null } ?: RELAYS

    // ---- Oneself -----------------------------------------------------------------------------------

    suspend fun setOn(on: Boolean) {
        if (on && prefs.getString(KEY).isNullOrBlank()) prefs.putString(KEY, CoreRequests.friendsNewKey())
        prefs.putBoolean(ON, on)
        _ui.update { it.copy(on = on) }
        wake.trySend(Unit)
    }

    val savedName: String get() = prefs.getString(NAME).orEmpty()

    fun setName(name: String) {
        prefs.putString(NAME, name.trim().take(40))
        wake.trySend(Unit)
    }

    /** One address a line; none is [RELAYS]. */
    fun setRelays(text: String) {
        prefs.putString(MINE, text.lines().map(String::trim).filter { it.isNotEmpty() }.take(4).joinToString("\n"))
        wake.trySend(Unit)
    }

    /** What makes another device be this same person. */
    fun key(): String = prefs.getString(KEY).orEmpty()

    /** Whether it was one. The friends of before are kept, for the key of before. */
    suspend fun useKey(key: String): Boolean {
        val asked = FriendsConfig(key.trim().lowercase(), prefs.getString(NAME).orEmpty(), relays())
        if (runCatching { CoreRequests.friendsLink(asked) }.isFailure) return false
        prefs.putString(KEY, asked.key)
        setOn(true)
        return true
    }

    /** The key, the friends and what was said go from here for good. */
    suspend fun forget() {
        part(forget = true)
        prefs.remove(KEY)
        setOn(false)
    }

    // ---- Being there -------------------------------------------------------------------------------

    private suspend fun run() {
        while (scope.isActive) {
            try {
                val wanted = config()
                _ui.update { it.copy(on = wanted != null, name = prefs.getString(NAME).orEmpty(), relays = relays()) }
                val now = currentTimeMillis()
                if (foreground || player.state.value.isPlaying) lastNeeded = now
                val needed = wanted?.takeIf { now - lastNeeded < LINGER_MS }
                if (needed != joined) {
                    part()
                    if (needed != null) join(needed)
                }
                if (joined != null) {
                    sayWhatPlays()
                    sayTop()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "friends", e)
            }
            if (joined != null) withTimeoutOrNull(60_000L) { wake.receive() } else wake.receive()
        }
    }

    private suspend fun join(config: FriendsConfig) {
        CoreRequests.friendsJoin(config)
        joined = config
        saidNow = null
        saidAt = 0
        val link = runCatching { CoreRequests.friendsLink(config) }.getOrNull()
        _ui.update { it.copy(link = link) }
        refresh()
        listening = scope.launch { listen() }
    }

    private suspend fun part(forget: Boolean = false) {
        if (joined == null) return
        joined = null
        listening?.cancel()
        _ui.update { it.copy(open = 0, friends = emptyList(), link = null) }
        CoreRequests.friendsLeave(forget)
    }

    private suspend fun listen() {
        while (scope.isActive) {
            val news = try {
                CoreRequests.friendsPoll(25_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "friendsPoll", e)
                delay(3_000)
                emptyList()
            }
            if (news.isEmpty()) continue
            if (news.any { it.type == "chat" && it.id == talkingTo }) reread()
            refresh()
            // What is on screen is not told again.
            news.filter { (it.type == "message" && !(foreground && it.id == talkingTo)) || it.type == "request" }.forEach(tell)
        }
    }

    private suspend fun refresh() {
        val state = runCatching { CoreRequests.friendsState() }.getOrNull() ?: return
        _ui.update { it.copy(open = state.open, friends = state.friends) }
    }

    /** What plays, for whoever may see it; the core knows who. */
    private suspend fun sayWhatPlays() {
        val st = player.state.value
        val now = st.currentTrack?.takeIf { st.isPlaying && !PrivateSession.on.value }?.let(SentThings::song)
        val at = currentTimeMillis()
        if (_ui.value.friends.none { it.sharesNow } || (now == saidNow && (now == null || at - saidAt < AGAIN_MS))) return
        saidNow = now
        saidAt = at
        CoreRequests.friendsDo("now") { put("body", now ?: JsonNull) }
    }

    private suspend fun sayTop(again: Boolean = false) {
        if (_ui.value.friends.none { it.sharesTop }) return
        val at = currentTimeMillis()
        if (!again && at - prefs.getLong(TOP_AT, 0) < TOP_EVERY_MS) return
        val taste = CoreRequests.tasteWrite(prefs.getString(NAME).orEmpty())
        prefs.putLong(TOP_AT, at)
        if (taste.songs > 0) CoreRequests.friendsDo("top") { put("body", buildJsonObject { put("taste", taste.text) }) }
    }

    // ---- The others --------------------------------------------------------------------------------

    /** [query] is that of `rustify://friend?k=…`; a whole link will do. */
    fun invite(query: String) {
        val link = if (query.contains("rustify://", ignoreCase = true)) query else "rustify://friend?$query"
        scope.launch {
            val who = runCatching { CoreRequests.friendsReadLink(link) }.getOrNull()
            if (who != null) _invited.value = Invitation(who, link)
        }
    }

    /** Whether there is a link in [text]; then it is asked about, as if it had been opened. */
    suspend fun paste(text: String): Boolean {
        val who = runCatching { CoreRequests.friendsReadLink(text) }.getOrNull() ?: return false
        _invited.value = Invitation(who, text)
        return true
    }

    fun answered() { _invited.value = null }

    /** Turns it on first where it was not. */
    suspend fun accept(invitation: Invitation) {
        _invited.value = null
        if (!prefs.getBoolean(ON, false) || prefs.getString(KEY).isNullOrBlank()) setOn(true)
        withTimeoutOrNull(10_000L) { while (joined == null) delay(50) }
        order("add") { put("link", invitation.link) }
    }

    /** Done whether or not what asked is still on screen: a dialog goes as soon as it is answered. */
    fun ask(work: suspend () -> Unit) {
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "asked", e)
                platform.toast(e.message ?: "Error", long = true)
            }
        }
    }

    private suspend fun order(what: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        CoreRequests.friendsDo(what, body)
        refresh()
    }

    suspend fun answer(id: String, yes: Boolean) = order("answer") { put("id", id); put("yes", yes) }
    suspend fun remove(id: String, block: Boolean) = order("remove") { put("id", id); put("block", block) }
    suspend fun rename(id: String, alias: String) = order("rename") { put("id", id); put("alias", alias) }

    suspend fun share(id: String, top: Boolean, now: Boolean) {
        val before = _ui.value.of(id)
        order("share") { put("id", id); put("top", top); put("now", now) }
        if (top && before?.sharesTop != true) sayTop(again = true)
        if (now && before?.sharesNow != true) {
            saidNow = null
            saidAt = 0
            sayWhatPlays()
        }
    }

    /** The chat of [id] is on screen. */
    suspend fun open(id: String) {
        if (talkingTo != id) _chat.value = emptyList()
        talkingTo = id
        reread()
    }

    /** And no longer is. */
    fun closed(id: String) {
        if (talkingTo != id) return
        talkingTo = null
        _chat.value = emptyList()
    }

    private suspend fun reread() {
        val id = talkingTo ?: return
        val said = runCatching { CoreRequests.friendsChat(id) }.getOrNull() ?: return
        if (talkingTo != id) return
        _chat.value = said
        if (foreground && (_ui.value.of(id)?.unread ?: 0) > 0) order("read") { put("id", id) }
    }

    suspend fun say(id: String, text: String = "", body: JsonObject? = null, replyTo: String = "") {
        order("say") { put("id", id); put("text", text); body?.let { put("body", it) }; put("replyTo", replyTo) }
        reread()
    }

    /** An empty [reaction] takes it back. */
    suspend fun react(id: String, message: String, reaction: String) {
        order("react") { put("id", id); put("message", message); put("reaction", reaction) }
        reread()
    }

    /** Something to choose a friend for: a song, or the code of a Jam. */
    data class ToSend(val name: String, val body: JsonObject)

    fun toSend(track: FullTrack) = ToSend(track.name, SentThings.song(track))
}
