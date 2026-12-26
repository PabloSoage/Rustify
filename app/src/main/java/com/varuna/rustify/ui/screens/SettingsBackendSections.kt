@file:Suppress("SpellCheckingInspection")
@file:SuppressLint("UseKtx")

package com.varuna.rustify.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.Composable

// SettingsBackendSections.kt -- extraido de SettingsScreen.kt en la 3.5.
//
// Los backends de audio y su configuracion: Invidious, Deezer y el orden de la cadena.
//
// SettingsScreen.kt eran 3 796 lineas, de las que 1 875 estaban dentro de una sola funcion. Este
// corte se lleva los ayudantes de nivel superior, que son la mitad mecanica: cada uno es una
// seccion independiente de la pantalla y ninguno comparte estado con los demas. Lo que queda en
// SettingsScreen.kt es el composable grande, que es otra conversacion.
//
// Las funciones movidas pasaron de private a internal: en Kotlin un private de nivel superior
// es privado *del fichero*, asi que moverlas sin mas las habria hecho invisibles para la pantalla
// que las llama.


// The audio sources themselves (the order, the add-ons, Invidious, Deezer, Subsonic) moved to
// :sharedUi's SettingsAudioSourcesSections.kt (docs serie-4.x/27 §2.5); the phone draws them where it
// always did. What follows them here is the Android player's own.
@Composable
internal fun AudioBackendsSection(context: Context) {
    AudioSourcesOrderSection()
    AutoplayRadioSection()
    BlocklistSection()
    NormalizeVolumeSection()
    EqualizerSection()
    AutoEqSection()
    StereoToolsSection()
    BitPerfectSection(context)
    FadeBetweenSongsSection()
    AudioOffloadSection(context)
    DisconnectSection(context)
    HeadsetButtonSection(context)
    PreviousButtonSection()
    ShuffleSection()
    PauseFadeSection()
    SkipSilenceSection()
    com.varuna.rustify.ui.screens.MusicOnlySection()
    StreamCacheSection(context)
    DataExportSection()
    ListenBrainzSection()
    LastFmSection()
    JamSection(context)
    CastingSection()
}
