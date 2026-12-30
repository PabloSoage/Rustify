package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.solid
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.Feeds
import com.varuna.rustify.bridge.Pins
import com.varuna.rustify.bridge.isPage
import com.varuna.rustify.player.Rules
import com.varuna.rustify.player.Something
import com.varuna.rustify.platform.currentTimeMillis
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.TagWriter
import com.varuna.rustify.ui.formatDateTime
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.weekdayName
import com.varuna.rustify.util.LinkTarget
import com.varuna.rustify.util.canonicalUrl
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Music that starts by itself: at an hour, on getting into the car, or on a tag being touched. */
@Composable
internal fun RulesTool(host: ShellHost) {
    val prefs = LocalAppPlatform.current.prefs()
    val services = LocalAppServices.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Rules.Rule?>(null) }
    LaunchedEffect(Unit) {
        Rules.load(prefs)
        Pins.load(prefs)
        runCatching { Feeds.load() }
    }
    fun set(rules: List<Rules.Rule>) { scope.launch { runCatching { Rules.set(prefs, services, rules) } } }
    Hint(stringResource(Res.string.rules_hint))
    Spacer(Modifier.height(12.dp))
    val edited = editing
    if (edited != null) RuleEditor(host, edited, onDelete = { editing = null; set(Rules.list.filter { it.id != edited.id }) }, onCancel = { editing = null }) { rule ->
        editing = null
        set(if (Rules.list.any { it.id == rule.id }) Rules.list.map { if (it.id == rule.id) rule else it } else Rules.list + rule)
    } else {
        Rules.list.forEach { rule ->
            SettingsCard {
                SettingSwitchRow(titleOf(rule), nameOf(rule.what) + (rule.next?.let { " · " + formatDateTime(it) } ?: ""), rule.on) { on ->
                    set(Rules.list.map { if (it.id == rule.id) it.copy(on = on) else it })
                }
                TextButton({ editing = rule }) { Text(stringResource(Res.string.rule_change)) }
            }
        }
        Button({ editing = Rules.Rule(id = currentTimeMillis().toString()) }, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) {
            Icon(Icons.Default.Add, null)
            Text(stringResource(Res.string.rule_new), Modifier.padding(start = 8.dp))
        }
        services.rememberTagWriter()?.let { TagSection(host, it) }
    }
}

@Composable
private fun titleOf(rule: Rules.Rule): String {
    if (rule.device != null) return stringResource(Res.string.rule_when_device, rule.device)
    val days = (0..6).filter { rule.days and (1 shl it) != 0 }.map { weekdayName(it).take(3) }
    return listOf(clock(rule.at), days.joinToString(" ")).filter { it.isNotEmpty() }.joinToString(" · ")
}

private fun clock(minutes: Int) = "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}"

@Composable
private fun nameOf(what: Something): String = when {
    what.pause -> stringResource(Res.string.rule_stop)
    what.link == null && what.station == null -> stringResource(Res.string.alarm_last)
    else -> what.name
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RuleEditor(host: ShellHost, first: Rules.Rule, onDelete: () -> Unit, onCancel: () -> Unit, onDone: (Rules.Rule) -> Unit) {
    val scope = rememberCoroutineScope()
    val asking = LocalAppServices.current.rememberRuleDevices()
    var rule by remember { mutableStateOf(first) }
    var byDevice by remember { mutableStateOf(first.device != null) }
    var devices by remember { mutableStateOf<List<String>?>(null) }
    var picking by remember { mutableStateOf(false) }
    fun look() { if (asking != null) scope.launch { devices = asking() } }
    LaunchedEffect(Unit) { if (byDevice) look() }
    SettingsCard {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!byDevice, { byDevice = false; rule = rule.copy(device = null) }, { Text(stringResource(Res.string.rule_hour)) })
            if (asking != null) FilterChip(byDevice, { byDevice = true; look() }, { Text(stringResource(Res.string.rule_device)) })
        }
        if (byDevice) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (devices.orEmpty() + listOfNotNull(rule.device)).distinct().forEach { name ->
                    FilterChip(rule.device == name, { rule = rule.copy(device = name, done = 0) }, { Text(name, maxLines = 1) })
                }
            }
            Hint(stringResource(if (devices?.isEmpty() == true) Res.string.rule_no_devices else Res.string.rule_device_hint))
        } else {
            TextButton({ picking = true }) { Text(clock(rule.at), fontSize = 20.sp) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(7) { day ->
                    val bit = 1 shl day
                    FilterChip(rule.days and bit != 0, { rule = rule.copy(days = rule.days xor bit) }, { Text(weekdayName(day).take(3)) })
                }
            }
        }
        SettingName(stringResource(Res.string.rule_plays), Modifier.padding(top = 8.dp))
        SomethingChooser(host, rule.what, forTag = false) { rule = rule.copy(what = it) }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ onDone(rule.copy(on = true)) }, enabled = !byDevice || rule.device != null, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) { Text(stringResource(Res.string.ok)) }
            TextButton(onCancel) { Text(stringResource(Res.string.cancel)) }
            if (Rules.list.any { it.id == first.id }) TextButton(onDelete) { Text(stringResource(Res.string.own_radio_remove)) }
        }
    }
    if (picking) {
        val picker = rememberTimePickerState(rule.at / 60, rule.at % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = false }, containerColor = solid(0x1E),
            text = { TimeInput(picker) },
            confirmButton = { TextButton({ picking = false; rule = rule.copy(at = picker.hour * 60 + picker.minute) }) { Text(stringResource(Res.string.ok)) } },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}

/** Something of one's own, found by its name, or anything by its link. */
@Composable
private fun SomethingChooser(host: ShellHost, chosen: Something, forTag: Boolean, onChoose: (Something) -> Unit) {
    var words by remember { mutableStateOf("") }
    val pins = Pins.list
    val lists = host.spotifyRepo?.savedPlaylists.orEmpty()
    val albums = host.spotifyRepo?.savedAlbums.orEmpty()
    val all = remember(pins, lists.size, albums.size) {
        (pins.filter { it.isPage }.map { pin ->
            val target = when (pin.kind) {
                "album" -> if (pin.youtubeMusic) LinkTarget.YtmAlbum(pin.id) else LinkTarget.SpotifyAlbum(pin.id)
                "artist" -> if (pin.youtubeMusic) LinkTarget.YtmArtist(pin.id) else LinkTarget.SpotifyArtist(pin.id)
                else -> if (pin.youtubeMusic) LinkTarget.YtmPlaylist(pin.id) else LinkTarget.SpotifyPlaylist(pin.id)
            }
            Something(target.canonicalUrl, name = pin.name)
        } + lists.map { Something(LinkTarget.SpotifyPlaylist(it.id).canonicalUrl, name = it.name) } +
            albums.map { Something(LinkTarget.SpotifyAlbum(it.id).canonicalUrl, name = it.name) }).distinctBy { it.link }
    }
    if (!forTag) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(chosen == Something(), { onChoose(Something()) }, { Text(stringResource(Res.string.alarm_last)) })
        FilterChip(chosen.pause, { onChoose(Something(pause = true)) }, { Text(stringResource(Res.string.rule_stop)) })
        // The one chosen stays on offer after it is no longer followed.
        (Feeds.stations + listOfNotNull(chosen.station)).distinctBy { it.id }.forEach { station ->
            FilterChip(chosen.station?.id == station.id, { onChoose(Something(station = station, name = station.title)) }, { Text(station.title, maxLines = 1) })
        }
    }
    OutlinedTextField(words, { words = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(stringResource(Res.string.rule_find)) })
    val pasted = remember(words) { if ("://" in words) LinkTarget.parse(words)?.canonicalUrl else null }
    val found = rememberFound("rules", all, words, { it.link }) { listOf(it.name) }.take(8)
    val shown = if (pasted != null) listOf(Something(pasted, name = pasted.substringAfter("://"))) else found
    (listOf(chosen).filter { it.link != null } + shown).distinctBy { it.link }.forEach { one ->
        TextButton({ onChoose(one) }, Modifier.fillMaxWidth()) {
            Text(one.name, Modifier.weight(1f), color = if (one.link == chosen.link) AccentColor else Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (one.link == chosen.link) Icon(Icons.Default.Check, null, tint = AccentColor)
        }
    }
}

@Composable
private fun TagSection(host: ShellHost, tags: TagWriter) {
    var chosen by remember { mutableStateOf(Something()) }
    var writing by remember { mutableStateOf(false) }
    SettingsTitle(stringResource(Res.string.tags))
    SettingsCard {
        Hint(stringResource(Res.string.tags_hint))
        SomethingChooser(host, chosen, forTag = true) { chosen = it }
        Button({ writing = true }, enabled = chosen.link != null, colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black)) { Text(stringResource(Res.string.tag_write)) }
    }
    val link = chosen.link
    if (writing && link != null) TagDialog(tags, link, chosen.name) { writing = false }
}

/** Waits for the tag [link] goes in; [name] is what it will play. */
@Composable
internal fun TagDialog(tags: TagWriter, link: String, name: String, onDismiss: () -> Unit) {
    var turn by remember { mutableIntStateOf(0) }
    var outcome by remember { mutableStateOf<TagWriter.Outcome?>(null) }
    LaunchedEffect(turn) {
        outcome = null
        outcome = TagWriter.saying(link)?.let { tags.write(it) } ?: TagWriter.Outcome.FAILED
    }
    val said = when (outcome) {
        null -> Res.string.tag_wait
        TagWriter.Outcome.WRITTEN -> Res.string.tag_written
        TagWriter.Outcome.TOO_SMALL -> Res.string.tag_small
        TagWriter.Outcome.READ_ONLY -> Res.string.tag_locked
        TagWriter.Outcome.OFF -> Res.string.tag_off
        TagWriter.Outcome.FAILED -> Res.string.tag_failed
    }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = solid(0x1E),
        title = { Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text(stringResource(said)) },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(if (outcome == null) Res.string.cancel else Res.string.ok)) } },
        dismissButton = { if (outcome != null && outcome != TagWriter.Outcome.WRITTEN) TextButton({ turn++ }) { Text(stringResource(Res.string.tag_again)) } },
    )
}
