// shared/src/wasmJsMain/kotlin/com/varuna/rustify/engine/WebAudioGraph.kt
package com.varuna.rustify.engine

import com.varuna.rustify.bridge.PARTS_ENDING
import com.varuna.rustify.bridge.SUNG_ENDING

/*
 * The effects the browser can apply, over Web Audio: what the engine does in `engine/effects.rs`,
 * for the part a page has nodes for. Each <audio> goes in through its own gain (its fades), into one
 * chain: pre-amp, the equaliser's and AutoEq's filters, the stereo tools, the volume. The chain is
 * rebuilt whole when the effects change. Every source is the page's own origin (the server's /api
 * routes), so the browser lets the page hear it: a cross-origin element would come out silent.
 *
 * Not here, and so not offered on the web: loudness normalisation and ReplayGain (they need the
 * track measured or its tags read first), skipping silence, and pitch apart from speed (with it, as a tape has it, yes).
 */

private fun newContext(): JsAny = js("new (window.AudioContext || window.webkitAudioContext)()")

private fun resume(ctx: JsAny): Unit = js("{ if (ctx.state === 'suspended') ctx.resume(); }")

private fun sourceOf(ctx: JsAny, audio: JsAny): JsAny = js("ctx.createMediaElementSource(audio)")

private fun gainNode(ctx: JsAny, value: Double): JsAny = js("(function(){ var g = ctx.createGain(); g.gain.value = value; return g; })()")

private fun biquad(ctx: JsAny, type: String, freq: Double, gainDb: Double, q: Double): JsAny =
    js("(function(){ var f = ctx.createBiquadFilter(); f.type = type; f.frequency.value = freq; f.gain.value = gainDb; f.Q.value = q; return f; })()")

private fun panner(ctx: JsAny, pan: Double): JsAny = js("(function(){ var p = ctx.createStereoPanner(); p.pan.value = pan; return p; })()")

/** What would go past full scale turned down instead of cut, as the engine's limiter; under it, untouched but for 6 ms. */
private fun limiter(ctx: JsAny): JsAny = js("""(function(){
    var l = ctx.createDynamicsCompressor();
    l.threshold.value = 0; l.knee.value = 0; l.ratio.value = 20; l.attack.value = 0.002; l.release.value = 0.12;
    return l;
})()""")

/** Both channels as one: a node that takes one channel down-mixes, the next one up-mixes it to both sides. */
private fun monoNode(ctx: JsAny): JsAny =
    js("(function(){ var g = ctx.createGain(); g.channelCount = 1; g.channelCountMode = 'explicit'; g.channelInterpretation = 'speakers'; return g; })()")

/** Left minus right on both sides: what is panned dead centre (most often the voice) cancels out. */
private fun voiceReduction(ctx: JsAny): JsAny = js("""(function(){
    var split = ctx.createChannelSplitter(2), left = ctx.createGain(), right = ctx.createGain();
    var sum = ctx.createGain();
    right.gain.value = -1;
    sum.channelCount = 1; sum.channelCountMode = 'explicit'; sum.channelInterpretation = 'discrete';
    split.connect(left, 0); split.connect(right, 1); left.connect(sum); right.connect(sum);
    return { input: split, output: sum };
})()""")

/** The response of filters one after another, at 160 places from 10 Hz up. */
private fun flatCurve(): JsAny = js("new Float32Array(161).fill(1)")

private fun throughFilter(curve: JsAny, filter: JsAny): Unit = js("""{
    var top = Math.min(20000, filter.context.sampleRate * 0.49), n = curve.length;
    var hz = Float32Array.from({ length: n }, function(_, i) { return 10 * Math.pow(top / 10, i / (n - 1)); });
    var mag = new Float32Array(n);
    filter.getFrequencyResponse(hz, mag, new Float32Array(n));
    for (var i = 0; i < n; i++) curve[i] *= mag[i];
}""")

/** The most it raises anything, and never under 1. */
private fun highest(curve: JsAny): Double = js("curve.reduce(function(a, b) { return Math.max(a, b); }, 1)")

/** Each ear hears a little of the other side, low-passed and softer: headphones as speakers in a room. */
private fun crossfeed(ctx: JsAny): JsAny = js("""(function(){
    var split = ctx.createChannelSplitter(2), merge = ctx.createChannelMerger(2);
    function lowpass() { var f = ctx.createBiquadFilter(); f.type = 'lowpass'; f.frequency.value = 700; return f; }
    function gain(v) { var g = ctx.createGain(); g.gain.value = v; return g; }
    var lDirect = gain(0.85), rDirect = gain(0.85), lToR = gain(0.3), rToL = gain(0.3);
    var lpL = lowpass(), lpR = lowpass();
    split.connect(lDirect, 0); lDirect.connect(merge, 0, 0);
    split.connect(rDirect, 1); rDirect.connect(merge, 0, 1);
    split.connect(lpL, 0); lpL.connect(lToR); lToR.connect(merge, 0, 1);
    split.connect(lpR, 1); lpR.connect(rToL); rToL.connect(merge, 0, 0);
    return { input: split, output: merge };
})()""")

/** Two chains of filters, one an ear, as one stage. */
private fun apart(ctx: JsAny, left: JsAny?, leftEnd: JsAny?, right: JsAny?, rightEnd: JsAny?): JsAny = js("""(function(){
    var split = ctx.createChannelSplitter(2), merge = ctx.createChannelMerger(2);
    // A song in mono sounds in both ears.
    var both = ctx.createGain(); both.channelCount = 2; both.channelCountMode = 'explicit'; both.connect(split);
    if (left) { split.connect(left, 0); leftEnd.connect(merge, 0, 0); } else split.connect(merge, 0, 0);
    if (right) { split.connect(right, 1); rightEnd.connect(merge, 0, 1); } else split.connect(merge, 1, 1);
    return { input: both, output: merge };
})()""")

/** The song through the impulse response in the server's file [path]; as it is until that has arrived, and if it is none. */
private fun answer(ctx: JsAny, path: String): JsAny = js("""(function(){
    var input = ctx.createGain(), output = ctx.createGain();
    input.connect(output);
    var kept = window.__impulse;
    if (!kept || kept.path !== path) {
        kept = window.__impulse = { path: path, sound: fetch('api/raw/' + path.split('/').filter(Boolean).map(encodeURIComponent).join('/'))
            .then(function(r) { if (!r.ok) throw new Error('impulse ' + r.status); return r.arrayBuffer(); })
            .then(function(b) { return ctx.decodeAudioData(b); }) };
    }
    kept.sound.then(function(sound) {
        var convolver = ctx.createConvolver();
        convolver.buffer = sound;
        input.disconnect(output); input.connect(convolver); convolver.connect(output);
    }).catch(function(e) { console.warn('Rustify', e); });
    return { input: input, output: output };
})()""")

/** A room: the song through two and a half seconds of noise that dies away, softer the higher it is. As the engine's reverb, by ear. */
private fun room(ctx: JsAny, amount: Double): JsAny = js("""(function(){
    var rate = ctx.sampleRate, n = Math.floor(rate * 2.4), answer = ctx.createBuffer(2, n, rate);
    for (var c = 0; c < 2; c++) {
        var data = answer.getChannelData(c), low = 0;
        for (var i = 0; i < n; i++) {
            var gone = i / n, open = 0.6 * Math.pow(1 - gone, 2) + 0.04;
            low += open * (Math.random() * 2 - 1 - low);
            data[i] = low * Math.pow(10, -3 * gone);
        }
    }
    var input = ctx.createGain(), output = ctx.createGain(), dry = ctx.createGain(), wet = ctx.createGain();
    var floor = ctx.createBiquadFilter(), around = ctx.createConvolver();
    floor.type = 'highpass'; floor.frequency.value = 180;
    around.buffer = answer;
    dry.gain.value = 1 - 0.35 * amount; wet.gain.value = 0.9 * amount;
    input.connect(dry); dry.connect(output);
    input.connect(floor); floor.connect(around); around.connect(wet); wet.connect(output);
    return { input: input, output: output };
})()""")

/** The engine's sound effects with the nodes a page has: alike by ear, without the dust and the tremble of the cassette. */
private fun scene(ctx: JsAny, kind: String): JsAny = js("""(function(){
    var input = ctx.createGain(), output = ctx.createGain(), at = input;
    function add(node) { at.connect(node); at = node; return node; }
    function pass(type, hz) { var f = ctx.createBiquadFilter(); f.type = type; f.frequency.value = hz; f.Q.value = -3.01; add(f); }
    function gain(v) { var g = ctx.createGain(); g.gain.value = v; return add(g); }
    function drive(by) {
        var curve = new Float32Array(1025), shape = ctx.createWaveShaper();
        for (var i = 0; i < 1025; i++) curve[i] = Math.tanh((i / 512 - 1) * by);
        shape.curve = curve; add(shape);
    }
    if (kind === 'underwater') { pass('lowpass', 420); pass('lowpass', 600); gain(1.5); }
    if (kind === 'phone') {
        var mono = gain(1); mono.channelCount = 1; mono.channelCountMode = 'explicit';
        pass('highpass', 420); pass('highpass', 300); pass('lowpass', 3000); pass('lowpass', 3400); drive(2.6); gain(0.62);
    }
    if (kind === 'lofi') {
        pass('highpass', 90); pass('lowpass', 4200);
        var tape = ctx.createDelay(0.01), wow = ctx.createOscillator(), depth = ctx.createGain();
        tape.delayTime.value = 0.0017; wow.frequency.value = 0.55; depth.gain.value = 0.0016;
        wow.connect(depth); depth.connect(tape.delayTime); wow.start(); add(tape); drive(1.35); gain(0.92);
    }
    if (kind === 'speech') {
        pass('highpass', 95);
        [[280, -2.5, 0.9], [3000, 5, 0.8]].forEach(function (b) {
            var f = ctx.createBiquadFilter(); f.type = 'peaking'; f.frequency.value = b[0]; f.gain.value = b[1]; f.Q.value = b[2]; add(f);
        });
        // The browser's own raises what it holds back by itself (0.6 of it); the rest is ours.
        var even = ctx.createDynamicsCompressor();
        even.threshold.value = -26; even.ratio.value = 3; even.knee.value = 6; even.attack.value = 0.004; even.release.value = 0.18; add(even);
    }
    if (kind === 'chorus') {
        var split = ctx.createChannelSplitter(2), merge = ctx.createChannelMerger(2);
        var both = gain(1); both.channelCount = 2; both.channelCountMode = 'explicit'; both.connect(split);
        // The engine's `CHORUS`: seconds behind, how far it drifts, how often.
        [[0, 0.013, 0.0024, 0.43], [0, 0.021, 0.0031, 0.61], [1, 0.015, -0.0027, 0.37], [1, 0.023, -0.0029, 0.71]].forEach(function (v) {
            var line = ctx.createDelay(0.03), turn = ctx.createOscillator(), depth = ctx.createGain(), wet = ctx.createGain();
            line.delayTime.value = v[1]; depth.gain.value = v[2]; turn.frequency.value = v[3]; wet.gain.value = 0.42;
            turn.connect(depth); depth.connect(line.delayTime); turn.start();
            split.connect(line, v[0]); line.connect(wet); wet.connect(merge, 0, v[0]);
        });
        merge.connect(output); gain(0.8);
    }
    if (kind === 'echo') {
        var back = ctx.createDelay(1), feeds = ctx.createGain(), wet = ctx.createGain();
        back.delayTime.value = 0.36; feeds.gain.value = 0.42; wet.gain.value = 0.5;
        input.connect(back); back.connect(feeds); feeds.connect(back); back.connect(wet); wet.connect(output); gain(0.88);
    }
    at.connect(output);
    return { input: input, output: output };
})()""")

/** A separated song as two channels, each part through its gain in [levels]: four parts, or the voice and the rest (`voice::fold`). */
private fun partsBack(ctx: JsAny, levels: JsAny, pairs: Int): JsAny = js("""(function(){
    var split = ctx.createChannelSplitter(pairs * 2), merge = ctx.createChannelMerger(2);
    for (var p = 0; p < pairs; p++) {
        // Of two pairs, the first is everything but the voice, and always whole.
        var level = pairs == 2 ? (p == 0 ? null : levels[3]) : levels[p];
        if (!level) { split.connect(merge, p * 2, 0); split.connect(merge, p * 2 + 1, 1); continue; }
        level.channelCount = 2; level.channelCountMode = 'explicit'; level.channelInterpretation = 'discrete';
        var into = ctx.createChannelMerger(2), from = ctx.createChannelSplitter(2);
        split.connect(into, p * 2, 0); split.connect(into, p * 2 + 1, 1);
        into.connect(level); level.connect(from);
        from.connect(merge, 0, 0); from.connect(merge, 1, 1);
    }
    return { input: split, output: merge };
})()""")

private fun listOfGains(a: JsAny, b: JsAny, c: JsAny, d: JsAny): JsAny = js("[a, b, c, d]")

private fun inputOf(stage: JsAny): JsAny = js("stage.input")

private fun outputOf(stage: JsAny): JsAny = js("stage.output")

private fun connect(from: JsAny, to: JsAny): Unit = js("from.connect(to)")

private fun destination(ctx: JsAny): JsAny = js("ctx.destination")

private fun disconnect(node: JsAny): Unit = js("{ try { node.disconnect(); } catch (e) {} }")

private fun rampTo(ctx: JsAny, gain: JsAny, target: Double, seconds: Double): Unit = js("""{
    var t = ctx.currentTime, p = gain.gain;
    p.cancelScheduledValues(t); p.setValueAtTime(p.value, t);
    if (seconds > 0) p.linearRampToValueAtTime(target, t + seconds); else p.setValueAtTime(target, t);
}""")

private fun setGain(gain: JsAny, value: Double): Unit = js("{ gain.gain.cancelScheduledValues(0); gain.gain.value = value; }")

/** One click of the metronome, [after] seconds from now; what is returned can be stopped before it sounds. */
private fun clickAt(ctx: JsAny, to: JsAny, after: Double, hz: Double, loud: Double): JsAny = js("""(function(){
    var t = ctx.currentTime + after, wave = ctx.createOscillator(), shape = ctx.createGain();
    wave.frequency.value = hz;
    shape.gain.setValueAtTime(0, t); shape.gain.linearRampToValueAtTime(loud, t + 0.001);
    shape.gain.exponentialRampToValueAtTime(0.0001, t + 0.045);
    wave.connect(shape); shape.connect(to); wave.start(t); wave.stop(t + 0.05);
    return wave;
})()""")

private fun stopNow(node: JsAny): Unit = js("{ try { node.disconnect(); node.stop(); } catch (e) {} }")

private fun later(ms: Int, action: () -> Unit): Unit = js("setTimeout(function() { action(); }, ms)")

/** One AutoEq filter, as `ParametricEQ.txt` writes it: `Filter 1: ON PK Fc 105 Hz Gain -2.2 dB Q 0.70`. */
internal data class PeqFilter(val type: String, val freqHz: Double, val gainDb: Double, val q: Double)

/** AutoEq's `ParametricEQ.txt`: its pre-amp and its filters that are on, in the browser's filter names. */
internal fun parsePeq(text: String): Pair<Double, List<PeqFilter>> {
    var preamp = 0.0
    val filters = mutableListOf<PeqFilter>()
    for (line in text.lines()) {
        val words = line.trim().split(Regex("\\s+"))
        if (words.firstOrNull().equals("Preamp:", ignoreCase = true)) {
            preamp = words.getOrNull(1)?.toDoubleOrNull() ?: 0.0
            continue
        }
        if (!words.firstOrNull().orEmpty().startsWith("Filter", ignoreCase = true)) continue
        if (words.none { it.equals("ON", ignoreCase = true) }) continue
        fun after(key: String) = words.indexOfFirst { it.equals(key, ignoreCase = true) }.takeIf { it >= 0 }?.let { words.getOrNull(it + 1)?.toDoubleOrNull() }
        val type = when {
            "PK" in words -> "peaking"
            "LSC" in words || "LS" in words -> "lowshelf"
            "HSC" in words || "HS" in words -> "highshelf"
            else -> continue
        }
        val freq = after("Fc") ?: continue
        filters += PeqFilter(type, freq, after("Gain") ?: 0.0, after("Q") ?: 0.707)
    }
    return preamp to filters
}

/** The page's audio graph: [attach] each element as it becomes the one playing, [apply] the effects. */
internal class WebAudioGraph {
    private var ctx: JsAny? = null
    private var bus: JsAny? = null
    private val chain = mutableListOf<JsAny>()
    private var master: JsAny? = null
    private var effects = EffectsConfig()
    private var volume = 1.0

    /** How much is heard of each part of the song attached last, if it comes apart. */
    private var parts: List<JsAny>? = null
    private val attached = mutableListOf<Pair<JsAny, JsAny>>() // element → its own gain

    /** The context, made on first use: the browser lets one start only from a gesture (play is one). */
    private fun context(): JsAny = ctx ?: newContext().also { c ->
        ctx = c
        bus = gainNode(c, 1.0)
        build()
    }

    /** Routes [audio] through the effects; answers its own gain, for its fades. Once per element. [url] says whether its parts come apart. */
    fun attach(audio: JsAny, url: String): JsAny {
        attached.firstOrNull { it.first === audio }?.let { return it.second }
        val c = context()
        val own = gainNode(c, 1.0)
        if (url.endsWith(SUNG_ENDING)) {
            val levels = effects.mix.map { gainNode(c, it.toDouble()) }.also { parts = it }
            val back = partsBack(c, listOfGains(levels[0], levels[1], levels[2], levels[3]), if (url.endsWith(PARTS_ENDING)) 4 else 2)
            connect(sourceOf(c, audio), inputOf(back))
            connect(outputOf(back), own)
        } else {
            connect(sourceOf(c, audio), own)
        }
        connect(own, bus!!)
        attached += audio to own
        // Elements no longer playing or preloaded are let go, or the list would hold every song.
        while (attached.size > 4) disconnect(attached.removeAt(0).second)
        return own
    }

    fun resume() = ctx?.let { resume(it) } ?: Unit

    fun apply(new: EffectsConfig) {
        effects = new
        parts?.zip(new.mix)?.forEach { (gain, level) -> setGain(gain, level.toDouble()) }
        if (ctx != null) build()
    }

    fun setVolume(value: Double) {
        volume = value
        master?.let { setGain(it, value) }
    }

    /** Ramps [own] to [target] over [ms]; then [after], if given. */
    fun fade(own: JsAny, target: Double, ms: Int, after: (() -> Unit)? = null) {
        val c = ctx ?: return after?.invoke() ?: Unit
        rampTo(c, own, target, ms / 1000.0)
        if (after != null) later(ms, after)
    }

    fun set(own: JsAny, value: Double) = setGain(own, value)

    /** A click of the metronome [after] seconds from now, over the song and at its volume. */
    fun click(after: Double, hz: Double, loud: Double): JsAny? {
        val c = ctx ?: return null
        return clickAt(c, master ?: return null, after, hz, loud)
    }

    fun forget(click: JsAny) = stopNow(click)

    private fun build() {
        val c = ctx ?: return
        val input = bus ?: return
        disconnect(input)
        chain.forEach(::disconnect)
        chain.clear()
        var at: JsAny = input
        fun add(node: JsAny) {
            connect(at, node)
            chain += node
            at = node
        }
        fun addStage(stage: JsAny) {
            connect(at, inputOf(stage))
            chain += inputOf(stage)
            chain += outputOf(stage)
            at = outputOf(stage)
        }
        val eq = effects.eq
        val curve = flatCurve()
        var preamp = 1.0
        fun addFilter(filter: JsAny) {
            throughFilter(curve, filter)
            add(filter)
        }
        if (eq.enabled) {
            preamp = dbToGain(eq.preampDb.toDouble())
            for (band in eq.bands) {
                val type = when (band.kind) {
                    FilterKind.PEAK -> "peaking"
                    FilterKind.LOW_SHELF -> "lowshelf"
                    FilterKind.HIGH_SHELF -> "highshelf"
                }
                if (band.gainDb != 0f) addFilter(biquad(c, type, band.freqHz.toDouble(), band.gainDb.toDouble(), band.q.toDouble()))
            }
        }
        if (effects.autoEq.enabled && effects.autoEq.peq.isNotBlank()) {
            val (own, filters) = parsePeq(effects.autoEq.peq)
            preamp *= dbToGain(own)
            filters.forEach { addFilter(biquad(c, it.type, it.freqHz, it.gainDb, it.q)) }
        }
        // As the engine's `eq_filters`: an equaliser that raises makes its own room.
        if (eq.enabled) preamp /= maxOf(1.0, preamp * highest(curve))
        if (preamp != 1.0) add(gainNode(c, preamp))
        if (effects.impulse.isNotEmpty()) addStage(answer(c, effects.impulse))
        val stereo = effects.stereo
        if (stereo.voiceReduction) addStage(voiceReduction(c))
        else if (stereo.mono) add(monoNode(c))
        if (stereo.crossfeed && !stereo.mono && !stereo.voiceReduction) addStage(crossfeed(c))
        if (stereo.balance != 0) add(panner(c, stereo.balance / 100.0))
        if (stereo.ears.any { ear -> ear.any { it != 0f } }) {
            val (left, right) = stereo.ears.map { ear ->
                ear.mapIndexedNotNull { i, db -> if (db == 0f) null else biquad(c, "peaking", Hearing.HZ[i].toDouble(), db.toDouble(), 1.1) }
                    .also { filters -> filters.zipWithNext { a, b -> connect(a, b) } }
            }
            addStage(apart(c, left.firstOrNull(), left.lastOrNull(), right.firstOrNull(), right.lastOrNull()))
        }
        if (stereo.scene != SceneKind.NONE) addStage(scene(c, stereo.scene.wire))
        if (stereo.reverb > 0f) addStage(room(c, stereo.reverb.toDouble()))
        if (chain.isNotEmpty()) add(limiter(c))
        val out = gainNode(c, volume)
        add(out)
        master = out
        connect(out, destination(c))
    }

    private fun dbToGain(db: Double): Double = kotlin.math.exp(db / 20.0 * kotlin.math.ln(10.0))
}
