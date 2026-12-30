package com.varuna.rustify.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.KeptBySelf
import com.varuna.rustify.bridge.ListEdited
import com.varuna.rustify.player.SaidList
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.SettingSwitchRow
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.weekdayName
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Where one says how the list is to be, what was understood of it, and the way back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SaidListPanel(list: SaidList, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var answer by remember(list) { mutableStateOf<ListEdited?>(null) }
    val made = list.now.songs.isNotEmpty()
    fun say(what: String = text) {
        if (what.isBlank() || busy) return
        focus.clearFocus()
        busy = true
        scope.launch {
            try {
                answer = list.say(what)
                text = if (answer?.did?.isNotEmpty() == true) "" else what
            } finally {
                busy = false
            }
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(stringResource(if (made) Res.string.said_change_hint else Res.string.sounds_ask_hint), color = Color.Gray) },
            trailingIcon = {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = AccentColor)
                else IconButton({ say() }) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(Res.string.sounds_ask), tint = AccentColor) }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { say() }),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val examples = if (made) listOf(Res.string.said_example_slow, Res.string.said_example_more, Res.string.said_example_happier)
            else listOf(Res.string.sounds_example_night, Res.string.sounds_example_run, Res.string.sounds_example_party, Res.string.sounds_example_piano)
            for (one in examples) stringResource(one).let { SuggestionChip({ say(it) }, { Text(it) }) }
        }
        // What the version that is shown came from, or why the last thing said brought none.
        val last = answer?.takeIf { it.did.isEmpty() || it === list.now.last } ?: list.now.last
        if (last != null) {
            if (last.wish.understood.isNotEmpty()) Text(stringResource(Res.string.sounds_understood, last.wish.understood.joinToString(" · ")), color = AccentColor, fontSize = 13.sp)
            else if (last.did.isEmpty() && last.wish.unknown == null) Text(stringResource(Res.string.sounds_not_understood), color = Color.LightGray, fontSize = 14.sp)
            last.wish.unknown?.let { Text(stringResource(Res.string.sounds_unknown_artist, it), color = Color.LightGray, fontSize = 13.sp) }
            if (last.did.isEmpty() && !made && last.wish.understood.isNotEmpty()) Text(stringResource(Res.string.sounds_none), color = Color.LightGray, fontSize = 14.sp)
        }
        if (made || list.canUndo) Row(verticalAlignment = Alignment.CenterVertically) {
            val moved = last?.takeIf { it.did.isNotEmpty() }?.let { "  +${it.added}  −${it.removed}" }.orEmpty()
            Text(stringResource(Res.string.sounds_map_songs, list.now.songs.size) + moved, Modifier.weight(1f), color = Color.LightGray, fontSize = 13.sp)
            IconButton({ list.undo() }, enabled = list.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, stringResource(Res.string.undo)) }
            IconButton({ list.redo() }, enabled = list.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, stringResource(Res.string.redo)) }
        }
    }
}

/** Changing [songs] by saying what is wrong with them. Nothing is written until it is saved. */
@Composable
fun SaidListSheet(name: String, songs: List<FullTrack>, onReplace: (suspend (List<FullTrack>) -> Boolean)?, onSaveNew: (List<FullTrack>) -> Unit, onDismiss: () -> Unit) {
    val list = remember { SaidList(songs) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    ListSheet(name, onDismiss, scrolls = false) {
        SaidListPanel(list)
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.55f)) {
            itemsIndexed(list.now.songs) { i, track -> TrackRowItem(i + 1, track, fallbackCoverUrl = null, onClick = {}) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onReplace != null) Button(
                {
                    saving = true
                    scope.launch { if (onReplace(list.now.songs)) onDismiss(); saving = false }
                },
                enabled = list.canUndo && !saving && list.now.songs.isNotEmpty(),
            ) { Text(stringResource(Res.string.said_replace)) }
            OutlinedButton({ onSaveNew(list.now.songs) }, enabled = list.now.songs.isNotEmpty() && !saving) { Text(stringResource(Res.string.said_save_new)) }
        }
    }
}

/** When a playlist that was said is made again, and what becomes of what it had. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun KeptBySelfEditor(keep: KeptBySelf, onChange: (KeptBySelf) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    Text(stringResource(Res.string.said_keep_hint), color = Color.Gray, fontSize = 13.sp)
    TextButton({ picking = true }) { Text("${keep.at / 60}:${(keep.at % 60).toString().padStart(2, '0')}", fontSize = 20.sp) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(keep.days == 0, { onChange(keep.copy(days = 0)) }, { Text(stringResource(Res.string.said_every_day)) })
        repeat(7) { day -> (1 shl day).let { bit -> FilterChip(keep.days and bit != 0, { onChange(keep.copy(days = keep.days xor bit)) }, { Text(weekdayName(day).take(3)) }) } }
    }
    SettingSwitchRow(stringResource(Res.string.said_on_top), stringResource(Res.string.said_on_top_hint), keep.onTop) { onChange(keep.copy(onTop = it)) }
    if (picking) {
        val picker = rememberTimePickerState(keep.at / 60, keep.at % 60, is24Hour = true)
        AlertDialog(
            { picking = false }, text = { TimeInput(picker) },
            confirmButton = { TextButton({ picking = false; onChange(keep.copy(at = picker.hour * 60 + picker.minute)) }) { Text(stringResource(Res.string.ok)) } },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(Res.string.cancel)) } },
        )
    }
}
