package com.varuna.rustify.engine

import com.varuna.rustify.bridge.RustifyJson
import kotlin.test.Test
import kotlin.test.assertEquals

class TransitionTest {
    @Test
    fun aRecipeIsWrittenAsTheCoreReadsIt() {
        val recipe = Recipe(Recipe.Volume.LINGER, Recipe.Bass.BOTH, Recipe.Sweep.OPEN, Recipe.Tail.ROOM, Recipe.Trick.BRAKE)
        // The same line as in `transition.rs`.
        assertEquals("""{"volume":"linger","bass":"both","sweep":"open","tail":"room","trick":"brake"}""", RustifyJson.encodeToString(Recipe.serializer(), recipe))
    }

    @Test
    fun noTwoStylesAreTheSame() = assertEquals(TransitionStyle.entries.size, TransitionStyle.entries.map { it.recipe }.toSet().size)
}
