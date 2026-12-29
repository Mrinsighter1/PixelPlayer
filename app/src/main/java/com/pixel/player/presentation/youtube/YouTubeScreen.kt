package com.pixel.player.presentation.youtube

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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.pixel.player.presentation.components.CollapsibleTopBarScreen
import com.pixel.player.presentation.components.MiniPlayerHeight
import com.pixel.player.presentation.components.screenContentPadding
import com.pixel.player.presentation.navigation.rememberBackAction
import com.pixel.player.presentation.viewmodel.PlayerViewModel
import com.pixel.player.utils.formatDuration
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * YouTube Music: search songs as a guest and tap one to play it, with the rest of the
 * search results as the queue. No login in this version.
 */
@Composable
fun YouTubeScreen(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    viewModel: YouTubeViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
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

    val lazyListState = rememberLazyListState()
    val bottomPadding = MiniPlayerHeight +
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp

    CollapsibleTopBarScreen(
        title = stringResource(R.string.youtube_title),
        onBackClick = rememberBackAction(navController),
        lazyListState = lazyListState,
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
            item(key = "search", contentType = "search") {
                YouTubeSearchField(
                    query = query,
                    onQueryChange = viewModel::onQueryChange,
                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                )
            }

            if (query.isNotBlank()) {
                searchSection(searchResults, currentSongId, play, viewModel::retry)
            }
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

private fun LazyListScope.searchSection(
    results: YouTubeLoad<ImmutableList<Song>>,
    currentSongId: String?,
    play: (ImmutableList<Song>, Int) -> Unit,
    onRetry: () -> Unit,
) {
    when (results) {
        YouTubeLoad.Idle -> item(key = "search:hint", contentType = "message") {
            SectionMessage(
                stringResource(R.string.youtube_search_min_length),
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
            )
        }
        YouTubeLoad.Loading -> item(key = "search:loading", contentType = "loading") {
            SectionLoading(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
        }
        YouTubeLoad.Failed -> item(key = "search:error", contentType = "message") {
            SectionMessage(
                stringResource(R.string.youtube_error_loading),
                Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                onRetry,
            )
        }
        is YouTubeLoad.Ready -> {
            if (results.value.isEmpty()) {
                item(key = "search:empty", contentType = "message") {
                    SectionMessage(
                        stringResource(R.string.youtube_no_results),
                        Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                    )
                }
            } else {
                val songs = results.value
                itemsIndexed(
                    songs,
                    key = { _, song -> "search:${song.id}" },
                    contentType = { _, _ -> "youtube_song" },
                ) { index, song ->
                    YouTubeSongRow(
                        song = song,
                        isCurrent = song.id == currentSongId,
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

/** Song row: artwork, title, artist and duration; tapping plays it. */
@Composable
private fun YouTubeSongRow(
    song: Song,
    isCurrent: Boolean,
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
            YouTubeSongArtwork(artworkUrl = song.albumArtUriString)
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
        }
    }
}

/** Song artwork; a music note stands in while it loads or when the song has none. */
@Composable
private fun YouTubeSongArtwork(artworkUrl: String?, modifier: Modifier = Modifier) {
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
