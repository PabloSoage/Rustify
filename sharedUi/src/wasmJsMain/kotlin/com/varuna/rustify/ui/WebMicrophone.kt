@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.varuna.rustify.ui

import kotlinx.coroutines.CompletableDeferred

private fun microphoneHere(): Boolean = js("!!(navigator.mediaDevices && navigator.mediaDevices.getUserMedia)")

/** [onDone] gets the samples as numbers with commas between, or "" when it was refused, and the rate. */
private fun record(ms: Int, onDone: (String, Int) -> Unit): Unit = js(
    """{
    navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: false, noiseSuppression: false, autoGainControl: false } }).then(function(stream) {
        var context = new AudioContext({ sampleRate: 16000 });
        var node = context.createScriptProcessor(4096, 1, 1);
        var wanted = context.sampleRate * ms / 1000, have = 0, pieces = [];
        node.onaudioprocess = function(e) {
            if (have >= wanted) return;
            var piece = Array.from(e.inputBuffer.getChannelData(0), function(x) { return Math.max(-32768, Math.min(32767, Math.round(x * 32767))); });
            pieces.push(piece.join(','));
            have += piece.length;
            if (have >= wanted) {
                stream.getTracks().forEach(function(t) { t.stop(); });
                var rate = context.sampleRate;
                context.close();
                onDone(pieces.join(','), rate);
            }
        };
        context.createMediaStreamSource(stream).connect(node);
        node.connect(context.destination);
    }).catch(function() { onDone('', 0); });
}""",
)

/** The browser's microphone. It gives one only to a page on https or on this machine. */
object WebMicrophone : Microphone {
    val available: Boolean get() = microphoneHere()

    override suspend fun record(ms: Int): Sound? {
        val answer = CompletableDeferred<Sound?>()
        record(ms) { text, rate ->
            answer.complete(if (text.isEmpty()) null else Sound(text.split(',').map { it.toInt().toShort() }.toShortArray(), rate))
        }
        return answer.await()
    }
}
