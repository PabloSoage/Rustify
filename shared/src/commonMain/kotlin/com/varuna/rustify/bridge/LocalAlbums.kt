package com.varuna.rustify.bridge

/** The albums that the files of the device make: which songs are one album, and in what order. */
object LocalAlbums {
    const val PREFIX = "local_album:"
    const val UNKNOWN = "Unknown Album"

    /** Raised when the scan reads something it did not: every file is read once more. */
    const val READING = 2

    /** A song's place as one number: the disc first. Null when the tags do not say the track. */
    fun placeOf(disc: Int?, track: Int?): Int? =
        track?.takeIf { it in 1..999 }?.let { (disc ?: 1).coerceIn(1, 99) * 1000 + it }

    /** The number in a tag such as "3" or "3/12". */
    fun number(tag: String?): Int? = tag?.trim()?.takeWhile { it.isDigit() }?.toIntOrNull()?.takeIf { it > 0 }

    /** Enough of a file for [yearInId3]: the texts come before the cover. */
    const val ID3_HEAD = 8 * 1024

    /** The year of an ID3v2.4 tag, whose date (`TDRC`) Android does not read. [head] is how the file begins. */
    fun yearInId3(head: ByteArray): Int? {
        fun byte(at: Int) = head[at].toInt() and 0xff
        fun size(at: Int) = (0..3).fold(0) { sum, i -> (sum shl 7) or (byte(at + i) and 0x7f) }
        if (head.size < 10 || head.decodeToString(0, 3) != "ID3" || byte(3) != 4) return null
        // An extended header, when there is one, says its own size.
        var at = 10 + if (byte(5) and 0x40 != 0 && head.size >= 14) size(10) else 0
        while (at + 10 < head.size) {
            val length = size(at + 4)
            if (byte(at) == 0 || length <= 0) return null
            if (head.decodeToString(at, at + 4) == "TDRC") {
                // Digits are the same bytes in every encoding a tag may use, with zeros between them in UTF-16.
                val text = (at + 11 until minOf(at + 10 + length, head.size)).map { byte(it).toChar() }.filter { it.isDigit() }
                return text.take(4).joinToString("").takeIf { it.length == 4 }?.toInt()
            }
            at += 10 + length
        }
        return null
    }

    /** What to call a file with no title. */
    fun titleOf(fileName: String): String = fileName.substringBeforeLast('.').ifBlank { fileName }

    /**
     * Tells apart the albums that share a title. Two "Greatest Hits" by different album artists were one; a compilation,
     * whose songs have different artists and one album artist (or none), stays whole.
     */
    fun settled(tracks: List<FullTrack>): List<FullTrack> {
        val shared = tracks.groupBy { it.album?.name }.filterValues { songs -> songs.mapNotNull { ownerOf(it) }.distinct().size > 1 }.keys
        return tracks.map { track ->
            val album = track.album ?: return@map track
            val owner = ownerOf(track)?.takeIf { album.name in shared }
            val id = PREFIX + album.name + if (owner != null) " ($owner)" else ""
            if (album.id == id) track else track.copy(album = album.copy(id = id))
        }
    }

    private fun ownerOf(track: FullTrack): String? =
        track.album?.artists?.firstOrNull()?.name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    fun inOrder(tracks: List<FullTrack>): List<FullTrack> =
        tracks.sortedWith(compareBy({ it.albumPlace ?: Int.MAX_VALUE }, { it.name.lowercase() }))

    /** The songs of the album [id], in order. An id from before the titles were told apart is still its title. */
    fun songs(tracks: List<FullTrack>, id: String): List<FullTrack> {
        val title = id.removePrefix(PREFIX)
        return inOrder(tracks.filter { it.album?.id == id }.ifEmpty { tracks.filter { it.album?.name == title } })
    }

    /** Every album, by title: its songs in order. */
    fun all(tracks: List<FullTrack>): List<List<FullTrack>> =
        tracks.groupBy { it.album?.id ?: (PREFIX + UNKNOWN) }.values.map(::inOrder)
            .sortedBy { it.first().album?.name.orEmpty().lowercase().trim() }

    /** Whose album it is: the album artist, or the songs' own when they all share it. Null for a mixed one. */
    fun artistOf(songs: List<FullTrack>): String? =
        songs.firstNotNullOfOrNull { it.album?.artists?.firstOrNull()?.name?.takeIf(String::isNotBlank) }
            ?: songs.map { it.artists.firstOrNull()?.name }.distinct().singleOrNull()

    fun albumOf(id: String, songs: List<FullTrack>): FullAlbum = FullAlbum(
        id = id,
        name = songs.firstOrNull()?.album?.name ?: id.removePrefix(PREFIX),
        externalUri = "",
        releaseDate = songs.firstNotNullOfOrNull { it.album?.releaseDate },
        releaseDatePrecision = songs.firstNotNullOfOrNull { it.album?.releaseDatePrecision },
        images = songs.firstOrNull { it.externalUri.isNotBlank() }?.let { listOf(SpotifyImage(it.externalUri, null, null)) }.orEmpty(),
        artists = songs.firstNotNullOfOrNull { it.album?.artists?.takeIf { by -> by.isNotEmpty() } } ?: songs.firstOrNull()?.artists.orEmpty(),
        albumType = "album",
        totalTracks = songs.size,
        recordLabel = null,
        genres = emptyList(),
    )

    private const val UNKNOWN_ARTIST = "Unknown Artist"

    private fun allArtists(tags: LocalTags) = tags.artists.joinToString("; ").ifBlank { UNKNOWN_ARTIST }

    /** One cover per album, keyed as the phone's scanner does, by album and artist. */
    fun coverKey(tags: LocalTags): String =
        "${tags.album ?: UNKNOWN}|${tags.albumArtist ?: allArtists(tags)}".lowercase().hashCode().toString()

    /** A file with [tags] as the library has it; [stamp] changes when the file does, [cover] is a URI or "". */
    fun track(id: String, fileName: String, tags: LocalTags, stamp: String, cover: String, separators: String): FullTrack {
        val artists = tags.artists.flatMap { ArtistSeparators.split(it, separators) }.distinct().ifEmpty { listOf(allArtists(tags)) }
        val album = tags.album ?: UNKNOWN
        val year = tags.year?.takeIf { it > 0 }?.toString()
        return FullTrack(
            id = id,
            name = tags.title ?: titleOf(fileName),
            artists = artists.map { SimpleArtist("local_artist:$it", it, "", emptyList()) },
            album = SimpleAlbum(
                "local_album:$album", album, "", year, year?.let { "year" },
                if (cover.isNotBlank()) listOf(SpotifyImage(cover, null, null)) else emptyList(),
                listOfNotNull(tags.albumArtist?.takeIf { it.isNotBlank() }?.let { SimpleArtist("local_artist:$it", it, "", emptyList()) }), null
            ),
            durationMs = tags.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            explicit = false,
            isrc = tags.isrc.orEmpty(),
            addedAt = stamp,
            externalUri = cover,
            albumPlace = placeOf(tags.discNumber, tags.trackNumber),
        )
    }
}
