// sharedUi/src/commonMain/kotlin/com/varuna/rustify/ui/screens/OnboardingScreen.kt
package com.varuna.rustify.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.varuna.rustify.bridge.FeedProvider
import com.varuna.rustify.bridge.YtmAccountSession
import com.varuna.rustify.platform.KeyValueStore
import com.varuna.rustify.ui.components.ProviderLogo
import com.varuna.rustify.ui.components.SpotifyBrandColor
import com.varuna.rustify.ui.components.YouTubeMusicBrandColor
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.theme.AppBackground
import org.jetbrains.compose.resources.stringResource

/** Persistence helper for first-run onboarding state (unit-tested independently of Compose). */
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
 * First-run setup presenting Spotify and YouTube Music as equal, independent providers side-by-side
 * (or stacked on narrow screens). Reuses the existing platform auth flows directly.
 */
@Composable
fun OnboardingScreen(
    spotifyConnected: Boolean,
    spotifyBusy: Boolean,
    spotifyError: String?,
    ytmConnected: Boolean,
    ytmAccountLabel: String?,
    ytmBusy: Boolean,
    ytmProblem: YtmAccountSession.Problem?,
    onConnectSpotify: () -> Unit,
    onConnectYtm: () -> Unit,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val anyConnected = spotifyConnected || ytmConnected
    val ytmErrorText = when (ytmProblem) {
        null -> null
        YtmAccountSession.Problem.REFUSED -> stringResource(Res.string.ytm_account_refused)
        YtmAccountSession.Problem.EXPIRED -> stringResource(Res.string.ytm_account_expired)
        YtmAccountSession.Problem.NETWORK -> stringResource(Res.string.ytm_account_network)
        YtmAccountSession.Problem.NOT_SAVED -> stringResource(Res.string.ytm_account_not_saved)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF1D1D1D), AppBackground, AppBackground),
                )
            )
            .systemBarsPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(Res.string.onboarding_title),
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                ),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(Res.string.onboarding_subtitle),
                color = Color(0xFFB8B8B8),
                fontSize = 15.sp,
                lineHeight = 22.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 580.dp),
            )

            Spacer(Modifier.height(32.dp))

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val sideBySide = maxWidth >= 600.dp
                if (sideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        ProviderOnboardingCard(
                            provider = FeedProvider.SPOTIFY,
                            name = stringResource(Res.string.provider_spotify),
                            description = stringResource(Res.string.onboarding_spotify_desc),
                            connected = spotifyConnected,
                            connectedLabel = stringResource(Res.string.onboarding_connected),
                            busy = spotifyBusy,
                            errorMessage = spotifyError,
                            actionLabel = stringResource(Res.string.onboarding_start_login),
                            onConnect = onConnectSpotify,
                            modifier = Modifier.weight(1f),
                        )
                        ProviderOnboardingCard(
                            provider = FeedProvider.YOUTUBE_MUSIC,
                            name = stringResource(Res.string.provider_ytm),
                            description = stringResource(Res.string.onboarding_ytm_desc),
                            connected = ytmConnected,
                            connectedLabel = ytmAccountLabel?.takeIf { it.isNotBlank() }
                                ?: stringResource(Res.string.onboarding_connected),
                            busy = ytmBusy,
                            errorMessage = ytmErrorText,
                            actionLabel = stringResource(Res.string.onboarding_start_login),
                            onConnect = onConnectYtm,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        ProviderOnboardingCard(
                            provider = FeedProvider.SPOTIFY,
                            name = stringResource(Res.string.provider_spotify),
                            description = stringResource(Res.string.onboarding_spotify_desc),
                            connected = spotifyConnected,
                            connectedLabel = stringResource(Res.string.onboarding_connected),
                            busy = spotifyBusy,
                            errorMessage = spotifyError,
                            actionLabel = stringResource(Res.string.onboarding_start_login),
                            onConnect = onConnectSpotify,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ProviderOnboardingCard(
                            provider = FeedProvider.YOUTUBE_MUSIC,
                            name = stringResource(Res.string.provider_ytm),
                            description = stringResource(Res.string.onboarding_ytm_desc),
                            connected = ytmConnected,
                            connectedLabel = ytmAccountLabel?.takeIf { it.isNotBlank() }
                                ?: stringResource(Res.string.onboarding_connected),
                            busy = ytmBusy,
                            errorMessage = ytmErrorText,
                            actionLabel = stringResource(Res.string.onboarding_start_login),
                            onConnect = onConnectYtm,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(Res.string.onboarding_later_hint),
                color = Color(0xFF8C8C8C),
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
            )

            Spacer(Modifier.height(28.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (anyConnected) {
                    Button(
                        onClick = onContinue,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black,
                        ),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.height(46.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.onboarding_continue),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                } else {
                    OutlinedButton(
                        onClick = onSkip,
                        border = BorderStroke(1.dp, Color(0xFF3E3E3E)),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.height(46.dp),
                    ) {
                        Text(
                            text = stringResource(Res.string.onboarding_skip),
                            color = Color.LightGray,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                    }
                }
                if (anyConnected) {
                    TextButton(onClick = onSkip) {
                        Text(stringResource(Res.string.onboarding_skip), color = Color(0xFF9E9E9E))
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderOnboardingCard(
    provider: FeedProvider,
    name: String,
    description: String,
    connected: Boolean,
    connectedLabel: String,
    busy: Boolean,
    errorMessage: String?,
    actionLabel: String,
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = when (provider) {
        FeedProvider.SPOTIFY -> SpotifyBrandColor
        FeedProvider.YOUTUBE_MUSIC -> YouTubeMusicBrandColor
    }
    val borderColor by animateColorAsState(
        targetValue = if (connected) accent else Color(0xFF2F2F2F),
        animationSpec = tween(250),
        label = "onboardingCardBorder",
    )

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A)),
        border = BorderStroke(if (connected) 1.5.dp else 1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ProviderLogo(provider = provider, size = 38.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = name,
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (connected) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = connectedLabel,
                                color = accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }

            Text(
                text = description,
                color = Color(0xFFB3B3B3),
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )

            if (!errorMessage.isNullOrBlank()) {
                Surface(
                    color = Color(0x33FF5252),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = errorMessage,
                        color = Color(0xFFFF8A80),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            AnimatedContent(targetState = Triple(connected, busy, actionLabel), label = "onboardingBtn") { (isDone, isBusy, label) ->
                if (isDone) {
                    Surface(
                        color = accent.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(Res.string.onboarding_connected),
                                color = accent,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        enabled = !isBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = if (provider == FeedProvider.SPOTIFY) Color.Black else Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                color = if (provider == FeedProvider.SPOTIFY) Color.Black else Color.White,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(Res.string.ytm_account_checking),
                                fontWeight = FontWeight.Bold,
                            )
                        } else {
                            Text(
                                text = label,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }
}
