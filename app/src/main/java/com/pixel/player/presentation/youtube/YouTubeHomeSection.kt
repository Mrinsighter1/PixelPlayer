package com.pixel.player.presentation.youtube

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.size.Size
import com.pixel.player.R
import com.pixel.player.data.model.Song
import com.pixel.player.data.preferences.YouTubePreferencesRepository
import com.pixel.player.data.youtube.YouTubeAccountRepository
import com.pixel.player.data.youtube.YouTubeAccountState
import com.pixel.player.data.youtube.YouTubePlaylist
import com.pixel.player.data.youtube.YouTubeRepository
import com.pixel.player.presentation.components.AppModalBottomSheet
import com.pixel.player.presentation.components.SmartImage
import com.pixel.player.presentation.components.rememberModalSheetState
import com.pixel.player.presentation.viewmodel.PlayerViewModel
import com.pixel.player.presentation.youtube.auth.YouTubeLoginActivity
import com.pixel.player.utils.artistLabel
import com.pixel.player.utils.titleLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * YouTube Music on Home and in the Library playlists tab.
 *
 * The shelves mirror the signed-in account live (liked songs, saved
 * playlists) in PixelPlayer's own card style; nothing is copied into the
 * local library. Loading waits a beat after the screen appears and any
 * failure simply hides the shelf, so Home never waits on YouTube.
 */
data class YouTubeHomeState(
    val account: YouTubeAccountState = YouTubeAccountState(),
    val syncLiked: Boolean = true,
    val syncPlaylists: Boolean = true,
    /** Null while the first load is still out; empty hides the shelf. */
    val likedSongs: ImmutableList<Song>? = null,
    val playlists: ImmutableList<YouTubePlaylist>? = null,
    val openPlaylist: YouTubePlaylist? = null,
    val playlistSongs: ImmutableList<Song>? = null,
    val playlistFailed: Boolean = false,
) {
    val signedIn: Boolean get() = account.isConnected && !account.needsReauth

    /** Whether Home should give the YouTube shelves an item at all. */
    val showsOnHome: Boolean
        get() = !signedIn ||
            (syncLiked && !likedSongs.isNullOrEmpty()) ||
            (syncPlaylists && !playlists.isNullOrEmpty())

    /** Whether the Library playlists tab shows the YouTube section. */
    val showsInLibraryPlaylists: Boolean
        get() = signedIn && syncPlaylists && !playlists.isNullOrEmpty()
}

@HiltViewModel
class YouTubeHomeViewModel @Inject constructor(
    private val repository: YouTubeRepository,
    accountRepository: YouTubeAccountRepository,
    preferences: YouTubePreferencesRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(YouTubeHomeState())
    val state: StateFlow<YouTubeHomeState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                accountRepository.accountState,
                preferences.syncLiked,
                preferences.syncPlaylists,
            ) { account, syncLiked, syncPlaylists ->
                Triple(account, syncLiked, syncPlaylists)
            }
                .distinctUntilChanged()
                .collect { (account, syncLiked, syncPlaylists) ->
                    _state.update {
                        it.copy(account = account, syncLiked = syncLiked, syncPlaylists = syncPlaylists)
                    }
                    if (account.isConnected && !account.needsReauth) {
                        load(syncLiked, syncPlaylists)
                    } else {
                        _state.update {
                            it.copy(likedSongs = null, playlists = null, openPlaylist = null)
                        }
                    }
                }
        }
    }

    private suspend fun load(syncLiked: Boolean, syncPlaylists: Boolean) {
        // Let Home draw its own sections first; YouTube fills in behind them.
        delay(LOAD_DELAY_MILLIS)
        coroutineScope {
            val liked = async {
                if (!syncLiked) {
                    persistentListOf()
                } else {
                    runCatching { repository.likedSongs().take(MAX_LIKED_SHELF_SONGS) }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrElse {
                            Timber.w(it, "YouTube home liked load failed")
                            emptyList()
                        }
                        .toImmutableList()
                }
            }
            val playlists = async {
                if (!syncPlaylists) {
                    persistentListOf()
                } else {
                    runCatching { repository.playlists() }
                        .onFailure { if (it is CancellationException) throw it }
                        .getOrElse {
                            Timber.w(it, "YouTube home playlists load failed")
                            emptyList()
                        }
                        .toImmutableList()
                }
            }
            val likedSongs = liked.await()
            val playlistList = playlists.await()
            _state.update { it.copy(likedSongs = likedSongs, playlists = playlistList) }
        }
    }

    fun openPlaylist(playlist: YouTubePlaylist) {
        _state.update {
            it.copy(openPlaylist = playlist, playlistSongs = null, playlistFailed = false)
        }
        viewModelScope.launch {
            val songs = runCatching { repository.playlistSongs(playlist.id) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrElse {
                    Timber.w(it, "YouTube home playlist load failed")
                    null
                }
            // A newer tap (or a dismiss) wins over this load.
            _state.update { current ->
                if (current.openPlaylist?.id != playlist.id) {
                    current
                } else {
                    current.copy(
                        playlistSongs = songs?.toImmutableList(),
                        playlistFailed = songs == null,
                    )
                }
            }
        }
    }

    fun closePlaylist() {
        _state.update {
            it.copy(openPlaylist = null, playlistSongs = null, playlistFailed = false)
        }
    }

    private companion object {
        const val LOAD_DELAY_MILLIS = 500L

        /** The shelf is a preview; the full list lives on the YouTube screen. */
        const val MAX_LIKED_SHELF_SONGS = 30
    }
}

/**
 * Home's YouTube Music shelves: a sign-in card when signed out, otherwise the
 * liked shelf and the saved-playlists shelf (each honoring its sync toggle,
 * each hidden while loading, empty, or failed).
 */
@Composable
fun YouTubeHomeSections(
    playerViewModel: PlayerViewModel,
    onOpenYouTube: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: YouTubeHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val onSignIn = remember(context) {
        {
            runCatching {
                context.startActivity(Intent(context, YouTubeLoginActivity::class.java))
            }
            Unit
        }
    }

    val likedSongs = state.likedSongs?.takeIf { state.syncLiked && it.isNotEmpty() }
    val playlists = state.playlists?.takeIf { state.syncPlaylists && it.isNotEmpty() }
    if (state.signedIn && likedSongs == null && playlists == null) {
        // Still loading, toggled off, empty, or failed: take no space on Home.
        YouTubePlaylistSheet(state = state, playerViewModel = playerViewModel, viewModel = viewModel)
        return
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(24.dp)) {
        if (!state.signedIn) {
            YouTubeSignInCard(
                needsReauth = state.account.needsReauth,
                onSignIn = onSignIn,
            )
        } else {
            likedSongs?.let { songs ->
                YouTubeLikedShelf(
                    songs = songs,
                    playerViewModel = playerViewModel,
                    onOpenYouTube = onOpenYouTube,
                )
            }
            playlists?.let { savedPlaylists ->
                YouTubePlaylistsShelf(
                    playlists = savedPlaylists,
                    onOpenPlaylist = viewModel::openPlaylist,
                    onOpenYouTube = onOpenYouTube,
                )
            }
        }
    }

    YouTubePlaylistSheet(state = state, playerViewModel = playerViewModel, viewModel = viewModel)
}

/**
 * The Library playlists tab's YouTube section: saved YT playlists under the
 * local ones. Silent when signed out, toggled off, empty, or failed — the
 * sign-in prompt lives on Home and the YouTube screen, not here.
 */
@Composable
fun YouTubePlaylistsLibrarySection(
    playerViewModel: PlayerViewModel,
    modifier: Modifier = Modifier,
    viewModel: YouTubeHomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (!state.signedIn || !state.syncPlaylists) return
    val playlists = state.playlists?.takeIf { it.isNotEmpty() } ?: return

    Column(modifier = modifier) {
        YouTubePlaylistsShelf(
            playlists = playlists,
            onOpenPlaylist = viewModel::openPlaylist,
            onOpenYouTube = null,
        )
    }

    YouTubePlaylistSheet(state = state, playerViewModel = playerViewModel, viewModel = viewModel)
}

@Composable
private fun YouTubeSignInCard(needsReauth: Boolean, onSignIn: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
        elevation = CardDefaults.cardElevation(0.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.padding(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SmartDisplay,
                    contentDescription = null,
                    tint = colors.onSecondaryContainer,
                    modifier = Modifier.size(28.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.youtube_home_sign_in_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(
                        if (needsReauth) {
                            R.string.youtube_home_sign_in_again_subtitle
                        } else {
                            R.string.youtube_home_sign_in_subtitle
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = onSignIn) {
                Text(stringResource(R.string.youtube_sign_in))
            }
        }
    }
}

@Composable
private fun YouTubeSectionHeader(title: String, onOpenYouTube: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.padding(start = 6.dp),
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onOpenYouTube != null) {
            IconButton(onClick = onOpenYouTube, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = stringResource(R.string.youtube_home_open_youtube),
                )
            }
        }
    }
}

@Composable
private fun YouTubeLikedShelf(
    songs: ImmutableList<Song>,
    playerViewModel: PlayerViewModel,
    onOpenYouTube: () -> Unit,
) {
    val currentSongId by remember(playerViewModel) {
        playerViewModel.stablePlayerState
            .map { it.currentSong?.id }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    val queueName = stringResource(R.string.youtube_home_liked_title)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        YouTubeSectionHeader(
            title = stringResource(R.string.youtube_home_liked_title),
            onOpenYouTube = onOpenYouTube,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                YouTubeShelfCard(
                    artworkUrl = song.albumArtUriString,
                    title = titleLabel(song.title),
                    subtitle = artistLabel(song.displayArtist),
                    isCurrent = song.id == currentSongId,
                    onClick = {
                        playerViewModel.resumeQueue(
                            songs = songs,
                            startIndex = index,
                            positionMs = 0L,
                            queueName = queueName,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun YouTubePlaylistsShelf(
    playlists: ImmutableList<YouTubePlaylist>,
    onOpenPlaylist: (YouTubePlaylist) -> Unit,
    onOpenYouTube: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        YouTubeSectionHeader(
            title = stringResource(R.string.youtube_home_playlists_title),
            onOpenYouTube = onOpenYouTube,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(playlists, key = { it.id }) { playlist ->
                YouTubeShelfCard(
                    artworkUrl = playlist.thumbnail,
                    title = playlist.title,
                    subtitle = playlist.songCountText?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.youtube_home_playlists_title),
                    isCurrent = false,
                    onClick = { onOpenPlaylist(playlist) },
                )
            }
        }
    }
}

/** One shelf card, sized and styled like Home's Recently Added cards. */
@Composable
private fun YouTubeShelfCard(
    artworkUrl: String?,
    title: String,
    subtitle: String,
    isCurrent: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .width(136.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(4.dp),
    ) {
        Box {
            SmartImage(
                model = artworkUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(128.dp)
                    .clip(RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                contentScale = ContentScale.Crop,
                targetSize = Size(320, 320),
            )
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.secondaryContainer)
                        .padding(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = colors.onSecondaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = if (isCurrent) colors.primary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A saved playlist's songs in a bottom sheet. There is no route into the
 * YouTube screen's playlist view yet, so Home and Library open playlists
 * here; tapping a song plays the playlist as the queue.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun YouTubePlaylistSheet(
    state: YouTubeHomeState,
    playerViewModel: PlayerViewModel,
    viewModel: YouTubeHomeViewModel,
) {
    val playlist = state.openPlaylist ?: return
    val currentSongId by remember(playerViewModel) {
        playerViewModel.stablePlayerState
            .map { it.currentSong?.id }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)

    AppModalBottomSheet(
        onDismissRequest = viewModel::closePlaylist,
        sheetState = rememberModalSheetState(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmartImage(
                model = playlist.thumbnail,
                contentDescription = null,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp)),
                shape = RoundedCornerShape(14.dp),
                contentScale = ContentScale.Crop,
                targetSize = Size(320, 320),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = playlist.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                playlist.songCountText?.takeIf { it.isNotBlank() }?.let { countText ->
                    Text(
                        text = countText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val songs = state.playlistSongs
            if (!songs.isNullOrEmpty()) {
                Button(
                    onClick = {
                        playerViewModel.resumeQueue(
                            songs = songs,
                            startIndex = 0,
                            positionMs = 0L,
                            queueName = playlist.title,
                        )
                    },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.youtube_home_play_all))
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        when {
            state.playlistFailed -> SheetMessage(
                stringResource(R.string.youtube_home_playlist_error)
            )
            state.playlistSongs == null -> Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LoadingIndicator(modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.youtube_home_playlist_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            state.playlistSongs.isEmpty() -> SheetMessage(
                stringResource(R.string.youtube_home_playlist_empty)
            )
            else -> {
                val songs = state.playlistSongs
                LazyColumn(
                    modifier = Modifier.heightIn(max = 520.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(songs, key = { _, song -> song.id }) { index, song ->
                        YouTubeSheetSongRow(
                            song = song,
                            isCurrent = song.id == currentSongId,
                            onPlay = {
                                playerViewModel.resumeQueue(
                                    songs = songs,
                                    startIndex = index,
                                    positionMs = 0L,
                                    queueName = playlist.title,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetMessage(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
    )
}

@Composable
private fun YouTubeSheetSongRow(song: Song, isCurrent: Boolean, onPlay: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.youtube_action_play),
                onClick = onPlay,
            ),
        color = if (isCurrent) colors.secondaryContainer else colors.surfaceContainerLow,
        contentColor = if (isCurrent) colors.onSecondaryContainer else colors.onSurface,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 64.dp)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmartImage(
                model = song.albumArtUriString,
                contentDescription = null,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(12.dp)),
                shape = RoundedCornerShape(12.dp),
                contentScale = ContentScale.Crop,
                targetSize = Size(320, 320),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = titleLabel(song.title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = artistLabel(song.displayArtist),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isCurrent) colors.onSecondaryContainer else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (isCurrent) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}
