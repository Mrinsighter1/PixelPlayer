package com.pixel.player.presentation.youtube

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.pixel.player.R
import com.pixel.player.data.model.Song
import com.pixel.player.data.offline.OfflineDownload
import com.pixel.player.data.offline.OfflineDownloadStatus
import com.pixel.player.data.youtube.YouTubePlaylist
import com.pixel.player.presentation.components.CloudDownloadToasts
import com.pixel.player.presentation.components.CollapsibleTopBarScreen
import com.pixel.player.presentation.components.MiniPlayerHeight
import com.pixel.player.presentation.components.screenContentPadding
import com.pixel.player.presentation.navigation.Screen
import com.pixel.player.presentation.navigation.rememberBackAction
import com.pixel.player.presentation.viewmodel.CloudDownloadsViewModel
import com.pixel.player.presentation.viewmodel.PlayerViewModel
import com.pixel.player.presentation.youtube.auth.YouTubeLoginActivity
import com.pixel.player.utils.formatDuration
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * YouTube Music: search songs as a guest, or sign in and play the account's liked
 * songs, library and playlists. Tapping a song plays it with the rest of its list
 * as the queue.
 */
@Composable
fun YouTubeScreen(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    viewModel: YouTubeViewModel = hiltViewModel(),
    downloadsViewModel: CloudDownloadsViewModel = hiltViewModel(),
) {
    CloudDownloadToasts(downloadsViewModel)
    val context = LocalContext.current
    val query by viewModel.query.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val account by viewModel.accountState.collectAsStateWithLifecycle()
    val syncLiked by viewModel.syncLiked.collectAsStateWithLifecycle()
    val syncLibrary by viewModel.syncLibrary.collectAsStateWithLifecycle()
    val syncPlaylists by viewModel.syncPlaylists.collectAsStateWithLifecycle()
    val likedSongs by viewModel.likedSongs.collectAsStateWithLifecycle()
    val librarySongs by viewModel.librarySongs.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val openPlaylist by viewModel.openPlaylist.collectAsStateWithLifecycle()
    val playlistSongs by viewModel.playlistSongs.collectAsStateWithLifecycle()
    val likedVideoIds by viewModel.likedVideoIds.collectAsStateWithLifecycle()
    val currentSongId by remember(playerViewModel) {
        playerViewModel.stablePlayerState
            .map { it.currentSong?.id }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)

    val queueName = stringResource(R.string.youtube_title)
    val play: (ImmutableList<Song>, Int) -> Unit = remember(playerViewModel, queueName) {
        { songs, index ->
            playerViewModel.resumeQueue(
                songs = songs,
                startIndex = index,
                positionMs = 0L,
                queueName = queueName,
            )
        }
    }
    val onSignIn: () -> Unit = remember(context) {
        {
            runCatching {
                context.startActivity(Intent(context, YouTubeLoginActivity::class.java))
            }
            Unit
        }
    }
    val signedIn = account.isConnected && !account.needsReauth
    // Hearts only while signed in; null hides them on the rows.
    val onToggleLiked: ((Song) -> Unit)? = if (signedIn) viewModel::toggleLiked else null

    // Downloads ride the cloud download queue, same as server songs.
    val downloadsState by downloadsViewModel.uiState.collectAsStateWithLifecycle()
    val downloadsByUri = remember(downloadsState) {
        (downloadsState.completed + downloadsState.active + downloadsState.failed)
            .associateBy(OfflineDownload::sourceUri)
    }
    val onToggleDownload: (Song) -> Unit = remember(downloadsByUri, downloadsViewModel) {
        { song ->
            val download = downloadsByUri[song.contentUriString]
            when (download?.status) {
                // Queued/downloading tap cancels; downloaded tap removes the file,
                // matching the song menu's download action.
                OfflineDownloadStatus.QUEUED,
                OfflineDownloadStatus.DOWNLOADING,
                OfflineDownloadStatus.COMPLETE -> downloadsViewModel.remove(download)
                OfflineDownloadStatus.FAILED, null ->
                    downloadsViewModel.downloadSelected(listOf(song))
            }
        }
    }
    val onDownloadAll: (ImmutableList<Song>) -> Unit = remember(downloadsViewModel) {
        { songs -> downloadsViewModel.downloadSelected(songs) }
    }

    BackHandler(enabled = openPlaylist != null) { viewModel.closePlaylist() }

    val lazyListState = rememberLazyListState()
    val bottomPadding = MiniPlayerHeight +
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp

    CollapsibleTopBarScreen(
        title = stringResource(R.string.youtube_title),
        onBackClick = rememberBackAction(navController),
        lazyListState = lazyListState,
        actions = {
            IconButton(
                onClick = { navController.navigate(Screen.CloudDownloads.createRoute()) },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    Icons.Rounded.Download,
                    contentDescription = stringResource(R.string.youtube_open_downloads),
                )
            }
        },
    ) { topBar ->
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = screenContentPadding(topBar = topBar, top = 8.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "subtitle", contentType = "subtitle") {
                Text(
                    text = stringResource(R.string.youtube_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .animateItem(fadeInSpec = null, fadeOutSpec = null)
                        .padding(horizontal = 28.dp),
                )
            }
            item(key = "tabs", contentType = "tabs") {
                YouTubeTabRow(
                    selectedTab = selectedTab,
                    onSelect = { tab ->
                        // Tapping the current tab again refreshes its list.
                        if (tab == selectedTab) viewModel.retry() else viewModel.selectTab(tab)
                    },
                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                )
            }

            when (selectedTab) {
                YouTubeTab.SEARCH -> {
                    item(key = "search", contentType = "search") {
                        YouTubeSearchField(
                            query = query,
                            onQueryChange = viewModel::onQueryChange,
                            modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        )
                    }
                    if (query.isNotBlank()) {
                        songSection(
                            keyPrefix = "search",
                            results = searchResults,
                            emptyTextRes = R.string.youtube_no_results,
                            currentSongId = currentSongId,
                            likedVideoIds = likedVideoIds,
                            onToggleLiked = onToggleLiked,
                            downloadsByUri = downloadsByUri,
                            onToggleDownload = onToggleDownload,
                            play = play,
                            onRetry = viewModel::retry,
                        )
                    }
                }
                YouTubeTab.LIKED -> syncedSongSection(
                    keyPrefix = "liked",
                    results = likedSongs,
                    signedIn = signedIn,
                    needsReauth = account.needsReauth,
                    syncEnabled = syncLiked,
                    emptyTextRes = R.string.youtube_liked_empty,
                    currentSongId = currentSongId,
                    likedVideoIds = likedVideoIds,
                    onToggleLiked = onToggleLiked,
                    downloadsByUri = downloadsByUri,
                    onToggleDownload = onToggleDownload,
                    onDownloadAll = onDownloadAll,
                    play = play,
                    onRetry = viewModel::retry,
                    onSignIn = onSignIn,
                )
                YouTubeTab.LIBRARY -> syncedSongSection(
                    keyPrefix = "library",
                    results = librarySongs,
                    signedIn = signedIn,
                    needsReauth = account.needsReauth,
                    syncEnabled = syncLibrary,
                    emptyTextRes = R.string.youtube_library_empty,
                    currentSongId = currentSongId,
                    likedVideoIds = likedVideoIds,
                    onToggleLiked = onToggleLiked,
                    downloadsByUri = downloadsByUri,
                    onToggleDownload = onToggleDownload,
                    onDownloadAll = onDownloadAll,
                    play = play,
                    onRetry = viewModel::retry,
                    onSignIn = onSignIn,
                )
                YouTubeTab.PLAYLISTS -> {
                    val playlist = openPlaylist
                    if (playlist != null) {
                        item(key = "playlist:header", contentType = "playlist_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .animateItem(fadeInSpec = null, fadeOutSpec = null),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = viewModel::closePlaylist,
                                    shapes = IconButtonDefaults.shapes(),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = stringResource(R.string.youtube_back_to_playlists),
                                    )
                                }
                                Text(
                                    text = playlist.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        syncedSongSection(
                            keyPrefix = "playlist_songs",
                            results = playlistSongs,
                            signedIn = signedIn,
                            needsReauth = account.needsReauth,
                            syncEnabled = syncPlaylists,
                            emptyTextRes = R.string.youtube_playlist_empty,
                            currentSongId = currentSongId,
                            likedVideoIds = likedVideoIds,
                            onToggleLiked = onToggleLiked,
                            downloadsByUri = downloadsByUri,
                            onToggleDownload = onToggleDownload,
                            onDownloadAll = onDownloadAll,
                            play = play,
                            onRetry = viewModel::retry,
                            onSignIn = onSignIn,
                        )
                    } else {
                        playlistSection(
                            results = playlists,
                            signedIn = signedIn,
                            needsReauth = account.needsReauth,
                            syncEnabled = syncPlaylists,
                            onOpen = viewModel::openPlaylist,
                            onRetry = viewModel::retry,
                            onSignIn = onSignIn,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YouTubeTabRow(
    selectedTab: YouTubeTab,
    onSelect: (YouTubeTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tabs = listOf(
        YouTubeTab.SEARCH to R.string.youtube_tab_search,
        YouTubeTab.LIKED to R.string.youtube_tab_liked,
        YouTubeTab.LIBRARY to R.string.youtube_tab_library,
        YouTubeTab.PLAYLISTS to R.string.youtube_tab_playlists,
    )
    PrimaryTabRow(
        selectedTabIndex = tabs.indexOfFirst { it.first == selectedTab }.coerceAtLeast(0),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        containerColor = Color.Transparent,
        divider = {},
    ) {
        tabs.forEach { (tab, labelRes) ->
            Tab(
                selected = tab == selectedTab,
                onClick = { onSelect(tab) },
                text = {
                    Text(
                        text = stringResource(labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        }
    }
}

@Composable
private fun YouTubeSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.youtube_search_hint)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.youtube_clear_search))
                }
            }
        } else {
            null
        },
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun SectionMessage(text: String, modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (onRetry != null) {
            TextButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.youtube_retry))
            }
        }
    }
}

@Composable
private fun SignInPrompt(needsReauth: Boolean, onSignIn: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(
                if (needsReauth) R.string.youtube_sign_in_again_prompt else R.string.youtube_sign_in_prompt
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = onSignIn, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.youtube_sign_in))
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SectionLoading(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        LoadingIndicator()
    }
}

/** A synced tab's songs, or the reason there are none to show yet. */
private fun LazyListScope.syncedSongSection(
    keyPrefix: String,
    results: YouTubeLoad<ImmutableList<Song>>,
    signedIn: Boolean,
    needsReauth: Boolean,
    syncEnabled: Boolean,
    emptyTextRes: Int,
    currentSongId: String?,
    likedVideoIds: Set<String>,
    onToggleLiked: ((Song) -> Unit)?,
    downloadsByUri: Map<String, OfflineDownload>,
    onToggleDownload: (Song) -> Unit,
    onDownloadAll: (ImmutableList<Song>) -> Unit,
    play: (ImmutableList<Song>, Int) -> Unit,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
) {
    when {
        !signedIn -> item(key = "$keyPrefix:sign_in", contentType = "message") {
            SignInPrompt(
                needsReauth = needsReauth,
                onSignIn = onSignIn,
                modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
            )
        }
        !syncEnabled -> item(key = "$keyPrefix:sync_off", contentType = "message") {
            SectionMessage(
                stringResource(R.string.youtube_sync_off),
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
            )
        }
        else -> songSection(
            keyPrefix, results, emptyTextRes, currentSongId, likedVideoIds, onToggleLiked,
            downloadsByUri, onToggleDownload, play, onRetry,
            idleAsLoading = true, onDownloadAll = onDownloadAll,
        )
    }
}

private fun LazyListScope.songSection(
    keyPrefix: String,
    results: YouTubeLoad<ImmutableList<Song>>,
    emptyTextRes: Int,
    currentSongId: String?,
    likedVideoIds: Set<String>,
    onToggleLiked: ((Song) -> Unit)?,
    downloadsByUri: Map<String, OfflineDownload>,
    onToggleDownload: (Song) -> Unit,
    play: (ImmutableList<Song>, Int) -> Unit,
    onRetry: () -> Unit,
    idleAsLoading: Boolean = false,
    onDownloadAll: ((ImmutableList<Song>) -> Unit)? = null,
) {
    when (results) {
        // Synced lists are Idle only for the moment before their fetch starts.
        YouTubeLoad.Idle -> if (idleAsLoading) {
            item(key = "$keyPrefix:loading", contentType = "loading") {
                SectionLoading(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
            }
        } else {
            item(key = "$keyPrefix:hint", contentType = "message") {
                SectionMessage(
                    stringResource(R.string.youtube_search_min_length),
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                )
            }
        }
        YouTubeLoad.Loading -> item(key = "$keyPrefix:loading", contentType = "loading") {
            SectionLoading(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
        }
        YouTubeLoad.Failed -> item(key = "$keyPrefix:error", contentType = "message") {
            SectionMessage(
                stringResource(R.string.youtube_error_loading),
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                onRetry,
            )
        }
        is YouTubeLoad.Ready -> {
            if (results.value.isEmpty()) {
                item(key = "$keyPrefix:empty", contentType = "message") {
                    SectionMessage(
                        stringResource(emptyTextRes),
                        Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                    )
                }
            } else {
                val songs = results.value
                if (onDownloadAll != null) {
                    item(key = "$keyPrefix:download_all", contentType = "download_all") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .animateItem(fadeInSpec = null, fadeOutSpec = null),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            FilledTonalButton(
                                onClick = { onDownloadAll(songs) },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Icon(
                                    Icons.Rounded.CloudDownload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.youtube_download_all))
                            }
                        }
                    }
                }
                itemsIndexed(
                    songs,
                    key = { _, song -> "$keyPrefix:${song.id}" },
                    contentType = { _, _ -> "youtube_song" },
                ) { index, song ->
                    YouTubeSongRow(
                        song = song,
                        isCurrent = song.id == currentSongId,
                        isLiked = song.youTubeVideoId?.let { it in likedVideoIds } ?: false,
                        onToggleLiked = onToggleLiked?.let { toggle -> { toggle(song) } },
                        downloadStatus = downloadsByUri[song.contentUriString]?.status,
                        onToggleDownload = { onToggleDownload(song) },
                        onPlay = { play(songs, index) },
                        modifier = Modifier
                            .padding(horizontal = 16.dp)
                            .animateItem(fadeInSpec = null, fadeOutSpec = null),
                    )
                }
            }
        }
    }
}

private fun LazyListScope.playlistSection(
    results: YouTubeLoad<ImmutableList<YouTubePlaylist>>,
    signedIn: Boolean,
    needsReauth: Boolean,
    syncEnabled: Boolean,
    onOpen: (YouTubePlaylist) -> Unit,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
) {
    when {
        !signedIn -> item(key = "playlists:sign_in", contentType = "message") {
            SignInPrompt(
                needsReauth = needsReauth,
                onSignIn = onSignIn,
                modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
            )
        }
        !syncEnabled -> item(key = "playlists:sync_off", contentType = "message") {
            SectionMessage(
                stringResource(R.string.youtube_sync_off),
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
            )
        }
        else -> when (results) {
            YouTubeLoad.Idle, YouTubeLoad.Loading -> item(key = "playlists:loading", contentType = "loading") {
                SectionLoading(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
            }
            YouTubeLoad.Failed -> item(key = "playlists:error", contentType = "message") {
                SectionMessage(
                    stringResource(R.string.youtube_error_loading),
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                    onRetry,
                )
            }
            is YouTubeLoad.Ready -> {
                if (results.value.isEmpty()) {
                    item(key = "playlists:empty", contentType = "message") {
                        SectionMessage(
                            stringResource(R.string.youtube_playlists_empty),
                            Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        )
                    }
                } else {
                    itemsIndexed(
                        results.value,
                        key = { _, playlist -> "playlist:${playlist.id}" },
                        contentType = { _, _ -> "youtube_playlist" },
                    ) { _, playlist ->
                        YouTubePlaylistRow(
                            playlist = playlist,
                            onOpen = { onOpen(playlist) },
                            modifier = Modifier
                                .padding(horizontal = 16.dp)
                                .animateItem(fadeInSpec = null, fadeOutSpec = null),
                        )
                    }
                }
            }
        }
    }
}

/** Playlist row: artwork, title and song count; tapping opens its songs. */
@Composable
private fun YouTubePlaylistRow(
    playlist: YouTubePlaylist,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.youtube_action_open_playlist),
                onClick = onOpen,
            ),
        color = colors.surfaceContainerLow,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(20.dp),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 72.dp)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            YouTubeArtwork(artworkUrl = playlist.thumbnail)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = playlist.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                playlist.songCountText?.takeIf { it.isNotBlank() }?.let { countText ->
                    Text(
                        text = countText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Rounded.QueueMusic,
                contentDescription = null,
                tint = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}
/**
 * Song row: artwork, title, artist and duration; tapping plays it. The heart
 * (signed in only, [onToggleLiked] non-null) likes/unlikes without playing.
 */
@Composable
private fun YouTubeSongRow(
    song: Song,
    isCurrent: Boolean,
    isLiked: Boolean,
    onToggleLiked: (() -> Unit)?,
    downloadStatus: OfflineDownloadStatus?,
    onToggleDownload: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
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
                .heightIn(min = 72.dp)
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            YouTubeArtwork(artworkUrl = song.albumArtUriString)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = song.displayArtist,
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
            if (song.duration > 0L) {
                Text(
                    text = formatDuration(song.duration),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isCurrent) colors.onSecondaryContainer else colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            IconButton(onClick = onToggleDownload, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    imageVector = when (downloadStatus) {
                        OfflineDownloadStatus.COMPLETE -> Icons.Rounded.CloudDone
                        OfflineDownloadStatus.QUEUED,
                        OfflineDownloadStatus.DOWNLOADING -> Icons.Rounded.Downloading
                        OfflineDownloadStatus.FAILED, null -> Icons.Rounded.CloudDownload
                    },
                    contentDescription = stringResource(
                        when (downloadStatus) {
                            OfflineDownloadStatus.COMPLETE -> R.string.youtube_downloaded
                            OfflineDownloadStatus.QUEUED,
                            OfflineDownloadStatus.DOWNLOADING -> R.string.youtube_download_queued
                            OfflineDownloadStatus.FAILED, null -> R.string.youtube_download_song
                        }
                    ),
                    tint = when {
                        downloadStatus == OfflineDownloadStatus.COMPLETE -> colors.primary
                        isCurrent -> colors.onSecondaryContainer
                        else -> colors.onSurfaceVariant
                    },
                )
            }
            if (onToggleLiked != null) {
                IconButton(onClick = onToggleLiked, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        imageVector = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = stringResource(
                            if (isLiked) R.string.cd_remove_from_favorites
                            else R.string.cd_add_to_favorites
                        ),
                        tint = when {
                            isLiked -> colors.primary
                            isCurrent -> colors.onSecondaryContainer
                            else -> colors.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

/** Artwork; a music note stands in while it loads or when the song has none. */
@Composable
private fun YouTubeArtwork(artworkUrl: String?, modifier: Modifier = Modifier) {
    val size = 52.dp
    var loaded by remember(artworkUrl) { mutableStateOf(false) }
    val context = LocalContext.current
    val pixelSize = with(LocalDensity.current) { size.roundToPx() }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (loaded) MaterialTheme.colorScheme.surfaceContainerHighest
                else MaterialTheme.colorScheme.secondaryContainer
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(size * 0.45f),
            )
        }
        if (artworkUrl != null) {
            val request = remember(artworkUrl, pixelSize) {
                ImageRequest.Builder(context)
                    .data(artworkUrl)
                    .size(pixelSize.coerceAtLeast(1))
                    .crossfade(true)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}
