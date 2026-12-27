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

    // --- A song's loudness, decoded by Android and measured by the core. Memory and CPU: off the main thread. ---

    private external fun loudnessStartNative(sampleRate: Int, channels: Int): Int
    private external fun loudnessPushNative(id: Int, samples: FloatArray, n: Int)
    private external fun loudnessEndNative(id: Int): String

    /** One song being measured (`audio::loudness`). [end] always, or the core keeps it. */
    class LoudnessMeter(sampleRate: Int, channels: Int) {
        private val id = loudnessStartNative(sampleRate, channels)

        /** The first [n] of [samples], interleaved, -1..1. */
        fun push(samples: FloatArray, n: Int) = loudnessPushNative(id, samples, n)

        /** `{"trackGainDb":…,"trackPeak":…}`, or `null` for silence. */
        fun end(): String = loudnessEndNative(id)
    }
}
