// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/SettingsParts.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.solid
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.AnimatedVisibility
import com.varuna.rustify.ui.theme.tone
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import com.varuna.rustify.ui.theme.RustifySwitch
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.animation.animateContentSize
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.AccentColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.varuna.rustify.ui.resources.Res
import com.varuna.rustify.ui.resources.audio_lab_title
import com.varuna.rustify.ui.resources.home_metrics
import com.varuna.rustify.ui.resources.minigames
import com.varuna.rustify.ui.resources.tools
import com.varuna.rustify.ui.resources.tools_what
import com.varuna.rustify.ui.resources.settings_edit_matches
import org.jetbrains.compose.resources.stringResource

// The pieces every Settings section uses (rows, the category menu) and the two easter eggs, moved
// from the app's SettingsCommon.kt with the screen's frame (docs serie-4.x/27, phase E). The
// sections only Android has still use them from the app, in the same package.

// Clickable without the default indication (ripple/highlight), which looked poor over text and emoji.
@Composable
fun Modifier.noRippleClickable(onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    return this.clickable(interactionSource = interaction, indication = null, onClick = onClick)
}

/**
 * Level 1 egg: the crab vibrates and each tap fires an "ORA!" with an elastic bounce, while
 * ゴゴゴ symbols rise in the background. After 9 taps it chains into [JojoTimeStop] (level 2).
 * Texts arrive already localized (as resolved Strings) to respect the app's language.
 */
@Composable
fun JojoOraOra(title: String, msg: String, oraCount: Int, onOra: () -> Unit, onClose: () -> Unit) {
    val purple = Color(0xFF8E24AA)
    val gold = Color(0xFFFFD700)
    val infinite = rememberInfiniteTransition(label = "ora")
    // Very fast crab vibration.
    val shake by infinite.animateFloat(
        initialValue = -7f, targetValue = 7f,
        animationSpec = infiniteRepeatable(tween(80, easing = LinearEasing), RepeatMode.Reverse), label = "shake"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0.94f, targetValue = 1.07f,
        animationSpec = infiniteRepeatable(tween(130, easing = LinearEasing), RepeatMode.Reverse), label = "pulse"
    )
    // Elastic punch of the "ORA!" on each tap.
    val punch = remember { Animatable(1f) }
    LaunchedEffect(oraCount) {
        if (oraCount > 0) { punch.snapTo(1.7f); punch.animateTo(1f, spring(dampingRatio = 0.34f, stiffness = 440f)) }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color(0xF20A0A0A)), contentAlignment = Alignment.Center) {
            // ゴゴゴ symbols rising in the background.
            for (i in 0 until 6) {
                val rise by infinite.animateFloat(
                    initialValue = 0f, targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(2200, delayMillis = i * 170, easing = LinearEasing), RepeatMode.Restart),
                    label = "go$i"
                )
                Text(
                    "ゴ", color = purple.copy(alpha = (1f - rise).coerceIn(0f, 1f) * 0.35f),
                    fontSize = (16 + (i % 3) * 9).sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomStart).offset { IntOffset(x = (28 + i * 58).dp.roundToPx(), y = -(rise * 420).dp.roundToPx()) }
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                Text(title, color = gold, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                Text(
                    "🦀", fontSize = 92.sp,
                    modifier = Modifier
                        .graphicsLayer { rotationZ = shake; scaleX = pulse; scaleY = pulse }
                        .noRippleClickable { onOra() }
                )
                Spacer(Modifier.height(18.dp))
                if (oraCount > 0) {
                    Text(
                        "ORA!", color = purple, fontSize = 46.sp, fontWeight = FontWeight.Black,
                        modifier = Modifier.graphicsLayer { scaleX = punch.value; scaleY = punch.value; rotationZ = shake * 0.6f }
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(("ORA ".repeat(oraCount)).trim(), color = gold.copy(alpha = 0.8f), fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 3)
                }
                Spacer(Modifier.height(20.dp))
                Text(msg, color = Color.White, fontSize = 13.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(22.dp))
                TextButton(onClick = onClose) { Text("😎", color = AccentColor, fontSize = 22.sp) }
            }
        }
    }
}

/**
 * Nested egg (level 2): a full-screen "time stop" effect. Rotating golden rays, a double
 * "time stopped" flash, the 「ザ・ワールド」 title entering with an elastic bounce, and rising ゴ
 * symbols. "To Be Continued ➜" opens standle.net; やれやれだぜ closes it.
 * Built entirely with Compose animations, with no new resources or dependencies.
 */
@Composable
fun JojoTimeStop(message: String, onContinue: () -> Unit, onDismiss: () -> Unit) {
    val gold = Color(0xFFFFD700)
    val infinite = rememberInfiniteTransition(label = "jojo")
    val rayAngle by infinite.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing), RepeatMode.Restart),
        label = "rays"
    )
    // Title: appears with an elastic bounce. Flash: a double white "time stopped" flash.
    val titleScale = remember { Animatable(0f) }
    val flash = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        flash.animateTo(1f, tween(80)); flash.animateTo(0f, tween(200))
        flash.animateTo(0.75f, tween(70)); flash.animateTo(0f, tween(280))
        titleScale.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 300f))
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF060606))) {
            val w = maxWidth
            val h = maxHeight

            // Rotating radial golden rays (aura effect).
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val r = kotlin.math.hypot(size.width, size.height)
                val rays = 24
                val step = 360.0 / rays
                for (i in 0 until rays) {
                    if (i % 2 != 0) continue
                    val a0 = (rayAngle + i * step) * kotlin.math.PI / 180.0
                    val a1 = (rayAngle + i * step + step) * kotlin.math.PI / 180.0
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(cx, cy)
                        lineTo(cx + r * kotlin.math.cos(a0).toFloat(), cy + r * kotlin.math.sin(a0).toFloat())
                        lineTo(cx + r * kotlin.math.cos(a1).toFloat(), cy + r * kotlin.math.sin(a1).toFloat())
                        close()
                    }
                    drawPath(path, color = gold.copy(alpha = 0.07f))
                }
            }

            // ゴ symbols rising and fading out, staggered.
            val goCount = 8
            for (i in 0 until goCount) {
                val rise by infinite.animateFloat(
                    initialValue = 0f, targetValue = 1f,
                    animationSpec = infiniteRepeatable(tween(2400, delayMillis = i * 150, easing = LinearEasing), RepeatMode.Restart),
                    label = "go$i"
                )
                Text(
                    "ゴ",
                    color = gold.copy(alpha = (1f - rise).coerceIn(0f, 1f) * 0.55f),
                    fontSize = (18 + (i % 3) * 10).sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .offset { IntOffset(x = (w * ((i + 0.5f) / goCount)).roundToPx(), y = (-(h * 0.12f) - h * 0.72f * rise).roundToPx()) }
                )
            }

            // Central content.
            Column(
                Modifier.align(Alignment.Center).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    "「ザ・ワールド」",
                    color = gold, fontSize = 34.sp, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer {
                        scaleX = titleScale.value; scaleY = titleScale.value
                        rotationZ = (1f - titleScale.value) * -12f
                    }
                )
                Spacer(Modifier.height(6.dp))
                Text("ゴ ゴ ゴ ゴ", color = gold, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))
                Text(message, color = Color.White, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(28.dp))
                TextButton(onClick = onContinue) {
                    Text("To Be Continued  ➜", color = gold, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                TextButton(onClick = onDismiss) { Text("やれやれだぜ", color = Color.Gray) }
            }

            // Flash overlay (time stopped).
            if (flash.value > 0.001f) {
                Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.value)))
            }
        }
    }
}

@Composable
fun backendFieldColors() = TextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedContainerColor = AppBackground, unfocusedContainerColor = AppBackground,
    focusedLabelColor = AccentColor, focusedIndicatorColor = AccentColor
)

/** The name of the setting searched for, which shows itself when its category opens. */
val LocalSettingsTarget = staticCompositionLocalOf<String?> { null }

/** Scrolls to what carries [name] and lights it for a moment, when that is what was searched for. */
@Composable
internal fun Modifier.settingsTarget(name: String): Modifier {
    val target = LocalSettingsTarget.current
    if (target != name) return this
    val view = remember { BringIntoViewRequester() }
    val light = remember { Animatable(0f) }
    LaunchedEffect(target) {
        // Once the category has slid in and its sections have their size.
        delay(350.milliseconds)
        view.bringIntoView(Rect(0f, -200f, 1f, 700f))
        light.animateTo(0.35f, tween(250))
        light.animateTo(0f, tween(1100))
    }
    return bringIntoViewRequester(view).background(AccentColor.copy(alpha = light.value), rounded(8.dp))
}

/** What the cards under it are about. */
@Composable
fun SettingsTitle(text: String) {
    Text(
        text, color = AccentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, top = 22.dp).settingsTarget(text),
    )
}

/** A group of settings. The space over it is its own, so any two of them stand apart the same. */
@Composable
fun SettingsCard(
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.padding(top = 8.dp).fillMaxWidth().clip(rounded(18.dp)).background(tone(0x1C)).padding(16.dp),
        verticalArrangement, horizontalAlignment, content,
    )
}

/** A [SettingsCard] shut under its [title] until it is wanted, or searched for; [open] at once when it is in use. */
@Composable
fun SettingsFold(title: String, open: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val target = LocalSettingsTarget.current
    var shown by rememberSaveable(title) { mutableStateOf(open || target == title) }
    val turn by animateFloatAsState(if (shown) 180f else 0f)
    Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(rounded(18.dp)).background(tone(0x1C))) {
        Row(
            Modifier.fillMaxWidth().clickable { shown = !shown }.padding(16.dp).settingsTarget(title),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingName(title, Modifier.weight(1f))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = Color.Gray, modifier = Modifier.rotate(turn))
        }
        AnimatedVisibility(shown) { Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), content = content) }
    }
}

/** A setting's name, where what sets it is not a [SettingSwitchRow]. */
@Composable
fun SettingName(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 15.sp, modifier = modifier.settingsTarget(text))
}

/** Where there is room to read them, [Hint]s are whole. */
val LocalHintsWhole = staticCompositionLocalOf { false }

/** What a setting does, in two lines; the rest of a longer one opens with a tap. */
@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    val whole = LocalHintsWhole.current
    var open by remember(text, whole) { mutableStateOf(whole) }
    var longer by remember(text) { mutableStateOf(false) }
    Text(
        text, color = Color(0xFF9A9A9A), fontSize = 12.sp, lineHeight = 17.sp,
        maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!open) longer = it.hasVisualOverflow },
        modifier = modifier.animateContentSize().then(if (longer) Modifier.noRippleClickable { open = !open } else Modifier),
    )
}

/** One of a few [options] (value to name), shown as the one chosen and opened with a tap. */
@Composable
fun <T> SettingChoice(title: String, options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { open = true }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        SettingName(title, Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(options.firstOrNull { it.first == chosen }?.second.orEmpty(), color = AccentColor, fontSize = 14.sp)
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = Color.Gray)
            }
            DropdownMenu(open, { open = false }, containerColor = solid(0x28), shape = rounded(16.dp)) {
                options.forEach { (value, name) ->
                    DropdownMenuItem(
                        text = { Text(name, color = if (value == chosen) AccentColor else Color.White) },
                        trailingIcon = { if (value == chosen) Icon(Icons.Default.Check, contentDescription = null, tint = AccentColor) },
                        onClick = { open = false; onChoose(value) },
                    )
                }
            }
        }
    }
}

/** A row that opens something else. */
@Composable
fun SettingLink(title: String, icon: ImageVector? = null, detail: String = "", onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(rounded(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.size(38.dp).clip(rounded(12.dp)).background(AccentColor.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = AccentColor, modifier = Modifier.size(21.dp))
            }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (detail.isNotEmpty()) Text(detail, color = Color(0xFF9A9A9A), fontSize = 12.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Color(0xFF6A6A6A))
    }
}

/** Rows that open something else, together. */
@Composable
fun SettingLinks(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(rounded(18.dp)).background(tone(0x1C)).padding(4.dp), content = content)
}

// "Advanced" category: access to metrics, the match editor, the audio lab and the on-device chat.
@Composable
fun AdvancedLinks(
    onMetrics: () -> Unit,
    onMinigames: () -> Unit,
    onMatchEditor: () -> Unit,
    onNanoChat: () -> Unit = {},
    onAudioLab: () -> Unit = {},
    onTools: () -> Unit = {},
) {
    val services = com.varuna.rustify.ui.LocalAppServices.current
    SettingLinks {
        SettingLink(stringResource(Res.string.home_metrics), Icons.Default.BarChart, onClick = onMetrics)
        SettingLink(stringResource(Res.string.tools), Icons.Default.Construction, stringResource(Res.string.tools_what), onClick = onTools)
        SettingLink(stringResource(Res.string.minigames), Icons.Default.SportsEsports, onClick = onMinigames)
        SettingLink(stringResource(Res.string.settings_edit_matches), Icons.Default.Edit, onClick = onMatchEditor)
        if (services.audioLab != null && services.can(com.varuna.rustify.ui.AppServices.Feature.AUDIO_LAB)) {
            SettingLink(stringResource(Res.string.audio_lab_title), Icons.Default.GraphicEq, onClick = onAudioLab)
        }
        // Named by the model it talks to: Gemini Nano on the phone, the DJ's model on the desktop.
        services.chatModel()?.let { SettingLink(stringResource(it.title), Icons.Default.AutoAwesome, onClick = onNanoChat) }
    }
}

/** A switch with its name and what it does; the whole row turns it. */
@Composable
fun SettingSwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            SettingName(title)
            if (desc.isNotBlank()) Hint(desc)
        }
        Switch(checked = checked, onCheckedChange = null, colors = RustifySwitch.colors())
    }
}
