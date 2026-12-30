package com.varuna.rustify.engine

/** What the list that is playing asks for, whatever the settings say. Told by whoever knows which one it is. */
object PlayingList {
    /** Its songs go into each other as a DJ would do it. */
    var mixed: () -> Boolean = { false }

    /** What is heard from it does not say what one likes. */
    var apart: () -> Boolean = { false }
}
