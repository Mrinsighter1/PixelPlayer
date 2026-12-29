package com.pixel.player.data.youtube

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A playable stream for one YouTube video. [url] is signed and expires at
 * [expiresAtMs]; never log it. [profileId] names the client profile that
 * produced it, so a dead URL can be retried through a different client.
 */
data class ResolvedYouTubeStream(
    val url: String,
    val headers: Map<String, String>,
    val expiresAtMs: Long,
    val profileId: String?,
    /** Format id of the stream; downloads name their variant after it. */
    val itag: Int = 0,
    val mimeType: String? = null,
    val contentLengthBytes: Long? = null,
) {
    // Signed URLs are secrets; keep them out of logs and crash reports.
    override fun toString(): String =
        "ResolvedYouTubeStream(profileId=$profileId, expiresAtMs=$expiresAtMs, headers=${headers.keys})"
}

/**
 * Turns a videoId into a playable audio URL at play time, Mochy-style:
 * InnerTubeX walks YouTube clients, solves the player cipher and picks the
 * format; we cache the signed URL until it expires and hand it to the
 * player. When playback fails (typically HTTP 403 on an expired or rejected
 * URL) the player calls [invalidate] and resolves again, and the client
 * profile that produced the bad URL is excluded on the retry.
 */
@Singleton
class YouTubeStreamResolver @Inject constructor(
    private val accountRepository: YouTubeAccountRepository,
) {

    private val cache = ConcurrentHashMap<String, ResolvedYouTubeStream>()
    private val lastProfileByVideo = ConcurrentHashMap<String, String>()
    private val excludedByVideo = ConcurrentHashMap<String, MutableSet<String>>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun resolve(videoId: String): ResolvedYouTubeStream {
        freshCached(videoId)?.let { return it }
        // Single-flight per video: queue preload and playback asking at the
        // same time share one extraction instead of racing two.
        val lock = locks.getOrPut(videoId) { Mutex() }
        return lock.withLock {
            freshCached(videoId)?.let { return@withLock it }
            extract(videoId)
        }
    }

    /**
     * Drops the cached URL for [videoId] after a playback failure and
     * remembers which client profile produced it, so the next [resolve]
     * excludes that profile and walks to a different client.
     */
    fun invalidate(videoId: String) {
        cache.remove(videoId)
        val profileId = lastProfileByVideo[videoId] ?: return
        excludedByVideo.getOrPut(videoId) { ConcurrentHashMap.newKeySet() }.add(profileId)
    }

    /**
     * Drops the cached URL without blaming its client profile, so the next
     * [resolve] extracts a fresh one. Downloads use this: a URL cached for
     * playback may expire during a long download, but its profile did
     * nothing wrong, and excluding profiles on every download would
     * eventually exclude them all.
     */
    fun refresh(videoId: String) {
        cache.remove(videoId)
    }

    private fun freshCached(videoId: String): ResolvedYouTubeStream? =
        cache[videoId]?.takeIf { it.expiresAtMs - EXPIRY_MARGIN_MS > System.currentTimeMillis() }

    private suspend fun extract(videoId: String): ResolvedYouTubeStream {
        // Signed-in extraction when an account is connected; guest otherwise.
        accountRepository.ensureSessionApplied()
        YouTubeClientHolder.prewarmOnce()
        val excluded = excludedByVideo[videoId]?.toSet() ?: emptySet()
        val stream = YouTubeClientHolder.extractor.extract(
            videoId = videoId,
            // Direct/HLS only: the player has no SABR source yet.
            hints = ContentHints(wantVideo = false)
                .withStreamCapabilities(allowSabr = false),
            excludedClients = excluded,
            audioQuality = AudioQuality.HIGH,
        ) ?: throw IOException("YouTube returned no playable stream for this song")

        if (stream.sabrBootstrap != null) {
            throw IOException("YouTube only offered a SABR stream, which this player cannot play yet")
        }

        val isHls = stream.mimeType?.contains("mpegurl", ignoreCase = true) == true
        val resolved = ResolvedYouTubeStream(
            url = stream.audioUrl,
            headers = if (isHls) emptyMap() else stream.headers,
            expiresAtMs = stream.expiresAt?.toEpochMilliseconds()
                ?: (System.currentTimeMillis() + DEFAULT_EXPIRY_MS),
            profileId = stream.profileId,
            itag = stream.itag,
            mimeType = stream.mimeType,
            contentLengthBytes = stream.contentLengthBytes,
        )
        cache[videoId] = resolved
        lastProfileByVideo[videoId] = stream.profileId
        return resolved
    }

    private companion object {
        /** Re-resolve a little early rather than handing out a dying URL. */
        const val EXPIRY_MARGIN_MS = 60_000L

        /** Used only when extraction reports no expiry; signed URLs live ~6h. */
        const val DEFAULT_EXPIRY_MS = 5 * 60 * 60 * 1000L
    }
}
