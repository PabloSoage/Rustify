package com.varuna.rustify.engine

import com.varuna.rustify.platform.KeyValueStore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** How one song goes into the next, piece by piece (`transition::Recipe`). */
@Serializable
data class Recipe(
    val volume: Volume = Volume.THROUGH,
    val bass: Bass = Bass.SWAP,
    val sweep: Sweep = Sweep.NONE,
    val tail: Tail = Tail.NONE,
    val trick: Trick = Trick.NONE,
) {
    @Serializable
    enum class Volume { @SerialName("through") THROUGH, @SerialName("cross") CROSS, @SerialName("cut") CUT, @SerialName("linger") LINGER }

    @Serializable
    enum class Bass { @SerialName("swap") SWAP, @SerialName("both") BOTH }

    @Serializable
    enum class Sweep { @SerialName("none") NONE, @SerialName("rise") RISE, @SerialName("sink") SINK, @SerialName("open") OPEN }

    @Serializable
    enum class Tail { @SerialName("none") NONE, @SerialName("echo") ECHO, @SerialName("room") ROOM }

    @Serializable
    enum class Trick { @SerialName("none") NONE, @SerialName("brake") BRAKE, @SerialName("loop") LOOP }

    companion object {
        /** For two songs that share nothing. */
        val PLAIN = Recipe(Volume.CROSS, Bass.BOTH)
    }
}

/** Recipes with a name. */
enum class TransitionStyle(val recipe: Recipe) {
    SMOOTH(Recipe()),
    CROSS(Recipe(Recipe.Volume.CROSS)),
    RISE(Recipe(sweep = Recipe.Sweep.RISE)),
    SINK(Recipe(Recipe.Volume.LINGER, sweep = Recipe.Sweep.SINK)),
    OPEN(Recipe(sweep = Recipe.Sweep.OPEN)),
    ECHO(Recipe(Recipe.Volume.CUT, tail = Recipe.Tail.ECHO)),
    ROOM(Recipe(Recipe.Volume.CUT, sweep = Recipe.Sweep.RISE, tail = Recipe.Tail.ROOM)),
    BRAKE(Recipe(Recipe.Volume.CUT, trick = Recipe.Trick.BRAKE)),
    LOOP(Recipe(Recipe.Volume.CUT, trick = Recipe.Trick.LOOP));

    companion object {
        private const val KEY = "song_join_style"

        /** The one for every mix that has none of its own. */
        fun of(settings: KeyValueStore): TransitionStyle = settings.getString(KEY).let { stored -> entries.firstOrNull { it.name == stored } ?: SMOOTH }

        fun set(settings: KeyValueStore, style: TransitionStyle) = settings.putString(KEY, style.name)
    }
}
