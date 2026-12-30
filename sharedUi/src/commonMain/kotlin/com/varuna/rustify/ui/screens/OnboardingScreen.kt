// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/OnboardingScreen.kt
package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.rounded
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.AppBackground
import com.varuna.rustify.ui.theme.tone
import org.jetbrains.compose.resources.stringResource

/** Whether the first run was answered: once, with an account or without. */
object OnboardingState {
    const val KEY_COMPLETED = "onboarding_completed"

    /**
     * Show onboarding only on a fresh first run when it has not been completed/skipped yet AND
     * neither Spotify nor YouTube Music already has a saved session.
     */
    fun shouldShow(
        prefs: KeyValueStore,
        hasSpotifySession: Boolean,
        hasYtmSession: Boolean,
    ): Boolean {
        if (prefs.getBoolean(KEY_COMPLETED, false)) return false
        if (hasSpotifySession || hasYtmSession) {
            prefs.putBoolean(KEY_COMPLETED, true)
            return false
        }
        return true
    }

    fun markCompleted(prefs: KeyValueStore) {
        prefs.putBoolean(KEY_COMPLETED, true)
    }
}

/**
 * The first run: either service, both, or none. There is no login wall (4.0): the way on is always
 * there, and what works without an account is said before asking for one.
 */
@Composable
fun OnboardingScreen(
    spotifyConnected: Boolean,
    spotifyBusy: Boolean,
    spotifyError: String?,
    onConnectSpotify: () -> Unit,
    onConnectYtm: () -> Unit,
    onDone: () -> Unit,
) {
    val ytm = YtmAccountSession
    Box(Modifier.fillMaxSize().background(AppBackground).systemBarsPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(Res.string.onboarding_title), color = Color.White,
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            )
            Text(stringResource(Res.string.onboarding_subtitle), color = Color.LightGray, fontSize = 14.sp)
            Service(
                stringResource(Res.string.provider_spotify), stringResource(Res.string.onboarding_spotify_desc),
                connectedAs = if (spotifyConnected) stringResource(Res.string.onboarding_connected) else null,
                busy = spotifyBusy, problem = spotifyError, onConnect = onConnectSpotify,
            )
            Service(
                stringResource(Res.string.ytm_title), stringResource(Res.string.onboarding_ytm_desc),
                connectedAs = ytm.account?.let { a ->
                    listOf(a.name, a.handle).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { stringResource(Res.string.onboarding_connected) }
                },
                busy = ytm.busy, problem = ytmProblemText(), onConnect = onConnectYtm,
            )
            if (spotifyConnected || ytm.isConnected) {
                Button(onClick = onDone, colors = ButtonDefaults.buttonColors(containerColor = AccentColor), modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.onboarding_continue), color = Color.Black, fontWeight = FontWeight.Bold)
                }
            } else {
                TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.onboarding_skip), color = AccentColor)
                }
            }
        }
    }
}

/** A service and its account: what connecting brings, or whose it is once connected. */
@Composable
private fun Service(name: String, brings: String, connectedAs: String?, busy: Boolean, problem: String?, onConnect: () -> Unit) {
    Column(Modifier.fillMaxWidth().background(tone(0x1E), rounded(12.dp)).padding(20.dp)) {
        Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        Spacer(Modifier.height(6.dp))
        Text(brings, color = Color.LightGray, fontSize = 13.sp)
        if (!problem.isNullOrBlank()) Text(problem, color = Color(0xFFFFB74D), fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(14.dp))
        if (connectedAs != null) {
            Text(connectedAs, color = AccentColor, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        } else {
            Button(onClick = onConnect, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = AccentColor)) {
                Text(
                    stringResource(if (busy) Res.string.ytm_account_checking else Res.string.onboarding_start_login),
                    color = Color.Black, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
