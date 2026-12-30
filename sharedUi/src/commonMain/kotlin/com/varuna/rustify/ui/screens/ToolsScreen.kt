// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/ToolsScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.PageBackground
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsRun
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.Screen
import com.varuna.rustify.bridge.FullTrack
import com.varuna.rustify.bridge.TrackRef
import com.varuna.rustify.player.PlayerController
import com.varuna.rustify.ui.AppPlatform
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.LocalAppServices
import com.varuna.rustify.ui.ShellHost
import com.varuna.rustify.ui.appFileAt
import com.varuna.rustify.ui.child
import com.varuna.rustify.ui.fileUri
import com.varuna.rustify.ui.fullPath
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AppBackground
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** What not everybody looks for, each on a page of its own. */
enum class Tool(val title: StringResource, val what: StringResource, val icon: ImageVector) {
    DISCOVER(Res.string.discover, Res.string.discover_what, Icons.Default.SwipeUp),
    RADIO(Res.string.own_radio, Res.string.own_radio_what, Icons.Default.Radio),
    RULES(Res.string.rules, Res.string.rules_what, Icons.Default.Schedule),
    SUITCASE(Res.string.suitcase, Res.string.suitcase_what, Icons.Default.Luggage),
    CADENCE(Res.string.cadence, Res.string.cadence_what, Icons.AutoMirrored.Filled.DirectionsRun),
    NOISE(Res.string.noise, Res.string.noise_what, Icons.Default.Waves),
    HEARING(Res.string.hearing, Res.string.hearing_what, Icons.Default.Hearing),
    ABX(Res.string.abx, Res.string.abx_what, Icons.Default.Compare),
    HUM(Res.string.hum, Res.string.hum_what, Icons.Default.Mic),
    STUDY(Res.string.study, Res.string.study_what, Icons.Default.Translate),
    CONCERTS(Res.string.concerts, Res.string.concerts_what, Icons.Default.Event),
    TWINS(Res.string.twins, Res.string.twins_what, Icons.Default.ContentCopy),
    RECORDS(Res.string.records, Res.string.records_what, Icons.Default.Album),
    PAST(Res.string.past, Res.string.past_what, Icons.Default.History),
    PARTY(Res.string.party, Res.string.party_what, Icons.Default.Celebration),
    KIDS(Res.string.kids, Res.string.kids_what, Icons.Default.ChildCare),
}

@Composable
fun ToolsScreen(tool: Tool?, host: ShellHost, bottomPadding: Dp) {
    // Its pages are turned as the others are scrolled.
    if (tool == Tool.DISCOVER) return Column(Modifier.fillMaxSize().background(PageBackground)) {
        ToolBar(stringResource(tool.title), host.back)
        Box(Modifier.weight(1f)) { DiscoverTool(host, bottomPadding) }
    }
    ToolPage(stringResource(tool?.title ?: Res.string.tools), bottomPadding, host.back) {
        when (tool) {
            null -> SettingLinks {
                SettingLink(stringResource(Res.string.car), Icons.Default.DirectionsCar, stringResource(Res.string.car_what)) { Overlays.car = true }
                val packs = LocalAppPlatform.current.kind != AppPlatform.Kind.WEB
                val rules = LocalAppServices.current.hasRules()
                Tool.entries.filter { (it != Tool.RULES || rules) && (it != Tool.SUITCASE || packs) }.forEach { SettingLink(stringResource(it.title), it.icon, stringResource(it.what)) { host.navigate(Screen.Tools(it)) } }
            }
            Tool.DISCOVER -> Unit
            Tool.RADIO -> OwnRadioTool(host)
            Tool.RULES -> RulesTool(host)
            Tool.SUITCASE -> SuitcaseTool(host)
            Tool.CADENCE -> CadenceTool(host.player)
            Tool.TWINS -> TwinsTool(host.player)
            Tool.NOISE -> NoiseTool(host.player)
            Tool.HEARING -> HearingTool(host.player)
            Tool.ABX -> AbxTool(host.player)
            Tool.HUM -> HumTool(host)
            Tool.STUDY -> StudyTool(host.player)
            Tool.CONCERTS -> ConcertsTool(host)
            Tool.RECORDS -> RecordsTool(host)
            Tool.PAST -> PastTool()
            Tool.PARTY -> PartyTool()
            Tool.KIDS -> KidsTool(host)
        }
    }
}

@Composable
private fun ToolPage(title: String, bottomPadding: Dp, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(PageBackground)) {
        ToolBar(title, onBack)
        CompositionLocalProvider(LocalHintsWhole provides true) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 752.dp).fillMaxWidth()
                    .padding(horizontal = 16.dp).padding(bottom = bottomPadding + 16.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun ToolBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(Res.string.settings_back), tint = Color.White) }
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

/** Where the tools leave the sounds they make: they may be deleted at any time. */
internal fun toolsFolder(platform: AppPlatform): String = platform.cacheDir.child("tools").fullPath

/** A file of the app's as something to play. */
internal fun fileAsTrack(path: String): FullTrack = FullTrack(id = TrackRef.PREFIX_LOCAL + appFileAt(path).fileUri(), name = "")

/** Sounds [path] from its beginning; the music that was playing waits, and nothing is written down of it. */
internal suspend fun PlayerController.playFile(path: String, lengthMs: Long): Boolean = playClip(fileAsTrack(path), 0, lengthMs)
