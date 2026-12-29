package com.pixel.player.presentation.youtube

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixel.player.data.model.Song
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import timber.log.Timber
import javax.inject.Inject

/** A YouTube search, as the screen shows it. */
@Immutable
sealed interface YouTubeLoad<out T> {
    data object Idle : YouTubeLoad<Nothing>
    data object Loading : YouTubeLoad<Nothing>
    data class Ready<T>(val value: T) : YouTubeLoad<T>
    data object Failed : YouTubeLoad<Nothing>
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class YouTubeViewModel @Inject constructor(
    private val repository: YouTubeRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val refreshToken = MutableStateFlow(0)

    val query: StateFlow<String> = savedStateHandle.getStateFlow(KEY_QUERY, "")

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
                    emit(request { repository.searchSongs(text) })
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), YouTubeLoad.Idle)

    fun onQueryChange(text: String) {
        savedStateHandle[KEY_QUERY] = text
    }

    fun retry() {
        refreshToken.value++
    }

    private suspend fun request(block: suspend () -> List<Song>): YouTubeLoad<ImmutableList<Song>> = try {
        YouTubeLoad.Ready(block().toImmutableList())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.tag(TAG).w(e, "YouTube search failed")
        YouTubeLoad.Failed
    }

    private companion object {
        const val TAG = "YouTubeViewModel"
        const val KEY_QUERY = "youtube_query"
        const val STOP_TIMEOUT_MS = 5_000L
        const val SEARCH_DEBOUNCE_MS = 350L
        const val MIN_QUERY_LENGTH = 2
    }
}
