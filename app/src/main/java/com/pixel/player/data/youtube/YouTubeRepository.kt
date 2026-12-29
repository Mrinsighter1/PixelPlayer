package com.pixel.player.data.youtube

import android.content.Context
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.searchPage
import com.pixel.player.data.model.ArtistRef
import com.pixel.player.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube Music search. Results come back as ephemeral [Song]s, the same way
 * radio stations travel through the player: the id carries the
 * [ID_PREFIX] and the content URI is `youtube://<videoId>`, so nothing here
 * is a library song and the player resolves a real stream URL only when the
 * song is actually opened (see [YouTubeStreamResolver]).
 */
@Singleton
class YouTubeRepository @Inject constructor(
    // Kept for the future PO-token WebView, which needs an app context.
    @ApplicationContext private val context: Context,
) {

    /** Song results for [query], best matches first. Empty query, empty list. */
    suspend fun searchSongs(query: String): List<Song> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        YouTubeClientHolder.prewarmOnce()
        val page = YouTubeClientHolder.client.searchPage(trimmed, SearchFilter.SONGS)
        return page.items
            .filterIsInstance<SongItem>()
            .distinctBy { it.id }
            .map { it.toSong() }
    }

    private fun SongItem.toSong(): Song {
        val artistNames = artists.map { it.name }.filter { it.isNotBlank() }
        return Song(
            id = ID_PREFIX + id,
            title = title,
            artist = artistNames.joinToString(", ").ifEmpty { "YouTube Music" },
            artistId = -1L,
            artists = artistNames.mapIndexed { index, name ->
                ArtistRef(id = -1L, name = name, isPrimary = index == 0)
            },
            album = album?.name ?: "",
            albumId = -1L,
            albumArtist = artistNames.firstOrNull(),
            path = "",
            contentUriString = CONTENT_URI_PREFIX + id,
            albumArtUriString = thumbnail,
            duration = (durationSeconds ?: 0).toLong() * 1000L,
            isExplicit = explicit,
            mimeType = null,
            bitrate = null,
            sampleRate = null,
        )
    }

    companion object {
        const val ID_PREFIX = "youtube:"
        const val CONTENT_URI_PREFIX = "youtube://"

        fun isYouTube(mediaId: String?): Boolean =
            mediaId != null && mediaId.startsWith(ID_PREFIX)

        fun videoIdOf(mediaId: String?): String? =
            mediaId?.takeIf(::isYouTube)?.removePrefix(ID_PREFIX)?.takeIf { it.isNotEmpty() }
    }
}
