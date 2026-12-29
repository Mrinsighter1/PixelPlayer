package com.pixel.player.presentation.viewmodel

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixel.player.data.model.Song
import com.pixel.player.data.youtube.YouTubeRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * The YouTube Music section of the main search. [query] is the text these
 * songs answer, so rows from a search the user has already typed past are
 * never shown under the new text. A failed search is just an empty, finished
 * one: the section hides and the local results carry on as if YouTube were
 * not there.
 */
@Immutable
data class YouTubeMainSearchState(
    val query: String = "",
    val isLoading: Boolean = false,
    val songs: ImmutableList<Song> = persistentListOf(),
) {
    val isVisible: Boolean get() = isLoading || songs.isNotEmpty()
}

/**
 * Runs the main search's YouTube Music query alongside the local one, on the
 * same typing debounce. Kept apart from [SearchStateHolder] so a slow or
 * failed YouTube answer can never delay or blank the library results. The
 * repository applies the signed-in session itself, so results are the
 * account's when signed in and a guest's otherwise.
 */
@HiltViewModel
@OptIn(FlowPreview::class)
class YouTubeMainSearchViewModel @Inject constructor(
    private val repository: YouTubeRepository,
) : ViewModel() {

    private data class Request(
        val query: String,
        val enabled: Boolean,
        // A filter change re-runs a query the user already finished typing,
        // so it skips the typing debounce, like the local search.
        val immediate: Boolean,
    )

    private val _state = MutableStateFlow(YouTubeMainSearchState())
    val state = _state.asStateFlow()

    private val requests = MutableSharedFlow<Request>(
        replay = 1,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    // The last query YouTube actually answered, so switching between the All
    // and Songs chips (or away to Albums and back) does not fetch the same
    // songs twice. A failed query is not remembered, so coming back to it
    // tries again.
    private var answeredQuery: String? = null
    private var answeredSongs: ImmutableList<Song> = persistentListOf()

    init {
        viewModelScope.launch {
            requests
                .debounce { request -> if (request.immediate) 0L else SEARCH_DEBOUNCE_MS }
                .collectLatest { request ->
                    val query = request.query.trim()
                    if (!request.enabled || query.length < MIN_QUERY_LENGTH) {
                        _state.value = YouTubeMainSearchState()
                        return@collectLatest
                    }
                    if (query == answeredQuery) {
                        _state.value = YouTubeMainSearchState(query = query, songs = answeredSongs)
                        return@collectLatest
                    }
                    _state.value = YouTubeMainSearchState(query = query, isLoading = true)
                    try {
                        val songs = repository.searchSongs(query)
                            .take(MAX_SONGS)
                            .toImmutableList()
                        answeredQuery = query
                        answeredSongs = songs
                        _state.value = YouTubeMainSearchState(query = query, songs = songs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Silent by design: no error row in the main search.
                        Timber.w(e, "YouTube Music main search failed")
                        answeredQuery = null
                        _state.value = YouTubeMainSearchState(query = query)
                    }
                }
        }
    }

    /**
     * Follows the main search field. [enabled] is false on the filter chips
     * YouTube songs do not belong under (Albums, Artists, Playlists, Lyrics),
     * which hides the section without touching the local results.
     */
    fun onSearchChanged(query: String, enabled: Boolean, immediate: Boolean = false) {
        requests.tryEmit(Request(query = query, enabled = enabled, immediate = immediate))
    }

    private companion object {
        /** Same typing pause as the local search in [SearchStateHolder]. */
        const val SEARCH_DEBOUNCE_MS = 300L
        const val MIN_QUERY_LENGTH = 2
        const val MAX_SONGS = 20
    }
}
