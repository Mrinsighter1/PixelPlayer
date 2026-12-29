package com.pixel.player.data.youtube

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one InnerTube session for the whole app, shared by search and stream
 * extraction so visitor data, client health and the compiled player cipher
 * are learned once and reused (the same shape Mochy uses: one backend,
 * resolved lazily at play time).
 *
 * Everything is created on first use, never at app startup: the first search
 * or play pays the warm-up, and users who never open YouTube never load it.
 *
 * No PO-token provider is plugged in yet. InnerTubeX treats token minting as
 * host-owned; without one it walks the guest clients that do not need a
 * token. A WebView/BotGuard provider can be passed to [InnerTubeExtractor]
 * here later without touching callers.
 */
internal object YouTubeClientHolder {

    private val httpClient: HttpClient by lazy { HttpClient(OkHttp) }

    val client: InnerTube by lazy { InnerTube(httpClient = httpClient) }

    val extractor: InnerTubeExtractor by lazy {
        val configStore = RemotePlayerConfigStore(
            httpClient = client.httpClient,
            repository = PlayerConfigRepository.disabled(),
        )
        val cipher = YouTubeCipherService(client.httpClient, configStore)
        InnerTubeExtractor(
            configParser = YtConfigParserImpl(
                client.httpClient,
                client,
                configStore,
                cipherService = cipher,
            ),
            cipherService = cipher,
            innerTube = client,
        )
    }

    private val prewarmMutex = Mutex()

    @Volatile
    private var prewarmed = false

    /**
     * Warms visitor data and the player cipher once. Best-effort: a failed
     * prewarm must not fail the search or play that triggered it, and the
     * next call retries.
     */
    suspend fun prewarmOnce() {
        if (prewarmed) return
        prewarmMutex.withLock {
            if (prewarmed) return
            try {
                extractor.prewarm()
                prewarmed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left unwarmed on purpose; extraction still works cold.
            }
        }
    }
}
