// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/FriendsScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.PageBackground
import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.Screen
import com.varuna.rustify.bridge.ChatMessage
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.bridge.Friend
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.SpotifyRepository
import com.varuna.rustify.bridge.Standing
import com.varuna.rustify.bridge.TasteBlend
import com.varuna.rustify.bridge.TrackStubs
import com.varuna.rustify.bridge.effectiveCoverUrl
import com.varuna.rustify.friends.Friends
import com.varuna.rustify.friends.SentThings
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.player.LocalPlayer
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.*
import com.varuna.rustify.ui.components.AppMenu
import com.varuna.rustify.ui.components.AppMenuItem
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.deepLinkToken
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jetbrains.compose.resources.stringResource

private val REACTIONS = listOf("❤️", "🔥", "😂", "👏", "🎵", "👎")
private val Quiet = Color(0xFF9A9A9A)

/** Keeps [Friends] connected with the app, and says what comes from them while it is open. */
@Composable
fun FriendsPresence() {
    val platform = LocalAppPlatform.current
    val player = LocalPlayer.current
    val asks = stringResource(Res.string.friends_asks_you)
    val song = stringResource(Res.string.friends_sent_song)
    val jam = stringResource(Res.string.friends_jam)
    LaunchedEffect(player, asks, song, jam) {
        Friends.start(platform, player) { news ->
            if (KidsMode.on) return@start
            val said = when {
                news.type == "request" -> asks
                SentThings.jamOf(news.body) != null -> jam
                else -> news.text.ifBlank { SentThings.songOf(news.body)?.let { "$song ${it.name}" }.orEmpty() }
            }
            platform.toast("${news.name.ifBlank { news.id.take(8) }}: $said", long = true)
        }
    }
    if (platform.kind == AppPlatform.Kind.ANDROID || platform.kind == AppPlatform.Kind.IOS) {
        val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        LaunchedEffect(owner) {
            owner.lifecycle.currentStateFlow.collect { Friends.setForeground(it.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
        }
    }
}

/** Settings → Devices. */
@Composable
internal fun FriendsSection() {
    SettingsTitle(stringResource(Res.string.friends))
    SettingsCard { FriendsSwitch() }
}

@Composable
private fun FriendsSwitch() {
    val platform = LocalAppPlatform.current
    val ui by Friends.ui.collectAsState()
    var name by remember { mutableStateOf(platform.prefs().getString("friends_name").orEmpty()) }
    Hint(stringResource(Res.string.friends_desc))
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        name, { name = it.take(40); Friends.setName(name) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(stringResource(Res.string.friends_name)) },
    )
    Spacer(Modifier.height(8.dp))
    SettingSwitchRow(stringResource(Res.string.friends_enable), stringResource(Res.string.friends_limits), ui.on) { on ->
        Friends.ask { Friends.setOn(on) }
    }
    if (platform.kind == AppPlatform.Kind.WEB) Hint(stringResource(Res.string.friends_web))
}

/** What a friend's link asks, over whatever there is. */
@Composable
internal fun FriendInvitation(host: ShellHost) {
    val invited by Friends.invited.collectAsState()
    val asked = invited ?: return
    val platform = LocalAppPlatform.current
    val ui by Friends.ui.collectAsState()
    var name by remember(asked) { mutableStateOf(ui.name.ifBlank { platform.prefs().getString("friends_name").orEmpty() }) }
    AlertDialog(
        onDismissRequest = { Friends.answered() },
        title = { Text(stringResource(Res.string.friends_add_who, asked.who.name.ifBlank { asked.who.id.take(8) })) },
        text = {
            Column {
                Text(stringResource(Res.string.friends_add_desc))
                if (!ui.on) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(Res.string.friends_limits), fontSize = 13.sp, color = Quiet)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text(stringResource(Res.string.friends_name)) })
            }
        },
        confirmButton = {
            TextButton({
                Friends.ask {
                    Friends.setName(name)
                    Friends.accept(asked)
                    host.navigate(Screen.Friends())
                }
            }) { Text(stringResource(Res.string.friends_add), color = AccentColor) }
        },
        dismissButton = { TextButton({ Friends.answered() }) { Text(stringResource(Res.string.settings_close)) } },
    )
}

/** To whom [thing] goes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SendToFriend(thing: Friends.ToSend, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    val ui by Friends.ui.collectAsState()
    var words by remember { mutableStateOf("") }
    val friends = ui.friends.filter { it.standing == Standing.FRIEND }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = solid(0x1E)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            Text(stringResource(Res.string.friends_send), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(thing.name, color = Quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (friends.isEmpty()) Text(stringResource(Res.string.friends_none), color = Color.White, modifier = Modifier.padding(vertical = 16.dp))
            else OutlinedTextField(words, { words = it.take(500) }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(Res.string.friends_write)) })
            friends.forEach { friend ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onDismiss()
                        Friends.ask {
                            Friends.say(friend.id, words, thing.body)
                            platform.toast(Res.string.friends_sent, friend.shown)
                        }
                    }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Face(friend)
                    Text(friend.shown, color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.AutoMirrored.Filled.Send, null, tint = AccentColor)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** A letter on a colour of their own, which is their key's: a name can be copied, the colour goes with who they are. */
@Composable
private fun Face(friend: Friend) {
    val hue = friend.id.take(4).toIntOrNull(16)?.rem(360)?.toFloat() ?: 0f
    Box(Modifier.size(40.dp).clip(CircleShape).background(Color.hsl(hue, 0.45f, 0.38f)), contentAlignment = Alignment.Center) {
        Text(friend.shown.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FriendsScreen(chat: String?, player: PlayerController, spotify: SpotifyRepository?, onChat: (String) -> Unit, onSearch: (String) -> Unit, onLink: (String) -> Unit, onBack: () -> Unit) {
    val ui by Friends.ui.collectAsState()
    val friend = chat?.let(ui::of)
    var about by remember(chat) { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = PageBackground,
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Text(
                        friend?.shown ?: stringResource(Res.string.friends), color = Color.White, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.settings_back), tint = Color.White) }
                },
                actions = {
                    if (friend != null) IconButton({ about = true }) { Icon(Icons.Default.Info, stringResource(Res.string.friends_about), tint = Color.White) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = PageBackground),
            )
        },
    ) { padding ->
        val inside = Modifier.fillMaxSize().padding(padding)
        when {
            friend != null -> Chat(friend, player, onSearch, onLink, inside)
            // Gone from another device while it was open.
            chat != null && ui.on && ui.friends.isNotEmpty() -> LaunchedEffect(Unit) { onBack() }
            chat != null -> Box(inside)
            else -> FriendsList(ui, player, spotify, onChat, inside)
        }
    }
    if (about && friend != null) AboutFriend(friend, player, onSearch) { about = false }
}

@Composable
private fun FriendsList(ui: Friends.Ui, player: PlayerController, spotify: SpotifyRepository?, onChat: (String) -> Unit, modifier: Modifier) {
    val platform = LocalAppPlatform.current
    var link by rememberSaveable { mutableStateOf("") }
    val people = ui.friends.filter { it.standing != Standing.BLOCKED }
    val scan = rememberCodeReader(stringResource(Res.string.friends_scan)) { Friends.paste(it) }
    LazyColumn(modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 120.dp)) {
        if (!ui.on) {
            item { SettingsCard { FriendsSwitch() } }
            if (spotify != null) item(key = "followed") { FollowedOnSpotify(player, spotify) }
            return@LazyColumn
        }
        if (ui.open == 0) item { Text(stringResource(Res.string.friends_connecting), color = Color(0xFFFFB74D), fontSize = 13.sp) }
        items(people.filter { it.standing == Standing.ASKING }, { "asks" + it.id }) { friend ->
            SettingsCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Face(friend)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text(friend.shown, color = Color.White, fontWeight = FontWeight.Bold)
                        Text(stringResource(Res.string.friends_asks_you), color = Quiet, fontSize = 13.sp)
                    }
                }
                Row {
                    TextButton({ Friends.ask { Friends.answer(friend.id, true) } }) { Text(stringResource(Res.string.friends_accept), color = AccentColor) }
                    TextButton({ Friends.ask { Friends.answer(friend.id, false) } }) { Text(stringResource(Res.string.friends_refuse), color = Color.White) }
                    TextButton({ Friends.ask { Friends.remove(friend.id, block = true) } }) { Text(stringResource(Res.string.friends_block), color = Color(0xFFE57373)) }
                }
            }
        }
        items(people.filter { it.standing != Standing.ASKING }, { it.id }) { FriendRow(it) { onChat(it.id) } }
        if (people.isEmpty()) item { Text(stringResource(Res.string.friends_none), color = Color.White, modifier = Modifier.padding(vertical = 8.dp)) }
        if (spotify != null) item(key = "followed") { FollowedOnSpotify(player, spotify) }
        item(key = "me") { MyCard(ui) }
        item(key = "add") {
            SettingsCard {
                Text(stringResource(Res.string.friends_paste), color = Color.White, fontWeight = FontWeight.Bold)
                OutlinedTextField(link, { link = it.take(2_000) }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("https://pablosoage.github.io/Rustify/friend/#…") })
                TextButton({
                    Friends.ask {
                        if (Friends.paste(link)) link = "" else platform.toast(Res.string.friends_not_link)
                    }
                }, enabled = link.isNotBlank()) { Text(stringResource(Res.string.friends_add), color = AccentColor) }
                TextButton(scan) { Text(stringResource(Res.string.friends_scan), color = AccentColor) }
            }
        }
        val blocked = ui.friends.filter { it.standing == Standing.BLOCKED }
        items(blocked, { it.id }) { friend ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.friends_blocked, friend.shown), color = Quiet, fontSize = 13.sp, modifier = Modifier.weight(1f))
                TextButton({ Friends.ask { Friends.remove(friend.id, block = false) } }) { Text(stringResource(Res.string.friends_unblock), color = AccentColor) }
            }
        }
        item(key = "more") { Identity(ui) }
    }
}

@Composable
private fun FriendRow(friend: Friend, onClick: () -> Unit) {
    val playing = SentThings.songOf(friend.now)
    val under = when {
        friend.standing == Standing.ASKED -> stringResource(Res.string.friends_waiting)
        friend.standing == Standing.GONE -> stringResource(Res.string.friends_gone)
        playing != null -> "♪ ${playing.name} · ${playing.artists.firstOrNull()?.name.orEmpty()}"
        else -> friend.last?.let { inOneLine(it) }.orEmpty()
    }
    Row(
        Modifier.fillMaxWidth().clip(rounded(14.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Face(friend)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(friend.shown, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (under.isNotEmpty()) Text(under, color = if (playing != null) AccentColor else Quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (friend.unread > 0) Badge(containerColor = AccentColor, contentColor = Color.Black) { Text("${friend.unread}") }
    }
}

@Composable
private fun inOneLine(m: ChatMessage): String = m.text.ifBlank {
    if (SentThings.jamOf(m.body) != null) stringResource(Res.string.friends_jam) else "♪ " + SentThings.songOf(m.body)?.name.orEmpty()
}.replace('\n', ' ')

/** What another needs to find me: to read with a camera, or to send. */
@Composable
private fun MyCard(ui: Friends.Ui) {
    val platform = LocalAppPlatform.current
    val link = ui.link ?: return
    var shown by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        Text(stringResource(Res.string.friends_mine), color = Color.White, fontWeight = FontWeight.Bold)
        Hint(stringResource(Res.string.friends_mine_desc))
        if (shown && link.drawn.isNotEmpty()) Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
            DrawnCode(link.drawn, stringResource(Res.string.friends_mine))
        }
        FlowRowOf {
            TextButton({ shown = !shown }) { Text(stringResource(if (shown) Res.string.friends_hide_code else Res.string.friends_show_code), color = AccentColor) }
            TextButton({ if (!platform.share(link.link)) platform.copyToClipboard("Rustify", link.link) }) { Text(stringResource(Res.string.jam_share), color = AccentColor) }
            TextButton({ platform.copyToClipboard("Rustify", link.link); platform.toast(Res.string.party_copied) }) { Text(stringResource(Res.string.friends_copy), color = AccentColor) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowOf(content: @Composable () -> Unit) = FlowRow { content() }

/** The name, the relays, and the key: what one is, and taking it elsewhere or leaving nothing of it. */
@Composable
private fun Identity(ui: Friends.Ui) {
    val platform = LocalAppPlatform.current
    var open by rememberSaveable { mutableStateOf(false) }
    var relays by remember(ui.relays) { mutableStateOf(ui.relays.joinToString("\n")) }
    var key by remember { mutableStateOf("") }
    var forgetting by remember { mutableStateOf(false) }
    TextButton({ open = !open }) { Text(stringResource(Res.string.friends_identity), color = AccentColor) }
    if (!open) return
    SettingsCard { FriendsSwitch() }
    SettingsCard {
        Text(stringResource(Res.string.friends_relays, ui.open, ui.relays.size), color = Color.White, fontWeight = FontWeight.Bold)
        Hint(stringResource(Res.string.friends_relays_desc))
        OutlinedTextField(relays, { relays = it.take(1_000) }, Modifier.fillMaxWidth())
        TextButton({ Friends.setRelays(relays) }) { Text(stringResource(Res.string.friends_save), color = AccentColor) }
    }
    SettingsCard {
        Text(stringResource(Res.string.friends_other_device), color = Color.White, fontWeight = FontWeight.Bold)
        Hint(stringResource(Res.string.friends_other_device_desc))
        TextButton({ platform.copyToClipboard("Rustify", Friends.key()); platform.toast(Res.string.party_copied) }) { Text(stringResource(Res.string.friends_copy_key), color = AccentColor) }
        OutlinedTextField(
            key, { key = it.trim().take(64) }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
            label = { Text(stringResource(Res.string.friends_paste_key)) },
        )
        TextButton({
            Friends.ask { if (Friends.useKey(key)) key = "" else platform.toast(Res.string.friends_not_key) }
        }, enabled = key.length == 64) { Text(stringResource(Res.string.friends_save), color = AccentColor) }
        TextButton({ forgetting = true }) { Text(stringResource(Res.string.friends_forget), color = Color(0xFFE57373)) }
    }
    if (forgetting) AlertDialog(
        onDismissRequest = { forgetting = false },
        title = { Text(stringResource(Res.string.friends_forget)) },
        text = { Text(stringResource(Res.string.friends_forget_desc)) },
        confirmButton = {
            TextButton({ forgetting = false; Friends.ask { Friends.forget() } }) { Text(stringResource(Res.string.friends_forget), color = Color(0xFFE57373)) }
        },
        dismissButton = { TextButton({ forgetting = false }) { Text(stringResource(Res.string.settings_close)) } },
    )
}

// ── What is said ────────────────────────────────────────────────────────────────────────────────

@Composable
private fun Chat(friend: Friend, player: PlayerController, onSearch: (String) -> Unit, onLink: (String) -> Unit, modifier: Modifier) {
    val platform = LocalAppPlatform.current
    val scope = rememberCoroutineScope()
    val said by Friends.chat.collectAsState()
    var words by rememberSaveable(friend.id) { mutableStateOf("") }
    var answering by remember(friend.id) { mutableStateOf<ChatMessage?>(null) }
    val list = rememberLazyListState()
    DisposableEffect(friend.id) {
        val opening = scope.launch { Friends.open(friend.id) }
        onDispose {
            opening.cancel()
            Friends.closed(friend.id)
        }
    }
    LaunchedEffect(said.lastOrNull()?.id) { if (said.isNotEmpty()) list.scrollToItem(0) }

    fun send() {
        val text = words.trim()
        if (text.isEmpty()) return
        val to = answering?.id.orEmpty()
        words = ""
        answering = null
        Friends.ask { Friends.say(friend.id, text, replyTo = to) }
    }

    Column(modifier.imePadding()) {
        SentThings.songOf(friend.now)?.let { song ->
            Row(Modifier.fillMaxWidth().background(tone(0x1C)).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(Res.string.friends_plays_now), color = AccentColor, fontSize = 12.sp)
                Box(Modifier.weight(1f)) { SongCard(song, player, onSearch) }
            }
        }
        val byId = remember(said) { said.associateBy { it.id } }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), list, reverseLayout = true, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {
            itemsIndexed(said.asReversed(), { _, m -> m.id }) { i, m ->
                val before = said.getOrNull(said.size - 2 - i)
                Column(Modifier.fillMaxWidth()) {
                    // An hour of silence is worth saying when it ended.
                    if ((before == null || m.at - before.at > 3_600) && currentTimeMillis() / 1000 - m.at > 60) {
                        Text(relativeTimeSpan(m.at * 1000), color = Quiet, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 8.dp))
                    }
                    Bubble(
                        m, byId[m.replyTo], player, onSearch, onLink,
                        onReply = { answering = m }.takeIf { friend.standing == Standing.FRIEND },
                        onReact = { Friends.ask { Friends.react(friend.id, m.id, it) } },
                    )
                }
            }
        }
        when (friend.standing) {
            Standing.FRIEND -> {
                answering?.let {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("› " + inOneLine(it), color = Quiet, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton({ answering = null }) { Icon(Icons.Default.Close, stringResource(Res.string.settings_close), tint = Quiet) }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val current by player.state.collectAsState()
                    current.currentTrack?.takeIf { !com.varuna.rustify.bridge.TrackRef.isStream(it.id) }?.let { song ->
                        IconButton({ Overlays.sendTo = null; Friends.ask { Friends.say(friend.id, body = SentThings.song(song)) } }) {
                            Icon(Icons.Default.MusicNote, stringResource(Res.string.friends_send_playing), tint = AccentColor)
                        }
                    }
                    OutlinedTextField(
                        words, { words = it.take(4_000) }, Modifier.weight(1f), maxLines = 5,
                        placeholder = { Text(stringResource(Res.string.friends_write)) }, shape = rounded(24.dp),
                    )
                    IconButton(::send, enabled = words.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(Res.string.friends_send_message), tint = AccentColor) }
                }
            }
            Standing.ASKED -> Text(stringResource(Res.string.friends_waiting), color = Quiet, modifier = Modifier.padding(16.dp))
            else -> Text(stringResource(Res.string.friends_gone), color = Quiet, modifier = Modifier.padding(16.dp))
        }
    }
}

@Composable
private fun Bubble(m: ChatMessage, answered: ChatMessage?, player: PlayerController, onSearch: (String) -> Unit, onLink: (String) -> Unit, onReply: (() -> Unit)?, onReact: (String) -> Unit) {
    val platform = LocalAppPlatform.current
    val services = LocalAppServices.current
    var open by remember(m.id) { mutableStateOf(false) }
    val song = remember(m.id) { SentThings.songOf(m.body) }
    val jam = remember(m.id) { SentThings.jamOf(m.body) }
    // Only what Rustify itself opens: any other address is just words.
    val link = remember(m.id) { if (m.text.contains("://") || m.text.contains("spotify:")) LinkTarget.parse(m.text) else null }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(0.82f).wrapContentWidth(if (m.mine) Alignment.End else Alignment.Start)
                .clip(rounded(16.dp)).background(if (m.mine) Color(0xFF24402E) else tone(0x24))
                .clickable { open = !open }.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            answered?.let { Text("› " + inOneLine(it), color = Quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            song?.let { SongCard(it, player, onSearch) }
            jam?.let { code ->
                TextButton({
                    Friends.ask { services.jam?.join(code)?.let { platform.toast(it, long = true) } }
                }) {
                    Icon(Icons.Default.Groups, null, tint = AccentColor)
                    Text("  " + stringResource(Res.string.friends_jam_join), color = AccentColor)
                }
            }
            if (m.text.isNotEmpty()) Text(m.text, color = Color.White, fontSize = 15.sp)
            link?.let { TextButton({ onLink(it.deepLinkToken) }) { Text(stringResource(Res.string.friends_open_link), color = AccentColor) } }
            if (m.waiting) Text(stringResource(Res.string.friends_not_sent), color = Color(0xFFFFB74D), fontSize = 11.sp)
        }
        val reactions = listOf(m.theirReaction, m.myReaction).filter { it.isNotEmpty() }
        if (reactions.isNotEmpty()) Text(reactions.joinToString(" "), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 8.dp))
        if (open) Row(verticalAlignment = Alignment.CenterVertically) {
            if (onReply != null) {
                REACTIONS.forEach { r ->
                    Text(r, fontSize = 20.sp, modifier = Modifier.clip(CircleShape).background(if (m.myReaction == r) tone(0x3A) else Color.Transparent)
                        .clickable { open = false; onReact(if (m.myReaction == r) "" else r) }.padding(6.dp))
                }
                IconButton({ open = false; onReply() }) { Icon(Icons.AutoMirrored.Filled.Reply, stringResource(Res.string.friends_reply), tint = Color.White, modifier = Modifier.size(20.dp)) }
            }
            if (m.text.isNotEmpty()) IconButton({ open = false; platform.copyToClipboard("Rustify", m.text) }) {
                Icon(Icons.Default.ContentCopy, stringResource(Res.string.friends_copy), tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** A song somebody told of: played where it has an id everybody knows it by, and searched for otherwise. */
@Composable
private fun SongCard(song: FullTrack, player: PlayerController, onSearch: (String) -> Unit) {
    val platform = LocalAppPlatform.current
    val known = !song.id.isNullOrEmpty()
    val artist = song.artists.firstOrNull()?.name.orEmpty()
    Row(
        Modifier.clip(rounded(10.dp)).clickable {
            if (known) player.loadPlaylist(listOf(song), 0) else onSearch("${song.name} $artist".trim())
        }.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(rounded(6.dp)).background(tone(0x33)), contentAlignment = Alignment.Center) {
            val cover = song.effectiveCoverUrl()
            if (cover != null) AsyncImage(cover, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Icon(if (known) Icons.Default.MusicNote else Icons.Default.Search, null, tint = Quiet)
        }
        Column(Modifier.weight(1f, fill = false).padding(horizontal = 10.dp)) {
            Text(song.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(artist, color = Quiet, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (known) IconButton({ player.enqueue(song); platform.toast(Res.string.added_to_queue) }) {
            Icon(Icons.AutoMirrored.Filled.PlaylistAdd, stringResource(Res.string.track_menu_add_queue), tint = Color.White)
        }
    }
}

// ── Who they are ────────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutFriend(friend: Friend, player: PlayerController, onSearch: (String) -> Unit, onDismiss: () -> Unit) {
    val platform = LocalAppPlatform.current
    var alias by remember(friend.id) { mutableStateOf(friend.alias) }
    var leaving by remember { mutableStateOf<Boolean?>(null) }
    val taste = (friend.top?.get("taste") as? JsonPrimitive)?.contentOrNull
    val blend by produceState<TasteBlend?>(null, taste) { value = taste?.let { runCatching { CoreRequests.tasteBlend(it) }.getOrNull() } }
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = solid(0x1E)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Face(friend)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(friend.name.ifBlank { friend.shown }, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    // To tell apart two who call themselves the same.
                    Text(friend.id.take(16).chunked(4).joinToString(" "), color = Quiet, fontSize = 12.sp)
                }
            }
            OutlinedTextField(
                alias, { alias = it.take(40) }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true, label = { Text(stringResource(Res.string.friends_alias)) },
                trailingIcon = {
                    if (alias != friend.alias) IconButton({ Friends.ask { Friends.rename(friend.id, alias) } }) { Icon(Icons.Default.Check, stringResource(Res.string.friends_save), tint = AccentColor) }
                },
            )
            if (friend.standing == Standing.FRIEND) {
                Text(stringResource(Res.string.friends_they_see), color = AccentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                SettingSwitchRow(stringResource(Res.string.friends_share_now), stringResource(Res.string.friends_share_now_desc), friend.sharesNow) {
                    Friends.ask { Friends.share(friend.id, friend.sharesTop, it) }
                }
                SettingSwitchRow(stringResource(Res.string.friends_share_top), stringResource(Res.string.friends_share_top_desc), friend.sharesTop) {
                    Friends.ask { Friends.share(friend.id, it, friend.sharesNow) }
                }
            }
            blend?.let { both ->
                val theirs = both.songs.filter { it.theirs }.take(20)
                Text(stringResource(Res.string.friends_their_top), color = AccentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
                Text(stringResource(Res.string.friends_alike, both.alike), color = Color.White, fontSize = 13.sp)
                if (both.artists.isNotEmpty()) Text(both.artists.take(6).joinToString(" · "), color = Quiet, fontSize = 13.sp)
                theirs.forEach { SongCard(TrackStubs.of(it.trackId, it.title, it.artist, it.durationMs), player, onSearch) }
            }
            Spacer(Modifier.height(12.dp))
            Row {
                if (friend.standing != Standing.GONE) TextButton({ leaving = false }) { Text(stringResource(Res.string.friends_remove), color = Color(0xFFE57373)) }
                else TextButton({ leaving = false }) { Text(stringResource(Res.string.friends_delete_chat), color = Color(0xFFE57373)) }
                TextButton({ leaving = true }) { Text(stringResource(Res.string.friends_block), color = Color(0xFFE57373)) }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    leaving?.let { block ->
        val what = stringResource(if (block) Res.string.friends_block else Res.string.friends_remove)
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text("$what: ${friend.shown}") },
            text = { Text(stringResource(Res.string.friends_remove_desc)) },
            confirmButton = {
                TextButton({ leaving = null; onDismiss(); Friends.ask { Friends.remove(friend.id, block) } }) { Text(what, color = Color(0xFFE57373)) }
            },
            dismissButton = { TextButton({ leaving = null }) { Text(stringResource(Res.string.settings_close)) } },
        )
    }
}
