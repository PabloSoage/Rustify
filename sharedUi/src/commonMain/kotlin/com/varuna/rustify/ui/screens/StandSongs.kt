package com.varuna.rustify.ui.screens

/**
 * The third easter egg: what is asked for by one of [STAND_WORDS] in the import screen. A stand is
 * named after a song, or after a record or a band, and then this holds one of theirs. The stands of
 * parts 1 to 3 are not here: there are none in the first two, and the third's are tarot cards.
 */
internal class StandPart(val number: Int, val name: String, songs: String) {
    /** One `Artist - Title` per line, as the import screen takes them. */
    val songs: String = songs.trimIndent()
}

private val STAND_WORDS = setOf("jojo", "jojos", "jojo's", "ジョジョ", "stand", "stands", "スタンド", "killer queen", "queen - killer queen")

/** Whether [text] calls the stands. */
internal fun callsStands(text: String): Boolean = text.trim().lowercase() in STAND_WORDS

internal val STAND_PARTS = listOf(
    StandPart(4, "Diamond Is Unbreakable", """
        Pink Floyd - Shine On You Crazy Diamond
        The Band - The Weight
        Pink Floyd - Echoes
        Bob Dylan - Knockin' on Heaven's Door
        Queen - Killer Queen
        Queen - Sheer Heart Attack
        Queen - Another One Bites the Dust
        Red Hot Chili Peppers - Give It Away
        Sade - No Ordinary Love
        Neil Young - Harvest
        Deep Purple - Highway Star
        Stray Cats - Stray Cat Strut
        Curtis Mayfield - Superfly
        Enigma - Sadeness
        Cheap Trick - Surrender
        Bad Company - Bad Company
        Pearl Jam - Alive
        U2 - One
        Boyz II Men - End of the Road
        Earth, Wind & Fire - September
        Pink Floyd - Atom Heart Mother
        Ratt - Round and Round
        Cinderella - Nobody's Fool
    """),
    StandPart(5, "Golden Wind", """
        Prince - Gold
        The Rolling Stones - Brown Sugar
        The Moody Blues - Nights in White Satin
        Sex Pistols - Anarchy in the U.K.
        Aerosmith - Dream On
        Jimi Hendrix - Purple Haze
        Spice Girls - Wannabe
        Mr. President - Coco Jamboo
        Black Sabbath - Black Sabbath
        Soft Machine - Why Are We Sleeping?
        Kraftwerk - Autobahn
        Little Feat - Dixie Chicken
        Michael Jackson - Man in the Mirror
        The Beach Boys - Good Vibrations
        Grateful Dead - Truckin'
        Babyface - When Can I See You
        The Beatles - While My Guitar Gently Weeps
        The Clash - London Calling
        Talking Heads - Psycho Killer
        The Notorious B.I.G. - Juicy
        Metallica - Enter Sandman
        Green Day - Basket Case
        Oasis - Wonderwall
        King Crimson - Epitaph
    """),
    StandPart(6, "Stone Ocean", """
        Jimi Hendrix - Stone Free
        Kiss - Detroit Rock City
        Foo Fighters - Everlong
        Weather Report - Birdland
        Van Halen - (Oh) Pretty Woman
        Talking Heads - Burning Down the House
        Goo Goo Dolls - Iris
        The Manhattan Transfer - Chanson D'Amour
        AC/DC - Highway to Hell
        Marilyn Manson - The Beautiful People
        The Rolling Stones - Jumpin' Jack Flash
        Limp Bizkit - Rollin'
        Savage Garden - Truly Madly Deeply
        Bob Dylan - Forever Young
        Tom Jones - Green, Green Grass of Home
        Elvis Presley - Jailhouse Rock
        Queen - Bohemian Rhapsody
        Jigsaw - Sky High
        Underworld - Born Slippy
        Whitesnake - Here I Go Again
        Wings - C Moon
        Queen - Made in Heaven
    """),
    StandPart(7, "Steel Ball Run", """
        Fleetwood Mac - Tusk
        David Bowie - Scary Monsters (And Super Creeps)
        Don Gibson - Oh Lonesome Me
        Kiyohiko Ozaki - Mandom
        OutKast - Hey Ya!
        Jeff Beck - Blue Wind
        Miles Davis - In a Silent Way
        Rainbow - Catch the Rainbow
        Neil Young - Sugar Mountain
        The Rolling Stones - Start Me Up
        T. Rex - 20th Century Boy
        Guns N' Roses - Civil War
        Perfume - Chocolate Disco
        The Beatles - Ticket to Ride
        AC/DC - Dirty Deeds Done Dirt Cheap
        The O'Jays - Love Train
        AC/DC - Ballbreaker
        Santana - Oye Como Va
        OutKast - Tomb of the Boom
    """),
    StandPart(8, "JoJolion", """
        Prince - Soft and Wet
        Prince - Paisley Park
        Lady Gaga - Born This Way
        The Beach Boys - Fun, Fun, Fun
        Rihanna - California King Bed
        Yves Montand - Les feuilles mortes
        Metallica - King Nothing
        Nat King Cole - Unforgettable
        Deep Purple - Speed King
        Elvis Presley - Blue Hawaii
        CAN - Vitamin C
        Peter Frampton - Doobie Wah
        Simon & Garfunkel - I Am a Rock
        Deep Purple - Space Truckin'
        Elvis Presley - The Wonder of You
        Led Zeppelin - Ozone Baby
        Steely Dan - Doctor Wu
        Arctic Monkeys - Brianstorm
    """),
)
