package com.mixify.music.ui.tv.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mixify.music.data.YtMusicRepository
import com.mixify.music.data.model.BrowseType
import com.mixify.music.data.model.ShelfItem
import com.mixify.music.data.model.UiState
import com.mixify.music.ui.MainViewModel
import com.mixify.music.ui.tv.components.TvActivityIndicator
import com.mixify.music.ui.tv.components.TvButton
import com.mixify.music.ui.tv.components.TvChromePinned
import com.mixify.music.ui.tv.components.TvEmptyState
import com.mixify.music.ui.tv.components.TvHomeMediaCard
import com.mixify.music.ui.tv.theme.TvDimensions
import com.mixify.music.ui.tv.theme.TvThemeColors
import com.mixify.music.ui.tv.theme.TvType

/**
 * Playlists screen for the left navigation sidebar's "Playlists" item.
 * Shows the signed-in user's YouTube Music playlists and saved playlists
 * from the library, using live data from [MainViewModel].
 */
@Composable
fun TvPlaylistsScreen(
    viewModel: MainViewModel,
    onNavigateToDetail: (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvChromePinned()
    val palette = TvThemeColors.current
    val signedIn by viewModel.signedIn.collectAsState()
    val userPlaylists by viewModel.playlists.collectAsState()
    val playlistsLoading by viewModel.playlistsLoading.collectAsState()
    val libraryState by viewModel.library.collectAsState()

    LaunchedEffect(signedIn) {
        if (signedIn) {
            viewModel.loadPlaylists()
            if (libraryState !is UiState.Success) {
                viewModel.loadLibrary()
            }
        }
    }

    val combinedPlaylists = remember(userPlaylists, libraryState) {
        val seenIds = HashSet<String>()
        buildList {
            userPlaylists.forEach { pl ->
                if (seenIds.add(pl.browseId)) {
                    add(
                        ShelfItem(
                            title = pl.title,
                            subtitle = pl.subtitle.ifBlank { "Playlist" },
                            thumbnailUrl = pl.thumbnailUrl,
                            videoId = null,
                            browseId = pl.browseId,
                        ),
                    )
                }
            }
            val library = (libraryState as? UiState.Success)?.data
            val libraryPlaylists = library?.shelves
                ?.firstOrNull { it.title.equals(YtMusicRepository.PLAYLISTS_SHELF, ignoreCase = true) }
                ?.items
                .orEmpty()
            libraryPlaylists.forEach { item ->
                val id = item.browseId ?: return@forEach
                if (seenIds.add(id)) {
                    add(item)
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Text(
            text = "Playlists",
            style = TvType.LargeTitle.copy(fontSize = 27.sp, fontWeight = FontWeight.W800),
            color = palette.textPrimary,
            modifier = Modifier.padding(
                start = TvDimensions.SafeMarginHorizontal,
                end = TvDimensions.SafeMarginHorizontal,
                top = TvDimensions.ContentTop,
                bottom = 12.dp,
            ),
        )

        when {
            !signedIn && combinedPlaylists.isEmpty() -> {
                TvEmptyState(
                    title = "Sign In for Playlists",
                    message = "Sign in with your YouTube Music account to see your playlists here.",
                    action = { TvButton(text = "Sign In", onClick = onOpenAccount) },
                )
            }
            playlistsLoading && combinedPlaylists.isEmpty() -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    TvActivityIndicator()
                }
            }
            combinedPlaylists.isEmpty() -> {
                TvEmptyState(
                    title = "No Playlists Yet",
                    message = "Playlists you create or save in YouTube Music will appear here.",
                )
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = TvDimensions.SafeMarginHorizontal,
                        end = TvDimensions.SafeMarginHorizontal,
                        top = 6.dp,
                        bottom = 32.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    items(
                        items = combinedPlaylists,
                        key = { it.browseId ?: it.title },
                    ) { item ->
                        TvHomeMediaCard(
                            title = item.title,
                            subtitle = item.subtitle.ifBlank { "Playlist" },
                            artworkUrl = item.thumbnailUrl,
                            cardWidth = Dp.Unspecified,
                            onClick = {
                                val browseId = item.browseId ?: return@TvHomeMediaCard
                                onNavigateToDetail(
                                    browseId,
                                    item.title,
                                    item.subtitle,
                                    item.thumbnailUrl,
                                    BrowseType.PLAYLIST,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}
