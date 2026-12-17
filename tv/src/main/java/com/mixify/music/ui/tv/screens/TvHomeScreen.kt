package com.mixify.music.ui.tv.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.session.MediaController
import com.mixify.music.data.model.TopPick
import com.mixify.music.data.model.BrowseType
import com.mixify.music.data.model.HomeShelf
import com.mixify.music.data.model.ShelfItem
import com.mixify.music.data.model.Song
import com.mixify.music.data.model.UiState
import com.mixify.music.playback.playSongs
import com.mixify.music.ui.MainViewModel
import com.mixify.music.ui.tv.components.ProvideTvComfortScrolling
import com.mixify.music.ui.tv.components.TvActivityIndicator
import com.mixify.music.ui.tv.components.TvChromeScrollEffect
import com.mixify.music.ui.tv.components.TvCompactRecentCard
import com.mixify.music.ui.tv.components.TvEmptyState
import com.mixify.music.ui.tv.components.TvErrorState
import com.mixify.music.ui.tv.components.TvHomeMediaCard
import com.mixify.music.ui.tv.components.TvLockup
import com.mixify.music.ui.tv.components.TvShelf
import com.mixify.music.ui.tv.components.TvShelfPlaceholder
import com.mixify.music.ui.tv.dialogs.TvSongMenu
import com.mixify.music.ui.tv.theme.TvDimensions
import com.mixify.music.ui.tv.theme.TvThemeColors
import com.mixify.music.ui.tv.theme.TvType
import kotlinx.coroutines.launch

@Composable
fun TvHomeScreen(
    viewModel: MainViewModel,
    mediaController: MediaController?,
    onNavigateToDetail: (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit,
    modifier: Modifier = Modifier,
    playingSongId: String? = null,
) {
    val homeState by viewModel.home.collectAsState()
    val loadingMore by viewModel.homeLoadingMore.collectAsState()
    val topPicks by viewModel.topPicks.collectAsState()
    val historyState by viewModel.history.collectAsState()
    val scope = rememberCoroutineScope()
    var menuSong by remember { mutableStateOf<Song?>(null) }

    when (val state = homeState) {
        is UiState.Loading -> TvShelvesLoading(modifier)
        is UiState.Error -> TvErrorState(
            message = state.message,
            onRetry = { viewModel.refresh(MainViewModel.Feed.HOME) },
            modifier = modifier,
        )
        is UiState.Success -> {
            if (state.data.isEmpty()) {
                TvEmptyState(
                    title = "Nothing Here Yet",
                    message = "Sign in from Settings, or check your connection, to see your recommendations.",
                    modifier = modifier,
                )
            } else {
                val structuredShelves = remember(state.data, topPicks, historyState) {
                    organizeHomeShelves(
                        rawShelves = state.data,
                        topPicks = topPicks,
                        historySongs = (historyState as? UiState.Success)?.data,
                    )
                }
                TvStructuredHomeFeed(
                    shelves = structuredShelves,
                    playingSongId = playingSongId,
                    loadingMore = loadingMore,
                    onNearEnd = { viewModel.loadMoreHome() },
                    onPlaySong = { songs, index ->
                        scope.launch { mediaController?.playSongs(songs, index) }
                    },
                    onSongMenu = { menuSong = it },
                    onNavigateToDetail = onNavigateToDetail,
                    modifier = modifier,
                )
            }
        }
    }

    menuSong?.let { song ->
        TvSongMenu(
            song = song,
            viewModel = viewModel,
            mediaController = mediaController,
            onNavigateToDetail = onNavigateToDetail,
            onDismiss = { menuSong = null },
        )
    }
}

private enum class HomeShelfStyle {
    CONTINUE_LISTENING,
    RECENTLY_PLAYED,
    STANDARD_CARDS,
}

private data class OrganizedHomeShelf(
    val shelf: HomeShelf,
    val style: HomeShelfStyle,
)

/**
 * Organizes live [MainViewModel.home] shelves so the Home screen leads with:
 * 1. Continue Listening (large square rounded cards, no progress bars)
 * 2. Recently Played (compact horizontal cards with thumbnail on left)
 * 3. New Releases (if present) and all remaining live shelves.
 */
private fun organizeHomeShelves(
    rawShelves: List<HomeShelf>,
    topPicks: List<TopPick>?,
    historySongs: List<Song>?,
): List<OrganizedHomeShelf> {
    val recentShelf = rawShelves.firstOrNull {
        it.title.equals("Recently played", ignoreCase = true) ||
            it.title.equals("Recents", ignoreCase = true)
    } ?: historySongs?.takeIf { it.isNotEmpty() }?.let { songs ->
        HomeShelf(
            title = "Recently Played",
            items = songs.take(20).map {
                ShelfItem(
                    title = it.title,
                    subtitle = it.artist,
                    thumbnailUrl = it.thumbnailUrl,
                    videoId = it.videoId,
                    browseId = null,
                )
            },
        )
    }

    val remaining = rawShelves.filterNot { it === recentShelf }.toMutableList()

    // Continue Listening: prefer "Listen again" or "Quick picks", or first non-recent shelf,
    // or TopPicks if needed.
    val continueSource = remaining.firstOrNull {
        it.title.equals("Listen again", ignoreCase = true) ||
            it.title.contains("Quick picks", ignoreCase = true) ||
            it.title.contains("Speed dial", ignoreCase = true)
    }?.also { remaining.remove(it) }
        ?: remaining.firstOrNull()?.also { remaining.remove(it) }
        ?: topPicks?.takeIf { it.isNotEmpty() }?.let { picks ->
            val pickItems = picks.mapNotNull { pick ->
                val browse = pick.browseId ?: return@mapNotNull null
                ShelfItem(
                    title = pick.title.ifBlank { pick.artistName ?: "Mix" },
                    subtitle = pick.subtitle,
                    thumbnailUrl = pick.images.firstOrNull(),
                    videoId = null,
                    browseId = browse,
                )
            }
            if (pickItems.isNotEmpty()) {
                HomeShelf(title = "Continue Listening", items = pickItems)
            } else {
                null
            }
        }
        ?: recentShelf

    // Prioritize "New releases" right after Recently Played to match the reference layout.
    val newReleasesShelf = remaining.firstOrNull {
        it.title.contains("New releases", ignoreCase = true) ||
            it.title.contains("Albums & singles", ignoreCase = true) ||
            it.title.contains("Released", ignoreCase = true)
    }?.also { remaining.remove(it) }

    return buildList {
        if (continueSource != null && continueSource.items.isNotEmpty()) {
            add(
                OrganizedHomeShelf(
                    shelf = continueSource.copy(title = "Continue Listening"),
                    style = HomeShelfStyle.CONTINUE_LISTENING,
                ),
            )
        }
        if (recentShelf != null && recentShelf.items.isNotEmpty()) {
            add(
                OrganizedHomeShelf(
                    shelf = recentShelf.copy(title = "Recently Played"),
                    style = HomeShelfStyle.RECENTLY_PLAYED,
                ),
            )
        }
        if (newReleasesShelf != null && newReleasesShelf.items.isNotEmpty()) {
            add(
                OrganizedHomeShelf(
                    shelf = newReleasesShelf,
                    style = HomeShelfStyle.STANDARD_CARDS,
                ),
            )
        }
        remaining.filter { it.items.isNotEmpty() }.forEach { shelf ->
            add(OrganizedHomeShelf(shelf = shelf, style = HomeShelfStyle.STANDARD_CARDS))
        }
    }
}

@Composable
private fun TvStructuredHomeFeed(
    shelves: List<OrganizedHomeShelf>,
    playingSongId: String?,
    loadingMore: Boolean,
    onNearEnd: () -> Unit,
    onPlaySong: (List<Song>, Int) -> Unit,
    onSongMenu: (Song) -> Unit,
    onNavigateToDetail: (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeColors.current
    val listState = rememberLazyListState()
    TvChromeScrollEffect(listState)

    val nearEnd by remember(listState) {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, shelves.size) { if (nearEnd) onNearEnd() }

    ProvideTvComfortScrolling(top = 10.dp, bottom = 22.dp) {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = TvDimensions.ContentTop, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "home_heading", contentType = "heading") {
                Text(
                    text = "Home",
                    style = TvType.LargeTitle.copy(fontSize = 24.sp, fontWeight = FontWeight.W800),
                    color = palette.textPrimary,
                    modifier = Modifier.padding(
                        start = TvDimensions.SafeMarginHorizontal,
                        end = TvDimensions.SafeMarginHorizontal,
                        bottom = 0.dp,
                    ),
                )
            }

            itemsIndexed(
                items = shelves,
                key = { index, entry -> "${entry.style}:${entry.shelf.title}#$index" },
                contentType = { _, entry ->
                    when {
                        entry.style == HomeShelfStyle.RECENTLY_PLAYED -> "recent_compact"
                        entry.shelf.isArtistShelf() -> "artists"
                        else -> "cards"
                    }
                },
            ) { _, entry ->
                val shelf = entry.shelf
                val shelfSongs = remember(shelf.items) { shelf.items.mapNotNull { it.toSong() } }
                val onItem: (ShelfItem) -> Unit = { item ->
                    val song = item.toSong()
                    val browseId = item.browseId
                    when {
                        song != null -> {
                            val idx = shelfSongs.indexOfFirst { it.videoId == song.videoId }.coerceAtLeast(0)
                            if (shelfSongs.isNotEmpty()) {
                                onPlaySong(shelfSongs, idx)
                            } else {
                                onPlaySong(listOf(song), 0)
                            }
                        }
                        browseId != null -> {
                            onNavigateToDetail(
                                browseId,
                                item.title,
                                item.subtitle,
                                item.thumbnailUrl,
                                browseTypeOf(browseId),
                            )
                        }
                    }
                }
                val onItemMenu: (ShelfItem) -> (() -> Unit)? = { item ->
                    item.toSong()?.let { song -> { onSongMenu(song) } }
                }

                when {
                    entry.style == HomeShelfStyle.RECENTLY_PLAYED -> {
                        TvShelf(
                            title = shelf.title,
                            subtitle = null,
                            showChevron = true,
                            items = shelf.items,
                            key = { it.itemKey() },
                            spacing = 12.dp,
                            top = 4.dp,
                            bottom = 4.dp,
                        ) { item ->
                            TvCompactRecentCard(
                                title = item.title,
                                subtitle = item.subtitle,
                                artworkUrl = item.thumbnailUrl,
                                isPlaying = item.videoId != null && item.videoId == playingSongId,
                                onClick = { onItem(item) },
                                onLongClick = onItemMenu(item),
                            )
                        }
                    }
                    shelf.isArtistShelf() -> {
                        TvShelf(
                            title = shelf.title,
                            subtitle = shelf.subtitle.takeIf { it.isNotBlank() },
                            showChevron = true,
                            items = shelf.items,
                            key = { it.itemKey() },
                            top = 4.dp,
                            bottom = 6.dp,
                        ) { item ->
                            TvLockup(
                                title = item.title,
                                subtitle = null,
                                artworkUrl = item.thumbnailUrl,
                                circle = true,
                                width = 118.dp,
                                onClick = { onItem(item) },
                            )
                        }
                    }
                    else -> {
                        val isVideoRow = shelf.items.count { it.isVideo } * 2 > shelf.items.size
                        val shelfSubtitle = if (entry.style == HomeShelfStyle.CONTINUE_LISTENING) {
                            null
                        } else {
                            shelf.subtitle.takeIf { it.isNotBlank() }
                        }
                        TvShelf(
                            title = shelf.title,
                            subtitle = shelfSubtitle,
                            showChevron = true,
                            items = shelf.items,
                            key = { it.itemKey() },
                            spacing = 12.dp,
                            top = 4.dp,
                            bottom = 4.dp,
                        ) { item ->
                            TvHomeMediaCard(
                                title = item.title,
                                subtitle = item.subtitle,
                                artworkUrl = item.thumbnailUrl,
                                cardWidth = if (isVideoRow) 204.dp else 138.dp,
                                aspectRatio = if (isVideoRow) 16f / 9f else 1f,
                                isPlaying = item.videoId != null && item.videoId == playingSongId,
                                onClick = { onItem(item) },
                                onLongClick = onItemMenu(item),
                            )
                        }
                    }
                }
            }

            if (loadingMore) {
                item(key = "more", contentType = "more") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        TvActivityIndicator()
                    }
                }
            }
        }
    }
}

/** Placeholder shelves while a feed loads. */
@Composable
internal fun TvShelvesLoading(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(top = TvDimensions.ContentTop + 6.dp),
        verticalArrangement = Arrangement.spacedBy(TvDimensions.ShelfSpacing),
    ) {
        TvShelfPlaceholder(width = 148.dp, count = 5)
        TvShelfPlaceholder(width = 148.dp, count = 5)
    }
}

/**
 * A vertical run of shelves used by Explore category pages and artist releases.
 */
@Composable
internal fun TvShelfFeed(
    shelves: List<HomeShelf>,
    onPlaySong: (Song) -> Unit,
    onSongMenu: (Song) -> Unit,
    onNavigateToDetail: (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit,
    modifier: Modifier = Modifier,
    picksFirst: Boolean = false,
    loadingMore: Boolean = false,
    onNearEnd: (() -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
) {
    val listState = rememberLazyListState()
    TvChromeScrollEffect(listState)

    if (onNearEnd != null) {
        val nearEnd by remember(listState) {
            derivedStateOf {
                val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                last >= listState.layoutInfo.totalItemsCount - 3
            }
        }
        LaunchedEffect(nearEnd, shelves.size) { if (nearEnd) onNearEnd() }
    }

    ProvideTvComfortScrolling(top = 12.dp, bottom = 24.dp) {
        LazyColumn(
            state = listState,
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = TvDimensions.ContentTop, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (header != null) {
                item(key = "header", contentType = "header") { header() }
            }
            itemsIndexed(
                items = shelves,
                key = { index, shelf -> "${shelf.title}#$index" },
                contentType = { index, shelf ->
                    when {
                        picksFirst && index == 0 -> "picks"
                        shelf.isArtistShelf() -> "artists"
                        else -> "lockups"
                    }
                },
            ) { _, shelf ->
                val onItem: (ShelfItem) -> Unit = { item ->
                    openShelfItem(item, onPlaySong, onNavigateToDetail)
                }
                val onItemMenu: (ShelfItem) -> (() -> Unit)? = { item ->
                    item.toSong()?.let { song -> { onSongMenu(song) } }
                }
                when {
                    shelf.isArtistShelf() -> TvShelf(
                        title = shelf.title,
                        subtitle = shelf.subtitle.takeIf { it.isNotBlank() },
                        showChevron = true,
                        items = shelf.items,
                        key = { it.itemKey() },
                    ) { item ->
                        TvLockup(
                            title = item.title,
                            subtitle = null,
                            artworkUrl = item.thumbnailUrl,
                            circle = true,
                            width = 122.dp,
                            onClick = { onItem(item) },
                        )
                    }
                    else -> TvShelf(
                        title = shelf.title,
                        subtitle = shelf.subtitle.takeIf { it.isNotBlank() },
                        showChevron = true,
                        items = shelf.items,
                        key = { it.itemKey() },
                    ) { item ->
                        TvHomeMediaCard(
                            title = item.title,
                            subtitle = item.subtitle,
                            artworkUrl = item.thumbnailUrl,
                            cardWidth = 148.dp,
                            onClick = { onItem(item) },
                            onLongClick = onItemMenu(item),
                        )
                    }
                }
            }
            if (loadingMore) {
                item(key = "more", contentType = "more") {
                    Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        TvActivityIndicator()
                    }
                }
            }
        }
    }
}

private fun ShelfItem.itemKey(): String = videoId ?: browseId ?: title

private fun HomeShelf.isArtistShelf(): Boolean =
    items.isNotEmpty() && items.count { it.browseId?.startsWith("UC") == true } * 2 > items.size

internal fun ShelfItem.toSong(): Song? = videoId?.let {
    Song(videoId = it, title = title, artist = subtitle, thumbnailUrl = thumbnailUrl)
}

internal fun browseTypeOf(browseId: String): BrowseType = when {
    browseId.startsWith("UC") || browseId.startsWith("FEmusic_artist") -> BrowseType.ARTIST
    browseId.startsWith("MPRE") || browseId.startsWith("FEmusic_album") -> BrowseType.ALBUM
    browseId.startsWith("VL") || browseId.startsWith("PL") || browseId.startsWith("RD") || browseId == "LM" -> BrowseType.PLAYLIST
    else -> BrowseType.OTHER
}

internal fun openShelfItem(
    item: ShelfItem,
    onPlaySong: (Song) -> Unit,
    onNavigateToDetail: (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit,
) {
    val song = item.toSong()
    val browseId = item.browseId
    when {
        song != null -> onPlaySong(song)
        browseId != null -> onNavigateToDetail(browseId, item.title, item.subtitle, item.thumbnailUrl, browseTypeOf(browseId))
    }
}
