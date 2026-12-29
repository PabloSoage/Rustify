@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.varuna.rustify.ui

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow

private fun microphoneHere(): Boolean = js("!!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia)")

/** [onPiece] gets the samples as numbers with commas between, or "" when it was refused, and the rate. What it returns closes it. */
private fun open(onPiece: (String, Int) -> Unit): () -> Unit = js(
    """{
    var over = false, close = function() { over = true; };
    navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false } }).then(function(stream) {
        var context = new AudioContext({ sampleRate: 16000 });
        var node = context.createScriptProcessor(1024, 1, 1);
        close = function() {
            if (over) return;
            over = true;
            node.onaudioprocess = null;
            stream.getTracks().forEach(function(t) { t.stop(); });
            context.close();
        };
        if (over) { over = false; close(); return; }
        node.onaudioprocess = function(e) {
            onPiece(Array.from(e.inputBuffer.getChannelData(0), function(x) { return Math.max(-32768, Math.min(32767, Math.round(x * 32767))); }).join(','), context.sampleRate);
        };
        context.createMediaStreamSource(stream).connect(node);
        node.connect(context.destination);
    }).catch(function() { onPiece('', 0); });
    return function() { close(); };
}""",
)

/** The browser's microphone. It gives one only to a page on https or on this machine. */
object WebMicrophone : Microphone {
    val available: Boolean get() = microphoneHere()

    override fun hear(): Flow<Sound> = callbackFlow {
        val close = open { text, rate ->
            if (text.isEmpty()) channel.close() else trySend(Sound(text.split(',').map { it.toInt().toShort() }.toShortArray(), rate))
        }
        awaitClose { close() }
    }.buffer(Channel.UNLIMITED)
}
