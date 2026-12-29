package com.pixel.player.data.youtube

import android.content.Context
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.pages.ItemsPage
import com.metrolist.innertubex.pages.PlaylistItem
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.YTItem
import com.metrolist.innertubex.pages.browsePage
import com.metrolist.innertubex.pages.moreItems
import com.metrolist.innertubex.pages.moreSections
import com.metrolist.innertubex.pages.playlistPage
import com.metrolist.innertubex.pages.searchPage
import com.pixel.player.data.model.ArtistRef
import com.pixel.player.data.model.Song
import dagger.hilt.android.qualifiers.ApplicationContext
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** A playlist on the signed-in YouTube Music account. */
data class YouTubePlaylist(
    val id: String,
    val title: String,
    val thumbnail: String?,
    /** Whatever count/subtitle text YouTube sends, e.g. "123 songs". */
    val songCountText: String?,
)

/**
 * YouTube Music search and library sync. Results come back as ephemeral
 * [Song]s, the same way radio stations travel through the player: the id
 * carries the [ID_PREFIX] and the content URI is `youtube://<videoId>`, so
 * nothing here is a library song and the player resolves a real stream URL
 * only when the song is actually opened (see [YouTubeStreamResolver]).
 *
 * Search works as a guest. The library calls need a signed-in account (see
 * [YouTubeAccountRepository]) and throw [IllegalStateException] without one,
 * so a sync can never mistake "not signed in" for "library is empty".
 */
@Singleton
class YouTubeRepository @Inject constructor(
    // Kept for the future PO-token WebView, which needs an app context.
    @ApplicationContext private val context: Context,
    private val accountRepository: YouTubeAccountRepository,
) {

    /** Song results for [query], best matches first. Empty query, empty list. */
    suspend fun searchSongs(query: String): List<Song> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        accountRepository.ensureSessionApplied()
        YouTubeClientHolder.prewarmOnce()
        val page = YouTubeClientHolder.client.searchPage(trimmed, SearchFilter.SONGS)
        return page.items
            .filterIsInstance<SongItem>()
            .distinctBy { it.id }
            .map { it.toSong() }
    }

    /** Every song in the account's Liked Music playlist, oldest paging first. */
    suspend fun likedSongs(): List<Song> {
        requireConnected()
        val page = YouTubeClientHolder.client.playlistPage(LIKED_PLAYLIST_ID, setLogin = true)
            ?: return emptyList()
        return collectSongs(page.items)
    }

    /** Songs saved to the account's library. */
    suspend fun librarySongs(): List<Song> {
        requireConnected()
        return browseSongs(LIBRARY_SONGS_BROWSE_ID)
    }

    /** Playlists saved to the account, minus YouTube's own Liked/special lists. */
    suspend fun playlists(): List<YouTubePlaylist> {
        requireConnected()
        val items = browseItems(LIBRARY_PLAYLISTS_BROWSE_ID)
        return items
            .filterIsInstance<PlaylistItem>()
            .map { item ->
                YouTubePlaylist(
                    id = item.playlistId,
                    title = item.title,
                    thumbnail = item.thumbnail,
                    songCountText = item.subtitle,
                )
            }
            .filter { it.id != LIKED_PLAYLIST_ID && !it.id.startsWith(SPECIAL_PLAYLIST_PREFIX) }
            .distinctBy { it.id }
    }

    /** Songs in one playlist, by playlist id (with or without the VL prefix). */
    suspend fun playlistSongs(playlistId: String): List<Song> {
        requireConnected()
        val page = YouTubeClientHolder.client.playlistPage(playlistId, setLogin = true)
            ?: return emptyList()
        return collectSongs(page.items)
    }

    /**
     * Likes or unlikes a song on the account. Returns false when not signed
     * in or YouTube rejects the write; the caller decides whether to queue a
     * retry.
     */
    suspend fun setLiked(videoId: String, liked: Boolean): Boolean {
        if (!accountRepository.isConnected()) return false
        accountRepository.ensureSessionApplied()
        return try {
            val client = YouTubeClientHolder.client
            val response = if (liked) {
                client.likeVideo(YouTubeClient.WEB_REMIX, videoId)
            } else {
                client.unlikeVideo(YouTubeClient.WEB_REMIX, videoId)
            }
            response.status.isSuccess()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "YouTube like write failed")
            false
        }
    }

    private fun requireConnected() {
        check(accountRepository.isConnected()) { "YouTube account not connected" }
        accountRepository.ensureSessionApplied()
    }

    /** All songs under a library browse page, following shelf and page continuations. */
    private suspend fun browseSongs(browseId: String): List<Song> =
        browseItems(browseId)
            .filterIsInstance<SongItem>()
            .distinctBy { it.id }
            .take(MAX_SONGS)
            .map { it.toSong() }

    /**
     * Every item under a library browse page. Shelves page through
     * [moreItems]; when a page has no shelf continuation left, the section
     * list itself pages through [moreSections]. Both are capped so a huge
     * library can't turn one sync into an unbounded crawl.
     */
    private suspend fun browseItems(browseId: String): List<YTItem> {
        val client = YouTubeClientHolder.client
        val items = mutableListOf<YTItem>()
        var page = client.browsePage(browseId, setLogin = true)
        var pages = 1
        while (true) {
            for (section in page.sections) {
                items += section.items
                section.continuation?.let { continuation ->
                    items += collectItems(ItemsPage(emptyList(), continuation))
                }
                if (items.size >= MAX_ITEMS) return items
            }
            val next = page.continuation ?: break
            if (pages >= MAX_PAGES) break
            page = client.moreSections(next, setLogin = true)
            pages++
        }
        return items
    }

    private suspend fun collectSongs(first: ItemsPage<YTItem>): List<Song> =
        collectItems(first)
            .filterIsInstance<SongItem>()
            .distinctBy { it.id }
            .take(MAX_SONGS)
            .map { it.toSong() }

    /** Follows an items continuation to the end, capped by pages and total size. */
    private suspend fun collectItems(first: ItemsPage<YTItem>): List<YTItem> {
        val items = mutableListOf<YTItem>()
        val seenTokens = mutableSetOf<String>()
        var page = first
        var pages = 1
        while (true) {
            items += page.items
            val continuation = page.continuation ?: break
            // YouTube sometimes repeats the last token instead of ending.
            if (!seenTokens.add(continuation.token)) break
            if (pages >= MAX_PAGES || items.size >= MAX_ITEMS) break
            page = YouTubeClientHolder.client.moreItems(continuation, setLogin = true)
            pages++
        }
        return items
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

        private const val LIKED_PLAYLIST_ID = "LM"
        private const val SPECIAL_PLAYLIST_PREFIX = "SE"
        private const val LIBRARY_SONGS_BROWSE_ID = "FEmusic_liked_videos"
        private const val LIBRARY_PLAYLISTS_BROWSE_ID = "FEmusic_liked_playlists"

        /** Paging caps: one sync reads at most this much before stopping. */
        private const val MAX_PAGES = 10
        private const val MAX_SONGS = 1000
        private const val MAX_ITEMS = 1000

        fun isYouTube(mediaId: String?): Boolean =
            mediaId != null && mediaId.startsWith(ID_PREFIX)

        fun videoIdOf(mediaId: String?): String? =
            mediaId?.takeIf(::isYouTube)?.removePrefix(ID_PREFIX)?.takeIf { it.isNotEmpty() }
    }
}
