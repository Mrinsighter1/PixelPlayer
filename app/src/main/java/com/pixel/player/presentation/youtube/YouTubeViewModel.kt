package com.pixel.player.presentation.youtube

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixel.player.data.model.Song
import com.pixel.player.data.preferences.YouTubePreferencesRepository
import com.pixel.player.data.youtube.YouTubeAccountRepository
import com.pixel.player.data.youtube.YouTubeAccountState
import com.pixel.player.data.youtube.YouTubePlaylist
import com.pixel.player.data.youtube.YouTubeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** A YouTube load (search or synced list), as the screen shows it. */
@Immutable
sealed interface YouTubeLoad<out T> {
    data object Idle : YouTubeLoad<Nothing>
    data object Loading : YouTubeLoad<Nothing>
    data class Ready<T>(val value: T) : YouTubeLoad<T>
    data object Failed : YouTubeLoad<Nothing>
}

/** The YouTube screen's tabs: guest search plus the signed-in account's synced lists. */
enum class YouTubeTab {
    SEARCH,
    LIKED,
    LIBRARY,
    PLAYLISTS
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class YouTubeViewModel @Inject constructor(
    private val repository: YouTubeRepository,
    private val accountRepository: YouTubeAccountRepository,
    private val preferences: YouTubePreferencesRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val refreshToken = MutableStateFlow(0)

    val query: StateFlow<String> = savedStateHandle.getStateFlow(KEY_QUERY, "")

    val accountState: StateFlow<YouTubeAccountState> = accountRepository.accountState

    private val _selectedTab = MutableStateFlow(YouTubeTab.SEARCH)
    val selectedTab: StateFlow<YouTubeTab> = _selectedTab.asStateFlow()

    /** The playlist whose songs are open inside the Playlists tab, if any. */
    private val _openPlaylist = MutableStateFlow<YouTubePlaylist?>(null)
    val openPlaylist: StateFlow<YouTubePlaylist?> = _openPlaylist.asStateFlow()

    val syncLiked: StateFlow<Boolean> = preferences.syncLiked
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)
    val syncLibrary: StateFlow<Boolean> = preferences.syncLibrary
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)
    val syncPlaylists: StateFlow<Boolean> = preferences.syncPlaylists
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), true)

    /**
     * Video ids the account has liked, for the heart on song rows. Seeded from
     * the liked list once per connection/refresh (see init), then kept current
     * optimistically by [toggleLiked]. Empty while signed out.
     */
    private val _likedVideoIds = MutableStateFlow<Set<String>>(emptySet())
    val likedVideoIds: StateFlow<Set<String>> = _likedVideoIds.asStateFlow()

    // Bumped on every local like change, so a seed fetch that started before
    // the tap can't overwrite the optimistic state when it lands.
    private var likedMutationVersion = 0

    init {
        viewModelScope.launch {
            combine(accountState, syncLiked, refreshToken) { account, syncEnabled, refresh ->
                LikedSeedKey(account.canSync, account.accountEmail, syncEnabled, refresh)
            }
                .distinctUntilChanged()
                .collectLatest { key ->
                    when {
                        !key.canSync -> _likedVideoIds.value = emptySet()
                        // Sync off: no seed fetch; hearts still toggle optimistically.
                        !key.syncEnabled -> Unit
                        else -> {
                            val version = likedMutationVersion
                            try {
                                val ids = repository.likedSongs()
                                    .mapNotNull { it.youTubeVideoId }
                                    .toSet()
                                if (version == likedMutationVersion) {
                                    _likedVideoIds.value = ids
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Timber.tag(TAG).w(e, "YouTube liked seed failed")
                            }
                        }
                    }
                }
        }
    }

    /**
     * Songs matching the search text, searched as the user types (debounced, like Radio).
     * Idle while the text is too short; [retry] runs the same search again.
     */
    val searchResults: StateFlow<YouTubeLoad<ImmutableList<Song>>> =
        combine(
            refreshToken,
            query.debounce(SEARCH_DEBOUNCE_MS)
                .map { it.trim() }
                .distinctUntilChanged(),
        ) { _, text -> text }
            .transformLatest { text ->
                if (text.length < MIN_QUERY_LENGTH) {
                    emit(YouTubeLoad.Idle)
                } else {
                    emit(YouTubeLoad.Loading)
                    emit(request("search") { repository.searchSongs(text) })
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), YouTubeLoad.Idle)

    /** Liked songs, fetched when the Liked tab is selected and the account/toggle allow it. */
    val likedSongs: StateFlow<YouTubeLoad<ImmutableList<Song>>> = syncedSongs(
        tab = YouTubeTab.LIKED,
        syncEnabled = preferences.syncLiked,
        label = "liked songs",
    ) { repository.likedSongs() }

    /** Library songs, fetched when the Library tab is selected and the account/toggle allow it. */
    val librarySongs: StateFlow<YouTubeLoad<ImmutableList<Song>>> = syncedSongs(
        tab = YouTubeTab.LIBRARY,
        syncEnabled = preferences.syncLibrary,
        label = "library songs",
    ) { repository.librarySongs() }

    /** The account's playlists, fetched when the Playlists tab is selected. */
    val playlists: StateFlow<YouTubeLoad<ImmutableList<YouTubePlaylist>>> =
        combine(
            _selectedTab,
            accountState,
            preferences.syncPlaylists,
            refreshToken,
        ) { tab, account, syncEnabled, _ -> SyncGate(tab == YouTubeTab.PLAYLISTS, account, syncEnabled) }
            .transformLatest { gate ->
                if (!gate.canFetch) {
                    emit(YouTubeLoad.Idle)
                } else {
                    emit(YouTubeLoad.Loading)
                    emit(request("playlists") { repository.playlists() })
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), YouTubeLoad.Idle)

    /** Songs of the open playlist; Idle while no playlist is open. */
    val playlistSongs: StateFlow<YouTubeLoad<ImmutableList<Song>>> =
        combine(
            _openPlaylist,
            accountState,
            preferences.syncPlaylists,
            refreshToken,
        ) { playlist, account, syncEnabled, _ ->
            PlaylistGate(playlist, account, syncEnabled)
        }
            .transformLatest { gate ->
                val playlist = gate.playlist
                if (playlist == null || !gate.account.canSync || !gate.syncEnabled) {
                    emit(YouTubeLoad.Idle)
                } else {
                    emit(YouTubeLoad.Loading)
                    emit(request("playlist songs") { repository.playlistSongs(playlist.id) })
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), YouTubeLoad.Idle)

    fun onQueryChange(text: String) {
        savedStateHandle[KEY_QUERY] = text
    }

    fun selectTab(tab: YouTubeTab) {
        if (tab != YouTubeTab.PLAYLISTS) _openPlaylist.value = null
        _selectedTab.value = tab
    }

    fun openPlaylist(playlist: YouTubePlaylist) {
        _openPlaylist.value = playlist
    }

    fun closePlaylist() {
        _openPlaylist.value = null
    }

    /** Re-runs whichever load is on screen (search or the selected synced tab). */
    fun retry() {
        refreshToken.value++
    }

    /**
     * Likes/unlikes [song] on the account. The heart flips at once and flips
     * back if YouTube rejects the write (unless the user already tapped again).
     */
    fun toggleLiked(song: Song) {
        val videoId = song.youTubeVideoId ?: return
        if (!accountState.value.canSync) return
        val liked = videoId !in _likedVideoIds.value
        likedMutationVersion++
        _likedVideoIds.value =
            if (liked) _likedVideoIds.value + videoId else _likedVideoIds.value - videoId
        viewModelScope.launch {
            if (!repository.setLiked(videoId, liked) &&
                (videoId in _likedVideoIds.value) == liked
            ) {
                likedMutationVersion++
                _likedVideoIds.value =
                    if (liked) _likedVideoIds.value - videoId else _likedVideoIds.value + videoId
            }
        }
    }

    private fun syncedSongs(
        tab: YouTubeTab,
        syncEnabled: kotlinx.coroutines.flow.Flow<Boolean>,
        label: String,
        fetch: suspend () -> List<Song>,
    ): StateFlow<YouTubeLoad<ImmutableList<Song>>> =
        combine(
            _selectedTab,
            accountState,
            syncEnabled,
            refreshToken,
        ) { selected, account, enabled, _ -> SyncGate(selected == tab, account, enabled) }
            .transformLatest { gate ->
                if (!gate.canFetch) {
                    emit(YouTubeLoad.Idle)
                } else {
                    emit(YouTubeLoad.Loading)
                    emit(request(label, fetch))
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), YouTubeLoad.Idle)

    private suspend fun <T> request(
        label: String,
        block: suspend () -> List<T>,
    ): YouTubeLoad<ImmutableList<T>> = try {
        YouTubeLoad.Ready(block().toImmutableList())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.tag(TAG).w(e, "YouTube %s failed", label)
        YouTubeLoad.Failed
    }

    /** Whether a synced tab may fetch right now: selected, signed in, and its toggle on. */
    private data class SyncGate(
        val isSelected: Boolean,
        val account: YouTubeAccountState,
        val syncEnabled: Boolean,
    ) {
        val canFetch: Boolean get() = isSelected && account.canSync && syncEnabled
    }

    /** One liked-seed fetch per distinct key: connection, account, toggle, refresh. */
    private data class LikedSeedKey(
        val canSync: Boolean,
        val accountEmail: String?,
        val syncEnabled: Boolean,
        val refresh: Int,
    )

    private data class PlaylistGate(
        val playlist: YouTubePlaylist?,
        val account: YouTubeAccountState,
        val syncEnabled: Boolean,
    )

    private companion object {
        const val TAG = "YouTubeViewModel"
        const val KEY_QUERY = "youtube_query"
        const val STOP_TIMEOUT_MS = 5_000L
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MIN_QUERY_LENGTH = 2
    }
}

/** Signed in with a session YouTube still accepts. */
private val YouTubeAccountState.canSync: Boolean
    get() = isConnected && !needsReauth
