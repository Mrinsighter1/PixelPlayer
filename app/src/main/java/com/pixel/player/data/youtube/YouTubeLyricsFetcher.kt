package com.pixel.player.data.youtube

import com.metrolist.innertubex.pages.lyrics
import com.metrolist.innertubex.pages.syncedLyrics
import com.metrolist.innertubex.pages.watchQueue
import com.pixel.player.data.model.Lyrics
import com.pixel.player.data.model.SyncedLine
import com.pixel.player.utils.EmbeddedLyricsInspector
import com.pixel.player.utils.LyricsUtils
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Lyrics for a YouTube song, from YouTube Music itself: the line-timed lyrics
 * only the iOS client is served, else the plain text. One watch-queue request
 * finds the lyrics page, so both kinds cost the same lookup.
 *
 * Works signed out; a signed-in session is applied first so the request
 * carries the account like search and playback do. Null means YouTube has no
 * lyrics for the song (or the request failed) — the caller falls through to
 * its next source, such as LRCLIB.
 */
@Singleton
class YouTubeLyricsFetcher @Inject constructor(
    private val accountRepository: YouTubeAccountRepository,
) {

    suspend fun lyrics(videoId: String): Lyrics? {
        accountRepository.ensureSessionApplied()
        val client = YouTubeClientHolder.client
        val browseId = client.watchQueue(videoId = videoId).lyricsBrowseId ?: return null

        // A failed timed-lyrics request must not lose the plain text.
        val synced = try {
            client.syncedLyrics(browseId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w("YouTube synced lyrics unavailable: %s", e.message)
            null
        }
        synced?.lines
            ?.filter { it.text.isNotBlank() }
            ?.sortedBy { it.startMillis }
            ?.takeIf { it.isNotEmpty() }
            ?.let { lines ->
                // Read back through the LRC parser, like server lyrics, so the
                // lines get the same translation/backing-vocal handling.
                val parsed = LyricsUtils.parseLyrics(
                    LyricsUtils.toEnhancedLrc(
                        lines.map { line ->
                            SyncedLine(
                                time = line.startMillis.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                                line = line.text.trim(),
                            )
                        }
                    )
                )
                if (!parsed.synced.isNullOrEmpty()) return parsed
            }

        val text = client.lyrics(browseId)?.text ?: return null
        if (text.isBlank() || EmbeddedLyricsInspector.isUnreadablePayload(text)) return null
        return LyricsUtils.parseLyrics(text)
            .takeIf { !it.synced.isNullOrEmpty() || it.plain.orEmpty().any(String::isNotBlank) }
    }

    private companion object {
        const val TAG = "YouTubeLyrics"
    }
}
