package com.varuna.rustify.bridge

/** A song of which only this is known: what was kept with its lyrics, or what a friend's taste says of it. It plays the same. */
object TrackStubs {
    /** With [url] as its cover, where it has none. */
    fun FullTrack.withCover(url: String): FullTrack =
        if (url.isBlank() || album?.images?.isNotEmpty() == true) this
        else copy(album = (album ?: SimpleAlbum("", "", "", null, null, emptyList(), emptyList(), null)).copy(images = listOf(SpotifyImage(url, 640, 640))))

    fun of(id: String, title: String, artist: String, durationMs: Long = 0): FullTrack {
        val video = TrackRef.youtubeVideoIdOf(id)
        return FullTrack(
            id = id, name = title, explicit = false, durationMs = durationMs.toInt(), isrc = "",
            externalUri = when {
                video != null -> "https://music.youtube.com/watch?v=$video"
                TrackRef.isSpotify(id) -> "https://open.spotify.com/track/$id"
                else -> ""
            },
            artists = listOf(SimpleArtist("", artist, "", null)),
            // A video's picture is known from its id; Spotify's is not.
            album = video?.let { SimpleAlbum("", "", "", null, null, listOf(SpotifyImage("https://i.ytimg.com/vi/$it/mqdefault.jpg", 320, 180)), emptyList(), null) },
        )
    }

    /** The song itself where the app has it at hand, with its cover and its artists' pages. */
    suspend fun full(id: String, title: String, artist: String, repo: SpotifyRepository): FullTrack {
        val here = (if (TrackRef.isLocal(id)) repo.localTracks else repo.likedTracks).firstOrNull { it.id == id }
        val asked = if (here == null && TrackRef.isSpotify(id)) try {
            repo.getTrack(id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } else null
        return here ?: asked ?: of(id, title, artist)
    }
}
