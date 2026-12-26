@file:Suppress("SpellCheckingInspection")
@file:SuppressLint("UseKtx")

package com.varuna.rustify.ui.screens

import com.varuna.rustify.ui.theme.AccentColor
import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// SettingsCommon.kt -- extraido de SettingsScreen.kt en la 3.5.
//
// Piezas compartidas por las secciones de Ajustes: filas, menus y los dos huevos de Pascua.
//
// SettingsScreen.kt eran 3 796 lineas, de las que 1 875 estaban dentro de una sola funcion. Este
// corte se lleva los ayudantes de nivel superior, que son la mitad mecanica: cada uno es una
// seccion independiente de la pantalla y ninguno comparte estado con los demas. Lo que queda en
// SettingsScreen.kt es el composable grande, que es otra conversacion.
//
// Las funciones movidas pasaron de private a internal: en Kotlin un private de nivel superior
// es privado *del fichero*, asi que moverlas sin mas las habria hecho invisibles para la pantalla
// que las llama.

// "Downloads" category: custom downloads folder plus access to the download screen.
@Composable
internal fun DownloadsCategory(context: Context, onOpenCustom: () -> Unit) {
    val green = AccentColor
    // Standard downloads folder (in addition to the custom one).
    DownloadFolderSection { DownloadMp3Switch(context) }
    CustomDownloadSection(com.varuna.rustify.ui.LocalAppServices.current.customDownloads!!, onOpenCustom)
}
