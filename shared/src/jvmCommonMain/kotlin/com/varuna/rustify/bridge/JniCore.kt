package com.varuna.rustify.bridge

/**
 * The core's JNI functions (`core_engine/src/jni_bridge.rs`): [callNative], which carries every method of the
 * dispatcher and is reached through [NativeEngine], and the few that JSON would cost something.
 *
 * JNI finds a function by its name, and Kotlin adds the module's to an `internal` one: hence the [JvmName]s.
 * A test beside the Rust functions reads this file and checks that every name here has its twin.
 */
object JniCore {
    init {
        NativeLibrary.load()
    }

    /** Blocks its thread until the core answers: [NativeEngine] decides which. */
    @JvmName("callNative")
    internal external fun callNative(method: String, argsJson: String): String

    // Samples, as the arrays they are ([CoreSamples]).
    @JvmName("tempoOfNative")
    internal external fun tempoOfNative(samples: FloatArray, sampleRate: Int): String
    @JvmName("dspAnalyzeNative")
    internal external fun dspAnalyzeNative(samples: FloatArray, sampleRate: Int, bands: Int, kernel: String): FloatArray?
    @JvmName("dspTonalNative")
    internal external fun dspTonalNative(samples: FloatArray, sampleRate: Int, reset: Boolean): FloatArray?

    // =====================================================================
    // ADBLOCK — network filtering for the in-app Spotify Web Player
    // =====================================================================

    /**
     * Compiles filter lists (uBlock Origin / EasyList syntax) into the blocking engine.
     *
     * Plain rather than `suspend` because it touches nothing outside memory — but it is CPU-heavy
     * enough to matter, and its one caller already runs it on `Dispatchers.IO`.
     */
    external fun adblockLoadRulesNative(rules: String): Boolean

    /**
     * Should this request be blocked?
     *
     * Called once per WebView request from the WebView's own thread, so it is deliberately **not**
     * `suspend`: it has to answer synchronously or the page waits. Every failure path answers false,
     * so a filtering problem can never break the page.
     *
     * @param resourceType adblock-rust vocabulary: "script", "image", "xmlhttprequest", "media"…
     */
    external fun adblockMatchesNative(url: String, sourceUrl: String, resourceType: String): Boolean

    /** True once a filter list has been compiled. */
    external fun adblockIsReadyNative(): Boolean

    /** Releases the compiled engine (frees its memory when the web player closes). */
    external fun adblockClearNative()

    // --- A song decoded by Android and heard by the core. Memory and CPU: off the main thread. ---

    private external fun hearingStartNative(sampleRate: Int, channels: Int): Int
    private external fun hearingPushNative(id: Int, samples: FloatArray, n: Int)
    private external fun hearingEndNative(id: Int, trackId: String): String

    private external fun convolveStartNative(path: String, sampleRate: Int): Int
    private external fun convolveNative(id: Int, samples: FloatArray, n: Int)
    private external fun convolveEndNative(id: Int)

    private external fun sceneStartNative(sampleRate: Int): Int
    private external fun sceneNative(id: Int, kind: String, samples: FloatArray, n: Int)
    private external fun sceneEndNative(id: Int)

    private external fun sideStartNative(leaving: Boolean, recipe: String, frames: Int, channels: Int, sampleRate: Int): Int
    private external fun sideNative(id: Int, samples: FloatArray, n: Int)
    private external fun sideEndNative(id: Int)
    private external fun tunerStartNative(sampleRate: Int): Int
    private external fun tunerSetNative(id: Int, points: String)
    private external fun tunerNative(id: Int, samples: FloatArray, n: Int)
    private external fun tunerEndNative(id: Int)

    private external fun limiterStartNative(sampleRate: Int): Int
    private external fun limiterNative(id: Int, samples: FloatArray, n: Int)
    private external fun limiterEndNative(id: Int)

    private external fun voiceStartNative(dir: String, trackId: String, sampleRate: Int, channels: Int, parts: Boolean): Int
    private external fun voicePushNative(id: Int, samples: FloatArray, n: Int): Boolean
    private external fun voiceEndNative(id: Int, why: String?)

    /** A long recording going through (`session`), one at a time: [ask] is a [SessionAsk]. False while another does. */
    external fun sessionStartNative(ask: String, sampleRate: Int, channels: Int): Boolean
    external fun sessionPushNative(samples: FloatArray, n: Int): Boolean

    /** [why] is empty at its end, what went wrong otherwise, or null when it was given up on. Always called. */
    external fun sessionEndNative(why: String?)

    /** One song whose voice is being taken out into [dir]: seconds of CPU for every ten of it. [end] or [giveUp] always. */
    class Separating(dir: String, trackId: String, sampleRate: Int, channels: Int, parts: Boolean) {
        private val id = voiceStartNative(dir, trackId, sampleRate, channels, parts)

        /** False when it is being separated already, or cannot be ([CoreRequests.voiceState] says why). */
        val started: Boolean get() = id != 0

        /** The first [n] of [samples], interleaved, -1..1; false when nobody waits for the song any more. */
        fun push(samples: FloatArray, n: Int): Boolean = voicePushNative(id, samples, n)

        fun end() = voiceEndNative(id, "")

        /** [why] is what to tell; null when it was given up on and there is nothing to. */
        fun giveUp(why: String?) = voiceEndNative(id, why?.ifEmpty { "?" })
    }

    /** The impulse response in [path] over songs at [sampleRate]. [end] always, or the core keeps it. */
    class Convolver(path: String, sampleRate: Int) {
        private val id = convolveStartNative(path, sampleRate)

        /** The first [n] of [samples], interleaved stereo, in place; as they were when the file could not be read. */
        fun process(samples: FloatArray, n: Int) { if (id != 0) convolveNative(id, samples, n) }

        fun end() = convolveEndNative(id)
    }

    /** The sound effects over songs at [sampleRate]. [end] always, or the core keeps it. */
    class Scene(sampleRate: Int) {
        private val id = sceneStartNative(sampleRate)

        /** The first [n] of [samples], interleaved stereo, in place, through the effect called [kind]. A new one comes in smoothly. */
        fun process(kind: String, samples: FloatArray, n: Int) = sceneNative(id, kind, samples, n)

        fun end() = sceneEndNative(id)
    }

    /** One song's half of a transition of [frames], after the `Recipe` in JSON (`transition::Side`). [end] always, or the core keeps it. */
    class Side(leaving: Boolean, recipe: String, frames: Int, channels: Int, sampleRate: Int) {
        private val id = sideStartNative(leaving, recipe, frames, channels, sampleRate)

        /** The next [n] samples, interleaved, in place. */
        fun process(samples: FloatArray, n: Int) = sideNative(id, samples, n)

        fun end() = sideEndNative(id)
    }

    /** The fine equaliser's points (`equalizer::Tuner`). [end] always, or the core keeps it. */
    class Tuner(sampleRate: Int) {
        private val id = tunerStartNative(sampleRate)

        /** A list of `EqBand` as JSON. */
        fun set(points: String) = tunerSetNative(id, points)

        /** The first [n] of [samples], interleaved stereo, in place. */
        fun process(samples: FloatArray, n: Int) = tunerNative(id, samples, n)

        fun end() = tunerEndNative(id)
    }

    /** What would go past full scale, turned down instead of cut, at [sampleRate]. [end] always, or the core keeps it. */
    class Limiter(sampleRate: Int) {
        private val id = limiterStartNative(sampleRate)

        /** The first [n] of [samples], interleaved stereo, in place. */
        fun process(samples: FloatArray, n: Int) = limiterNative(id, samples, n)

        fun end() = limiterEndNative(id)
    }

    /** One song being heard: its loudness (`audio::loudness`) and what it is made of (`insight`). [end] always, or the core keeps it. */
    class Hearing(sampleRate: Int, channels: Int) {
        private val id = hearingStartNative(sampleRate, channels)

        /** The first [n] of [samples], interleaved, -1..1. */
        fun push(samples: FloatArray, n: Int) = hearingPushNative(id, samples, n)

        /**
         * `{"trackGainDb":…,"trackPeak":…}`, or `null` for silence; what the song is made of is kept under
         * [trackId] ([CoreRequests.songInsight]). Null gives the song up.
         */
        fun end(trackId: String?): String = hearingEndNative(id, trackId.orEmpty())
    }
}
