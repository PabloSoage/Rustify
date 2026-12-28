package com.varuna.rustify.bridge

import com.varuna.rustify.metrics.PlayEvent

/** The track a play was of, to play it again: what the history kept of it. */
fun PlayEvent.toFullTrack(): FullTrack = FullTrack(
    id = trackId,
    name = trackName,
    externalUri = TrackRef.youtubeVideoIdOf(trackId)?.let { "https://music.youtube.com/watch?v=$it" }
        ?: if (TrackRef.isSpotify(trackId)) "https://open.spotify.com/track/$trackId" else "",
    explicit = false,
    durationMs = durationMs.toInt(),
    isrc = isrc,
    artists = artistNames.mapIndexed { i, name -> SimpleArtist(artistIds.getOrElse(i) { "" }, name, "", null) },
    album = SimpleAlbum(
        id = albumId, name = albumName, externalUri = "", releaseDate = null, releaseDatePrecision = null,
        images = if (imageUrl.isBlank()) emptyList() else listOf(SpotifyImage(imageUrl, 640, 640)),
        artists = emptyList(), albumType = null,
    ),
)
