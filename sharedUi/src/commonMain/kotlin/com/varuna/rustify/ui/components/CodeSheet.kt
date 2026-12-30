package com.varuna.rustify.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.varuna.rustify.bridge.CoreRequests
import com.varuna.rustify.platform.IO
import com.varuna.rustify.platform.Log
import com.varuna.rustify.ui.LocalAppPlatform
import com.varuna.rustify.ui.rememberShareImage
import com.varuna.rustify.ui.resources.*
import com.varuna.rustify.ui.screens.DrawnCode
import com.varuna.rustify.ui.shareFile
import com.varuna.rustify.ui.theme.AccentColor
import com.varuna.rustify.ui.theme.rounded
import com.varuna.rustify.ui.theme.tone
import com.varuna.rustify.ui.toPngBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** [link] as a code: Rustify reads it from the search, and any phone's camera opens it. */
@Composable
fun CodeSheet(link: String, name: String, by: String, cover: String?, onDismiss: () -> Unit) {
    val code by produceState<List<String>?>(null, link) {
        value = runCatching { CoreRequests.codeDraw(link) }.onFailure { Log.w("CodeSheet", "not drawn", it) }.getOrDefault(emptyList())
    }
    val platform = LocalAppPlatform.current
    val share = rememberShareImage()
    val scope = rememberCoroutineScope()
    val layer = rememberGraphicsLayer()
    ListSheet(stringResource(Res.string.code_scan), onDismiss) {
        val drawn = code ?: return@ListSheet
        if (drawn.isEmpty()) return@ListSheet Text(stringResource(Res.string.share_no_link), color = Color.LightGray)
        Box(
            Modifier.align(Alignment.CenterHorizontally).drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }
        ) {
            Column(
                Modifier.widthIn(max = 280.dp).background(tone(0x2A), rounded(16.dp)).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!cover.isNullOrBlank()) AsyncImage(cover, null, Modifier.size(120.dp).clip(rounded(8.dp)), contentScale = ContentScale.Crop)
                Text(name, color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (by.isNotBlank()) Text(by, color = Color.LightGray, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
                DrawnCode(drawn, name)
            }
        }
        Text(stringResource(Res.string.code_scan_hint), color = Color.Gray, fontSize = 13.sp)
        Button(
            {
                scope.launch {
                    val picture = layer.toImageBitmap()
                    val file = withContext(Dispatchers.IO) { platform.shareFile("rustify_code.png", picture.toPngBytes()) }
                    share(file, link, "image/png")
                }
            },
            Modifier.align(Alignment.CenterHorizontally), colors = ButtonDefaults.buttonColors(containerColor = AccentColor, contentColor = Color.Black),
        ) { Text(stringResource(Res.string.track_menu_share)) }
    }
}
