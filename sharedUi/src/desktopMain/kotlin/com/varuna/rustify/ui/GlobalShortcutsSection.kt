package com.varuna.rustify.ui

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.engine.GlobalShortcuts
import com.varuna.rustify.engine.GlobalShortcuts.Action
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.SettingSwitchRow
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/** Keys that work with the window hidden: whether, which, and those another program has already. */
@Composable
internal fun GlobalShortcutsSettings() {
    val prefs = LocalAppPlatform.current.prefs()
    val scope = rememberCoroutineScope()
    val state by GlobalShortcuts.state.collectAsState()
    var on by remember { mutableStateOf(prefs.getBoolean(GlobalShortcuts.ENABLED, false)) }
    var listening by remember { mutableStateOf<Action?>(null) }
    var changed by remember { mutableStateOf(0) }
    SettingSwitchRow(
        title = stringResource(Res.string.global_shortcuts),
        desc = stringResource(Res.string.global_shortcuts_desc),
        checked = on,
        onChange = {
            on = it
            prefs.putBoolean(GlobalShortcuts.ENABLED, it)
            scope.launch { GlobalShortcuts.apply(prefs) }
        },
    )
    if (!on) return
    state.error?.let { Text(stringResource(Res.string.global_shortcuts_failed, it), color = Color(0xFFFF8A80), fontSize = 12.sp) }
    if (state.bySystem) {
        Text(stringResource(Res.string.global_shortcuts_system), color = Color.Gray, fontSize = 12.sp)
        return
    }
    val names = mapOf(
        Action.PLAY to stringResource(Res.string.global_shortcut_play),
        Action.NEXT to stringResource(Res.string.widget_next),
        Action.PREVIOUS to stringResource(Res.string.widget_previous),
        Action.LOUDER to stringResource(Res.string.global_shortcut_louder),
        Action.QUIETER to stringResource(Res.string.global_shortcut_quieter),
        Action.LIKE to stringResource(Res.string.global_shortcut_like),
        Action.SHOW to stringResource(Res.string.tray_show),
    )
    for (action in Action.entries) {
        val keys = remember(changed, action) { GlobalShortcuts.keysOf(prefs, action) }
        fun done(new: String?) {
            listening = null
            if (new != null) {
                // The same keys cannot do two things: they go to the last one that asked.
                if (new.isNotEmpty()) Action.entries.filter { it != action && GlobalShortcuts.keysOf(prefs, it) == new }.forEach { GlobalShortcuts.setKeys(prefs, it, "") }
                GlobalShortcuts.setKeys(prefs, action, new)
                changed++
            }
            scope.launch { GlobalShortcuts.apply(prefs) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(names.getValue(action), color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f))
            if (action.wire in state.refused && listening == null) {
                Text(stringResource(Res.string.global_shortcut_taken), color = Color(0xFFFF8A80), fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp))
            }
            val hears = listening == action
            val focus = remember { FocusRequester() }
            // It is told of not having the focus before it gets it.
            var focused by remember { mutableStateOf(false) }
            Text(
                text = when {
                    hears -> stringResource(Res.string.global_shortcut_press)
                    keys.isEmpty() -> "—"
                    else -> ShortcutKeys.shown(keys)
                },
                color = if (hears) AccentColor else Color.White,
                fontSize = 13.sp,
                modifier = Modifier.clip(rounded(8.dp)).background(tone(0x2E))
                    .focusRequester(focus)
                    .onFocusChanged {
                        val lost = focused && !it.isFocused
                        focused = it.isFocused
                        if (lost && listening == action) done(null)
                    }
                    .onPreviewKeyEvent { event ->
                        if (listening != action) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            if (event.key == Key.Escape) done(null) else ShortcutKeys.of(event)?.let { done(it) }
                        }
                        true
                    }
                    .clickable {
                        listening = action
                        scope.launch { GlobalShortcuts.rest() }
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
            LaunchedEffect(hears) { if (hears) focus.requestFocus() }
            TextButton(onClick = { done("") }, enabled = keys.isNotEmpty()) { Text(stringResource(Res.string.global_shortcut_none)) }
        }
    }
    TextButton(onClick = {
        Action.entries.forEach { GlobalShortcuts.setKeys(prefs, it, it.usual) }
        changed++
        scope.launch { GlobalShortcuts.apply(prefs) }
    }) { Text(stringResource(Res.string.global_shortcut_usual), color = AccentColor) }
}

/** Keys as the core reads them, `Control+Alt+ArrowRight`, from a press and for a person. */
internal object ShortcutKeys {
    private val NAMED = mapOf(
        Key.Spacebar to "Space", Key.DirectionRight to "ArrowRight", Key.DirectionLeft to "ArrowLeft", Key.DirectionUp to "ArrowUp",
        Key.DirectionDown to "ArrowDown", Key.PageUp to "PageUp", Key.PageDown to "PageDown", Key.MoveHome to "Home", Key.MoveEnd to "End",
        Key.Insert to "Insert", Key.Delete to "Delete", Key.Comma to "Comma", Key.Period to "Period", Key.Minus to "Minus", Key.Equals to "Equal",
        Key.Enter to "Enter",
    )

    fun of(event: KeyEvent): String? = of(event.key, event.isCtrlPressed, event.isAltPressed, event.isShiftPressed, event.isMetaPressed)

    /** Null while there is no key yet but Ctrl and the like, or when it would take a plain key from every other program. */
    fun of(key: Key, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean): String? {
        val code = key.nativeKeyCode
        val function = code in java.awt.event.KeyEvent.VK_F1..java.awt.event.KeyEvent.VK_F12 || code in java.awt.event.KeyEvent.VK_F13..java.awt.event.KeyEvent.VK_F24
        val name = NAMED[key] ?: when {
            code in 'A'.code..'Z'.code -> "Key" + code.toChar()
            code in '0'.code..'9'.code -> "Digit" + code.toChar()
            function -> java.awt.event.KeyEvent.getKeyText(code).filter { it.isLetterOrDigit() }.let { "F" + it.dropWhile { c -> !c.isDigit() } }
            else -> return null
        }
        if (!ctrl && !alt && !meta && !function) return null
        return listOfNotNull("Control".takeIf { ctrl }, "Alt".takeIf { alt }, "Shift".takeIf { shift }, "Super".takeIf { meta }, name).joinToString("+")
    }

    private val mac = System.getProperty("os.name").orEmpty().startsWith("Mac")

    fun shown(keys: String): String = keys.split("+").joinToString(if (mac) "" else " + ") { part ->
        when (part) {
            "Control" -> if (mac) "⌃" else "Ctrl"
            "Alt" -> if (mac) "⌥" else "Alt"
            "Shift" -> if (mac) "⇧" else "Shift"
            "Super" -> if (mac) "⌘" else "Win"
            "ArrowRight" -> "→"
            "ArrowLeft" -> "←"
            "ArrowUp" -> "↑"
            "ArrowDown" -> "↓"
            "Space" -> java.awt.event.KeyEvent.getKeyText(java.awt.event.KeyEvent.VK_SPACE)
            "Comma" -> ","
            "Period" -> "."
            "Minus" -> "-"
            "Equal" -> "="
            else -> part.removePrefix("Key").removePrefix("Digit")
        }
    }
}
