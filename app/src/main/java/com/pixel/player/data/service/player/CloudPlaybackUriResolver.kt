package com.pixel.player.data.service.player

import java.util.Locale

private val CANONICAL_CLOUD_SCHEMES = setOf("navidrome", "jellyfin", "youtube")

/**
 * Keeps queue and persisted snapshot URIs independent from process-local proxy ports and from
 * app-private downloads which can be removed while an item is still queued.
 */
internal fun selectCanonicalCloudPlaybackUri(
    playerUri: String?,
    originalContentUri: String?,
): String? = originalContentUri
    ?.takeIf(::isCanonicalCloudPlaybackUri)
    ?: playerUri

internal fun isCanonicalCloudPlaybackUri(uri: String?): Boolean {
    if (uri.isNullOrBlank()) return false
    val separator = uri.indexOf(':')
    if (separator <= 0) return false
    return uri.substring(0, separator).lowercase(Locale.ROOT) in CANONICAL_CLOUD_SCHEMES
}

/** The video id of a `youtube://<videoId>` playback URI, or null for any other URI. */
internal fun youTubeVideoIdOf(uri: String?): String? {
    if (uri.isNullOrBlank()) return null
    val prefix = "youtube://"
    if (!uri.startsWith(prefix, ignoreCase = true)) return null
    // Not Uri.host: video ids may contain '_' and '-', which host parsing is not relied on for.
    return uri.substring(prefix.length).substringBefore('/').substringBefore('?')
        .takeIf { it.isNotBlank() }
}
