package com.mixify.music.ui.tv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.mixify.music.R
import com.mixify.music.data.LikeState
import com.mixify.music.data.model.BrowseType
import com.mixify.music.data.model.LikeStatus
import com.mixify.music.data.settings.AppSettings
import com.mixify.music.data.settings.TvSettings
import com.mixify.music.playback.PlaybackPosition
import com.mixify.music.playback.PlayerState
import com.mixify.music.playback.QueueShuffle
import com.mixify.music.playback.toggleShuffle
import com.mixify.music.ui.MainViewModel
import com.mixify.music.ui.icons.MixifyIcons
import androidx.compose.ui.graphics.vector.path
import androidx.compose.material.icons.rounded.Fullscreen
import com.mixify.music.ui.tv.components.LocalTvChrome
import com.mixify.music.ui.tv.components.TvArtwork
import com.mixify.music.ui.tv.components.TvChrome
import com.mixify.music.ui.tv.components.rememberDominantCardColor
import com.mixify.music.ui.tv.components.softenAccentFromArtwork
import com.mixify.music.ui.tv.components.tvClick
import com.mixify.music.ui.tv.dialogs.TvAccountDialog
import com.mixify.music.ui.tv.dialogs.TvSongActionMenuDialog
import com.mixify.music.ui.tv.dialogs.TvUpdateDialog
import com.mixify.music.ui.tv.player.TvNowPlayingScreen
import com.mixify.music.ui.tv.player.formatClock
import com.mixify.music.ui.tv.screens.TvDetailScreen
import com.mixify.music.ui.tv.screens.TvHomeScreen
import com.mixify.music.ui.tv.screens.TvLibraryScreen
import com.mixify.music.ui.tv.screens.TvPlaylistsScreen
import com.mixify.music.ui.tv.screens.TvSearchScreen
import com.mixify.music.ui.tv.screens.TvSettingsScreen
import com.mixify.music.ui.tv.theme.LocalTvAccentColor
import com.mixify.music.ui.tv.theme.TvDimensions
import com.mixify.music.ui.tv.theme.TvGlass
import com.mixify.music.ui.tv.theme.TvThemeColors
import com.mixify.music.ui.tv.theme.TvType
import kotlinx.coroutines.delay

/** Left navigation sidebar destinations matching the redesigned TV interface. */
enum class TvDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.LibraryMusic),
    PLAYLISTS("Playlists", Icons.AutoMirrored.Rounded.QueueMusic),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

/** A pushed album, playlist or artist page. */
data class TvDetailRoute(
    val browseId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: BrowseType,
)

typealias TvOpenDetail = (browseId: String, title: String, subtitle: String, thumbnailUrl: String?, type: BrowseType) -> Unit

@Composable
fun TvApp(
    viewModel: MainViewModel,
    mediaController: MediaController?,
    playerState: PlayerState,
    modifier: Modifier = Modifier,
) {
    val setupVersionCompleted by TvSettings.tvSetupVersionCompleted.collectAsState()
    var isRunningSetup by remember(setupVersionCompleted) { mutableStateOf(setupVersionCompleted == 0) }
    var isNowPlayingOpen by remember { mutableStateOf(false) }
    val googleAccounts by viewModel.googleAccounts.collectAsState()
    val activeAccountId by viewModel.activeAccountId.collectAsState()
    val activeProfileId by viewModel.activeProfileId.collectAsState()

    val initialProfileLocked = remember {
        val profId = viewModel.activeProfileId.value
            ?: viewModel.googleAccounts.value.firstOrNull { it.accountId == viewModel.activeAccountId.value }
                ?.let { acc ->
                    if (acc.profiles.isNotEmpty()) {
                        acc.profiles.firstOrNull { !it.isBrandAccount }?.profileId
                            ?: acc.profiles.firstOrNull()?.profileId
                    } else {
                        "default:${acc.accountId}"
                    }
                }
            ?: viewModel.googleAccounts.value.firstOrNull()?.let { acc ->
                if (acc.profiles.isNotEmpty()) {
                    acc.profiles.firstOrNull { !it.isBrandAccount }?.profileId
                        ?: acc.profiles.firstOrNull()?.profileId
                } else {
                    "default:${acc.accountId}"
                }
            }
        profId != null && TvSettings.isProfileLocked(profId)
    }

    var sessionAuthenticated by remember { mutableStateOf(!initialProfileLocked) }
    var showAccountDialog by remember { mutableStateOf(initialProfileLocked) }

    val currentActiveProfileId = remember(googleAccounts, activeAccountId, activeProfileId) {
        if (activeProfileId != null) {
            activeProfileId
        } else {
            val account = googleAccounts.firstOrNull { it.accountId == activeAccountId }
                ?: googleAccounts.firstOrNull()
            if (account != null) {
                if (account.profiles.isNotEmpty()) {
                    account.profiles.firstOrNull { !it.isBrandAccount }?.profileId
                        ?: account.profiles.firstOrNull()?.profileId
                } else {
                    "default:${account.accountId}"
                }
            } else {
                null
            }
        }
    }
    val isCurrentProfileLocked = currentActiveProfileId != null && TvSettings.isProfileLocked(currentActiveProfileId)

    LaunchedEffect(isCurrentProfileLocked) {
        if (isCurrentProfileLocked && !sessionAuthenticated) {
            showAccountDialog = true
        }
    }

    val update by viewModel.updateAvailable.collectAsState()
    var updateDismissed by remember { mutableStateOf(false) }

    val spatialAudio by TvSettings.spatialAudioEnabled.collectAsState()
    LaunchedEffect(spatialAudio) {
        com.mixify.music.ui.tv.audio.TvSpatialAudioEngine.setEnabled(spatialAudio)
    }

    val signedIn by viewModel.signedIn.collectAsState()
    LaunchedEffect(signedIn) {
        if (!signedIn) {
            TvSettings.wipeAllPins()
        }
    }

    val palette = TvThemeColors.current
    val artworkDominant = rememberDominantCardColor(
        artworkUrl = if (palette.tintsCanvas) playerState.song?.thumbnailUrl else null,
        defaultColor = palette.themeAccent,
    )
    val targetAccent = remember(palette, artworkDominant, playerState.song?.thumbnailUrl) {
        if (palette.tintsCanvas && !playerState.song?.thumbnailUrl.isNullOrBlank()) {
            softenAccentFromArtwork(artworkDominant)
        } else {
            palette.themeAccent
        }
    }
    val animatedAccent by animateColorAsState(targetAccent, tween(650), label = "tvDynamicAccent")

    CompositionLocalProvider(LocalTvAccentColor provides animatedAccent) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .tvCanvas(playerState.song?.thumbnailUrl),
        ) {
            AnimatedContent(
                targetState = isRunningSetup,
                transitionSpec = { fadeIn(tween(220)).togetherWith(fadeOut(tween(160))) },
                label = "tvAppView",
                modifier = Modifier.fillMaxSize(),
            ) { setup ->
                if (setup) {
                    com.mixify.music.ui.tv.onboarding.TvSetupScreen(
                        viewModel = viewModel,
                        onComplete = { isRunningSetup = false },
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize()) {
                        TvMainShell(
                            viewModel = viewModel,
                            mediaController = mediaController,
                            playerState = playerState,
                            covered = isNowPlayingOpen,
                            onOpenNowPlaying = { isNowPlayingOpen = true },
                            onOpenAccount = {
                                sessionAuthenticated = false
                                showAccountDialog = true
                            },
                            onRunSetupAgain = { isRunningSetup = true },
                        )
                        AnimatedVisibility(
                            visible = isNowPlayingOpen,
                            enter = scaleIn(initialScale = 0.94f, animationSpec = tween(260)) + fadeIn(tween(220)),
                            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.97f, animationSpec = tween(180)),
                        ) {
                            Box(modifier = Modifier.fillMaxSize().focusGroup()) {
                                TvNowPlayingScreen(
                                    viewModel = viewModel,
                                    mediaController = mediaController,
                                    playerState = playerState,
                                    onBack = { isNowPlayingOpen = false },
                                )
                            }
                        }
                    }
                }
            }

            if (showAccountDialog && !isRunningSetup) {
                TvAccountDialog(
                    viewModel = viewModel,
                    onDismiss = {
                        sessionAuthenticated = true
                        showAccountDialog = false
                    },
                    allowPhoneSignIn = false,
                )
            }

            val pendingUpdate = update
            if (pendingUpdate != null && !updateDismissed && !isRunningSetup && !showAccountDialog) {
                TvUpdateDialog(update = pendingUpdate, onDismiss = { updateDismissed = true })
            }
        }
    }
}

/**
 * The screen-filling background: a soft top-to-bottom gradient derived from the
 * active theme, with a gentle artwork tint when the Artwork theme is selected.
 */
@Composable
private fun Modifier.tvCanvas(artworkUrl: String?): Modifier {
    val palette = TvThemeColors.current
    val tintSource = rememberDominantCardColor(
        artworkUrl = if (palette.tintsCanvas) artworkUrl else null,
        defaultColor = palette.canvasTop,
    )
    val tint = animateColorAsState(tintSource, tween(900), label = "canvasTint")
    val top = palette.canvasTop
    val bottom = palette.canvasBottom
    return drawBehind {
        drawRect(Brush.verticalGradient(listOf(top, bottom)))
        if (palette.tintsCanvas) {
            drawRect(
                Brush.radialGradient(
                    colors = listOf(tint.value.copy(alpha = 0.42f), Color.Transparent),
                    center = Offset(size.width * 0.52f, -size.height * 0.12f),
                    radius = size.width * 0.72f,
                ),
            )
        }
    }
}

@Composable
private fun TvMainShell(
    viewModel: MainViewModel,
    mediaController: MediaController?,
    playerState: PlayerState,
    covered: Boolean,
    onOpenNowPlaying: () -> Unit,
    onOpenAccount: () -> Unit,
    onRunSetupAgain: () -> Unit,
) {
    val chrome = remember { TvChrome() }
    var focusBeforePlayer by remember { mutableStateOf<FocusRequester?>(null) }
    val openNowPlaying: () -> Unit = {
        focusBeforePlayer = chrome.lastFocused
        onOpenNowPlaying()
    }
    val stateHolder = rememberSaveableStateHolder()
    var destination by remember { mutableStateOf(TvDestination.HOME) }
    val detailStack = remember { mutableStateListOf<TvDetailRoute>() }
    val sidebarFocus = remember { FocusRequester() }
    val topSearchFocus = remember { FocusRequester() }
    val contentFocus = remember { FocusRequester() }
    val detailFocus = remember { FocusRequester() }
    val bottomPlayerFocus = remember { FocusRequester() }
    var sidebarHasFocus by remember { mutableStateOf(false) }
    val returnFocus = remember { mutableListOf<FocusRequester?>() }

    val signedIn by viewModel.signedIn.collectAsState()
    val activeProfileId by viewModel.activeProfileId.collectAsState()
    LaunchedEffect(signedIn, activeProfileId) {
        if (!signedIn) {
            if (detailStack.isNotEmpty()) {
                detailStack.clear()
                returnFocus.clear()
                viewModel.clearDetail()
            }
            chrome.contentScrolled = false
            destination = TvDestination.HOME
        } else if (detailStack.isNotEmpty()) {
            detailStack.clear()
            returnFocus.clear()
            viewModel.clearDetail()
        }
    }

    val select: (TvDestination) -> Unit = { next ->
        if (detailStack.isNotEmpty()) {
            detailStack.clear()
            returnFocus.clear()
            viewModel.clearDetail()
        }
        if (next != destination) {
            chrome.contentScrolled = false
            destination = next
        }
    }
    val openDetail: TvOpenDetail = { browseId, title, subtitle, thumb, type ->
        returnFocus.add(chrome.lastFocused)
        detailStack.add(TvDetailRoute(browseId, title, subtitle, thumb, type))
    }
    val activeDetail = detailStack.lastOrNull()
    var pendingReturn by remember { mutableStateOf<FocusRequester?>(null) }
    val popDetail: () -> Unit = {
        detailStack.removeAt(detailStack.lastIndex)
        pendingReturn = returnFocus.removeLastOrNull()
        chrome.epoch++
        viewModel.closeDetail()
    }

    var hadDetail by remember { mutableStateOf(false) }
    LaunchedEffect(activeDetail == null) {
        if (activeDetail != null) {
            hadDetail = true
        } else if (hadDetail) {
            hadDetail = false
            delay(16)
            val back = pendingReturn
            pendingReturn = null
            if (back == null || !runCatching { back.requestFocus() }.getOrDefault(false)) {
                runCatching { contentFocus.requestFocus() }
            }
        }
    }

    BackHandler(enabled = !covered && (activeDetail != null || !sidebarHasFocus || destination != TvDestination.HOME)) {
        when {
            activeDetail != null -> popDetail()
            !sidebarHasFocus -> {
                chrome.scrollToTopRequests++
                runCatching { sidebarFocus.requestFocus() }
            }
            else -> select(TvDestination.HOME)
        }
    }

    LaunchedEffect(Unit) {
        delay(60)
        runCatching { sidebarFocus.requestFocus() }
    }

    var wasCovered by remember { mutableStateOf(false) }
    LaunchedEffect(covered) {
        if (covered) {
            wasCovered = true
        } else if (wasCovered) {
            wasCovered = false
            delay(40)
            val back = focusBeforePlayer
            focusBeforePlayer = null
            if (back == null || !runCatching { back.requestFocus() }.getOrDefault(false)) {
                runCatching { sidebarFocus.requestFocus() }
            }
        }
    }

    val activeContentFocus = if (activeDetail != null) detailFocus else contentFocus
    val hasActiveSong = playerState.song != null

    CompositionLocalProvider(LocalTvChrome provides chrome) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (covered) 0f else 1f }
                .focusProperties { onEnter = { if (covered) cancelFocusChange() } }
                .focusGroup(),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
            ) {
            TvHeaderBar(
                viewModel = viewModel,
                searchFocus = topSearchFocus,
                downToContent = activeContentFocus,
                downToSidebar = sidebarFocus,
                onSearchClick = {
                    select(TvDestination.SEARCH)
                    runCatching { topSearchFocus.requestFocus() }
                },
                onOpenAccount = onOpenAccount,
            )

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                TvLeftSidebar(
                    destination = destination,
                    sidebarFocus = sidebarFocus,
                    topFocus = topSearchFocus,
                    contentFocus = activeContentFocus,
                    bottomFocus = if (hasActiveSong) bottomPlayerFocus else null,
                    onSelect = select,
                    modifier = Modifier
                        .width(TvDimensions.SidebarWidth)
                        .fillMaxHeight()
                        .onFocusChanged { sidebarHasFocus = it.hasFocus },
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = if (activeDetail == null) 1f else 0f }
                            .focusProperties { onEnter = { if (detailStack.isNotEmpty()) cancelFocusChange() } }
                            .focusGroup(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .focusRequester(contentFocus)
                                .focusGroup(),
                        ) {
                            stateHolder.SaveableStateProvider(destination.name) {
                                when (destination) {
                                    TvDestination.HOME -> TvHomeScreen(
                                        viewModel = viewModel,
                                        mediaController = mediaController,
                                        playingSongId = playerState.song?.videoId,
                                        onNavigateToDetail = openDetail,
                                    )
                                    TvDestination.SEARCH -> TvSearchScreen(
                                        viewModel = viewModel,
                                        mediaController = mediaController,
                                        onNavigateToDetail = openDetail,
                                        onNavigateToNowPlaying = openNowPlaying,
                                    )
                                    TvDestination.LIBRARY -> TvLibraryScreen(
                                        viewModel = viewModel,
                                        mediaController = mediaController,
                                        playerState = playerState,
                                        onNavigateToDetail = openDetail,
                                        onNavigateToNowPlaying = openNowPlaying,
                                        onOpenAccount = onOpenAccount,
                                    )
                                    TvDestination.PLAYLISTS -> TvPlaylistsScreen(
                                        viewModel = viewModel,
                                        onNavigateToDetail = openDetail,
                                        onOpenAccount = onOpenAccount,
                                    )
                                    TvDestination.SETTINGS -> TvSettingsScreen(
                                        viewModel = viewModel,
                                        onOpenAccount = onOpenAccount,
                                        onRunSetupAgain = onRunSetupAgain,
                                    )
                                }
                            }
                        }
                    }

                    if (activeDetail != null) {
                        androidx.compose.runtime.key(activeDetail) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .focusRequester(detailFocus)
                                    .focusGroup(),
                            ) {
                                TvDetailScreen(
                                    browseId = activeDetail.browseId,
                                    initialTitle = activeDetail.title,
                                    initialSubtitle = activeDetail.subtitle,
                                    initialThumbnailUrl = activeDetail.thumbnailUrl,
                                    type = activeDetail.type,
                                    viewModel = viewModel,
                                    mediaController = mediaController,
                                    playerState = playerState,
                                    onNavigateToDetail = openDetail,
                                    onNavigateToNowPlaying = openNowPlaying,
                                    onBack = popDetail,
                                )
                            }
                        }
                    }
                }
              }
            AnimatedVisibility(
                visible = hasActiveSong,
                enter = slideInVertically(tween(220)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(160)),
            ) {
                playerState.song?.let { song ->
                    TvBottomPlayerBar(
                        song = song,
                        playerState = playerState,
                        viewModel = viewModel,
                        mediaController = mediaController,
                        upFocus = activeContentFocus,
                        onOpenNowPlaying = openNowPlaying,
                        modifier = Modifier
                            .focusRequester(bottomPlayerFocus)
                            .focusGroup(),
                    )
                }
            }
            }
        }
    }
}

/**
 * Top bar matching the reference design:
 * Mixify logo + wordmark on the left, rounded pill search bar in the center,
 * and circular profile icon on the right.
 */
@Composable
private fun TvHeaderBar(
    viewModel: MainViewModel,
    searchFocus: FocusRequester,
    downToContent: FocusRequester,
    downToSidebar: FocusRequester,
    onSearchClick: () -> Unit,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeColors.current
    val accent = LocalTvAccentColor.current
    val googleAccounts by viewModel.googleAccounts.collectAsState()
    val activeAccountId by viewModel.activeAccountId.collectAsState()
    val activeProfileId by viewModel.activeProfileId.collectAsState()
    val account by viewModel.account.collectAsState()
    val signedIn by viewModel.signedIn.collectAsState()
    val query by viewModel.query.collectAsState()

    val avatarUrl = remember(googleAccounts, activeAccountId, activeProfileId, account) {
        googleAccounts.firstOrNull { it.accountId == activeAccountId }
            ?.profiles?.firstOrNull { it.profileId == activeProfileId }
            ?.avatar
            ?: account?.thumbnailUrl
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(TvDimensions.TopNavBarHeight)
            .padding(top = 8.dp, bottom = 4.dp, start = 24.dp, end = 24.dp),
    ) {
        // Left: Mixify badge + wordmark
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_mixify_launcher_foreground),
                    contentDescription = "Mixify",
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.44f
                            scaleY = 1.44f
                        },
                )
            }
            Text(
                text = "Mixify",
                style = TvType.Title.copy(fontSize = 20.sp, fontWeight = FontWeight.W700),
                color = palette.textPrimary,
            )
        }

        // Center: Rounded Search Bar
        val searchInteraction = remember { MutableInteractionSource() }
        val searchFocused by searchInteraction.collectIsFocusedAsState()
        val searchScale by animateFloatAsState(
            targetValue = if (searchFocused) 1.02f else 1f,
            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
            label = "topSearchScale",
        )
        val searchBg by animateColorAsState(
            targetValue = if (searchFocused) palette.surfaceFocused.copy(alpha = 0.84f) else palette.surface.copy(alpha = 0.72f),
            animationSpec = tween(160),
            label = "topSearchBg",
        )
        val searchBorder by animateColorAsState(
            targetValue = if (searchFocused) accent.copy(alpha = 0.65f) else palette.borderSubtle.copy(alpha = 0.85f),
            animationSpec = tween(160),
            label = "topSearchBorder",
        )

        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val focusManager = androidx.compose.ui.platform.LocalFocusManager.current

        androidx.compose.foundation.text.BasicTextField(
            value = query,
            onValueChange = viewModel::onQueryChange,
            singleLine = true,
            interactionSource = searchInteraction,
            textStyle = TvType.Callout.copy(fontSize = 13.sp, color = if (query.isNotBlank() || searchFocused) palette.textPrimary else palette.textSecondary),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(palette.textPrimary),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { 
                keyboard?.hide()
                viewModel.submitSearch() 
            }),
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(min = 360.dp, max = 490.dp)
                .fillMaxWidth(0.47f)
                .height(40.dp)
                .graphicsLayer {
                    scaleX = searchScale
                    scaleY = searchScale
                }
                .clip(CircleShape)
                .background(searchBg)
                .border(width = if (searchFocused) 1.5.dp else 1.dp, color = searchBorder, shape = CircleShape)
                .focusRequester(searchFocus)
                .focusProperties {
                    down = downToContent
                    left = downToSidebar
                }
                .onFocusChanged { if (it.hasFocus) onSearchClick() }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.nativeKeyEvent.keyCode) {
                        android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                            focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Up); true
                        }
                        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                            focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down); true
                        }
                        android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            keyboard?.show()
                            false // Let BasicTextField process it too
                        }
                        else -> false
                    }
                },
            decorationBox = { innerTextField ->
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Search",
                        tint = if (searchFocused) palette.textPrimary else palette.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isBlank()) {
                            Text(
                                text = "Search for songs, artists, albums, playlists...",
                                style = TvType.Callout.copy(fontSize = 13.sp),
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                }
            }
        )

        // Right: Profile Icon
        TvProfileButton(
            imageUrl = if (signedIn) avatarUrl else null,
            badgeColor = palette.profileBadgeColor,
            accentColor = accent,
            onClick = onOpenAccount,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .focusProperties { down = downToContent },
        )
    }
}

@Composable
private fun TvProfileButton(
    imageUrl: String?,
    badgeColor: Color,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 420f),
        label = "profileScale",
    )
    val ringColor by animateColorAsState(
        targetValue = if (focused) accentColor.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.16f),
        animationSpec = tween(160),
        label = "profileBorder",
    )

    Box(
        modifier = modifier
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (imageUrl.isNullOrBlank()) badgeColor else Color.Transparent)
            .border(width = if (focused) 2.dp else 1.dp, color = ringColor, shape = CircleShape)
            .tvClick(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl.isNullOrBlank()) {
            Icon(
                imageVector = Icons.Rounded.Person,
                contentDescription = "Account",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        } else {
            TvArtwork(url = imageUrl, px = 256, shape = CircleShape, modifier = Modifier.fillMaxSize())
        }
    }
}

/**
 * Left navigation sidebar with Home, Search, Library, Playlists, divider, Settings.
 * Uses subtle, faded theme-reactive highlights rather than neon glow.
 */
@Composable
private fun TvLeftSidebar(
    destination: TvDestination,
    sidebarFocus: FocusRequester,
    topFocus: FocusRequester,
    contentFocus: FocusRequester,
    bottomFocus: FocusRequester?,
    onSelect: (TvDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeColors.current
    val primaryItems = remember {
        listOf(TvDestination.HOME, TvDestination.SEARCH, TvDestination.LIBRARY, TvDestination.PLAYLISTS)
    }

    Column(
        modifier = modifier
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)
            .focusRestorer(sidebarFocus)
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        primaryItems.forEachIndexed { index, item ->
            TvSidebarNavItem(
                item = item,
                selected = destination == item,
                onClick = { onSelect(item) },
                modifier = Modifier
                    .then(if (destination == item) Modifier.focusRequester(sidebarFocus) else Modifier)
                    .focusProperties {
                        right = contentFocus
                        if (index == 0) up = topFocus
                    },
            )
        }

        HorizontalDivider(
            color = palette.borderSubtle.copy(alpha = 0.55f),
            thickness = 1.dp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
        )

        TvSidebarNavItem(
            item = TvDestination.SETTINGS,
            selected = destination == TvDestination.SETTINGS,
            onClick = { onSelect(TvDestination.SETTINGS) },
            modifier = Modifier
                .then(if (destination == TvDestination.SETTINGS) Modifier.focusRequester(sidebarFocus) else Modifier)
                .focusProperties {
                    right = contentFocus
                    if (bottomFocus != null) down = bottomFocus
                },
        )
    }
}

@Composable
private fun TvSidebarNavItem(
    item: TvDestination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val palette = TvThemeColors.current
    val accent = LocalTvAccentColor.current
    val shape = RoundedCornerShape(12.dp)

    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "sidebarItemScale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            selected && focused -> accent.copy(alpha = 0.28f)
            selected -> accent.copy(alpha = 0.19f)
            focused -> Color.White.copy(alpha = 0.11f)
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "sidebarItemBg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            selected && focused -> accent.copy(alpha = 0.62f)
            focused -> Color.White.copy(alpha = 0.28f)
            selected -> accent.copy(alpha = 0.34f)
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "sidebarItemBorder",
    )
    val contentColor = when {
        selected || focused -> palette.textPrimary
        else -> palette.textPrimary.copy(alpha = 0.78f)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = shape)
            .tvClick(interaction, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = item.icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = item.label,
            style = TvType.Body.copy(
                fontSize = 14.5.sp,
                fontWeight = if (selected) FontWeight.W600 else FontWeight.W500,
            ),
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Persistent bottom music player matching the reference design:
 * Artwork + track info (opens full Now Playing), playback controls
 * (shuffle, prev, play/pause, next, repeat), interactive progress bar with
 * elapsed/duration timestamps, and queue + favorite buttons.
 */
@Composable
private fun TvBottomPlayerBar(
    song: com.mixify.music.data.model.Song,
    playerState: PlayerState,
    viewModel: MainViewModel,
    mediaController: MediaController?,
    upFocus: FocusRequester,
    onOpenNowPlaying: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeColors.current
    val accent = LocalTvAccentColor.current
    val shuffle by QueueShuffle.enabled.collectAsState()
    val likeOverrides by LikeState.overrides.collectAsState()
    val likedSongs by viewModel.likeStatuses.collectAsState()
    val isLiked = likeOverrides[song.videoId] == LikeStatus.LIKE ||
        (likeOverrides[song.videoId] == null && likedSongs[song.videoId] == LikeStatus.LIKE)

    val lyricsOn by AppSettings.syncedLyrics.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val audioManager = remember { context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager }
    var isMuted by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(88.dp)
            .background(Color(0xFF151515).copy(alpha = 0.98f))
            .drawBehind { drawRect(color = accent.copy(alpha = 0.05f)) },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left: Artwork, title, artist (clickable -> opens Now Playing)
                val infoInteraction = remember { MutableInteractionSource() }
                val infoFocused by infoInteraction.collectIsFocusedAsState()
                val infoBg by animateColorAsState(
                    targetValue = if (infoFocused) Color.White.copy(alpha = 0.12f) else Color.Transparent,
                    animationSpec = tween(150),
                    label = "dockInfoBg",
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 24.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(infoBg)
                        .focusProperties { up = upFocus }
                        .tvClick(infoInteraction, onClick = onOpenNowPlaying)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    TvArtwork(
                        url = song.thumbnailUrl,
                        px = 160,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.size(52.dp),
                    )
                    Column {
                        Text(
                            text = song.title,
                            style = TvType.Body.copy(fontSize = 14.sp, fontWeight = FontWeight.W600),
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (song.artist.isNotBlank()) {
                            Text(
                                text = song.artist,
                                style = TvType.Caption.copy(fontSize = 12.sp),
                                color = Color.White.copy(alpha = 0.6f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Centre: Playback controls
                val solidPrevious = remember {
                    androidx.compose.ui.graphics.vector.ImageVector.Builder(
                        name = "SolidPrevious", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
                    ).apply {
                        path(fill = androidx.compose.ui.graphics.SolidColor(Color.White)) {
                            moveTo(11.5f, 12f)
                            lineTo(20f, 19f)
                            lineTo(20f, 5f)
                            close()
                            moveTo(2.5f, 12f)
                            lineTo(11f, 19f)
                            lineTo(11f, 5f)
                            close()
                        }
                    }.build()
                }
                val solidNext = remember {
                    androidx.compose.ui.graphics.vector.ImageVector.Builder(
                        name = "SolidNext", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
                    ).apply {
                        path(fill = androidx.compose.ui.graphics.SolidColor(Color.White)) {
                            moveTo(12.5f, 12f)
                            lineTo(4f, 5f)
                            lineTo(4f, 19f)
                            close()
                            moveTo(21.5f, 12f)
                            lineTo(13f, 5f)
                            lineTo(13f, 19f)
                            close()
                        }
                    }.build()
                }
                val solidPlay = remember {
                    androidx.compose.ui.graphics.vector.ImageVector.Builder(
                        name = "SolidPlay", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
                    ).apply {
                        path(fill = androidx.compose.ui.graphics.SolidColor(Color.White)) {
                            moveTo(6f, 4f)
                            lineTo(21f, 12f)
                            lineTo(6f, 20f)
                            close()
                        }
                    }.build()
                }
                val solidPause = remember {
                    androidx.compose.ui.graphics.vector.ImageVector.Builder(
                        name = "SolidPause", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f
                    ).apply {
                        path(fill = androidx.compose.ui.graphics.SolidColor(Color.White)) {
                            moveTo(7.5f, 4f)
                            lineTo(9.5f, 4f)
                            quadTo(11f, 4f, 11f, 5.5f)
                            lineTo(11f, 18.5f)
                            quadTo(11f, 20f, 9.5f, 20f)
                            lineTo(7.5f, 20f)
                            quadTo(6f, 20f, 6f, 18.5f)
                            lineTo(6f, 5.5f)
                            quadTo(6f, 4f, 7.5f, 4f)
                            close()
                            
                            moveTo(14.5f, 4f)
                            lineTo(16.5f, 4f)
                            quadTo(18f, 4f, 18f, 5.5f)
                            lineTo(18f, 18.5f)
                            quadTo(18f, 20f, 16.5f, 20f)
                            lineTo(14.5f, 20f)
                            quadTo(13f, 20f, 13f, 18.5f)
                            lineTo(13f, 5.5f)
                            quadTo(13f, 4f, 14.5f, 4f)
                            close()
                        }
                    }.build()
                }

                Row(
                    modifier = Modifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TvMiniControlButton(
                        icon = MixifyIcons.Shuffle,
                        contentDescription = "Shuffle",
                        active = shuffle,
                        activeTint = accent,
                        size = 40.dp,
                        iconSize = 18.dp,
                        onClick = { mediaController?.toggleShuffle() },
                    )
                    TvMiniControlButton(
                        icon = solidPrevious,
                        contentDescription = "Previous",
                        size = 40.dp,
                        iconSize = 20.dp,
                        onClick = { mediaController?.seekToPrevious() },
                    )
                    TvMiniControlButton(
                        icon = if (playerState.isPlaying) solidPause else solidPlay,
                        contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                        emphasized = false,
                        activeTint = accent,
                        size = 48.dp,
                        iconSize = 24.dp,
                        onClick = {
                            mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
                        },
                    )
                    TvMiniControlButton(
                        icon = solidNext,
                        contentDescription = "Next",
                        size = 40.dp,
                        iconSize = 20.dp,
                        onClick = { mediaController?.seekToNextMediaItem() },
                    )
                    TvMiniControlButton(
                        icon = if (playerState.repeatMode == Player.REPEAT_MODE_ONE) null else MixifyIcons.Repeat,
                        badge = if (playerState.repeatMode == Player.REPEAT_MODE_ONE) "1" else null,
                        contentDescription = "Repeat",
                        active = playerState.repeatMode != Player.REPEAT_MODE_OFF,
                        activeTint = accent,
                        size = 40.dp,
                        iconSize = 18.dp,
                        onClick = {
                            mediaController?.let {
                                val next = when (it.repeatMode) {
                                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                    else -> Player.REPEAT_MODE_OFF
                                }
                                AppSettings.setRepeatMode(next)
                                it.repeatMode = next
                            }
                        },
                    )
                }

                // Right: Favourite, Full Screen, Volume
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TvMiniControlButton(
                            icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (isLiked) "Unlike" else "Like",
                            active = isLiked,
                            activeTint = TvGlass.AppleRed,
                            size = 40.dp,
                            iconSize = 18.dp,
                            onClick = { viewModel.toggleLike(song.videoId, song) },
                        )
                        TvMiniControlButton(
                            icon = Icons.Rounded.Fullscreen,
                            contentDescription = "Full Screen",
                            size = 40.dp,
                            iconSize = 20.dp,
                            onClick = onOpenNowPlaying,
                        )
                        TvMiniControlButton(
                            icon = if (isMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                            contentDescription = if (isMuted) "Unmute" else "Mute",
                            active = isMuted,
                            activeTint = accent,
                            size = 40.dp,
                            iconSize = 18.dp,
                            onClick = {
                                isMuted = !isMuted
                                audioManager?.setStreamMute(android.media.AudioManager.STREAM_MUSIC, isMuted)
                            },
                        )
                    }
                }
            }

            // Thin functional seek bar
            val effectiveDurationMs = remember(playerState.durationMs, song.durationText) {
                if (playerState.durationMs > 0L) playerState.durationMs else parseDurationTextMs(song.durationText)
            }
            TvMiniPlayerProgress(
                position = playerState.position,
                durationMs = effectiveDurationMs,
                isPlaying = playerState.isPlaying,
                onSeekBy = { deltaMs ->
                    val target = (playerState.position.positionMs + deltaMs)
                        .coerceIn(0L, effectiveDurationMs.coerceAtLeast(0L))
                    mediaController?.seekTo(target)
                },
                onTogglePlay = {
                    mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun TvMiniControlButton(
    icon: ImageVector?,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    active: Boolean = false,
    emphasized: Boolean = false,
    activeTint: Color = LocalTvAccentColor.current,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val palette = TvThemeColors.current
    val accent = LocalTvAccentColor.current

    val scale by animateFloatAsState(
        targetValue = if (focused) 1.08f else 1f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 420f),
        label = "miniCtrlScale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            emphasized && focused -> accent.copy(alpha = 0.36f)
            emphasized -> Color.White.copy(alpha = 0.18f)
            focused -> Color.White.copy(alpha = 0.14f)
            else -> Color.Transparent
        },
        animationSpec = tween(140),
        label = "miniCtrlBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused) accent.copy(alpha = 0.65f) else Color.Transparent,
        animationSpec = tween(140),
        label = "miniCtrlBorder",
    )
    val tint = when {
        active -> activeTint
        focused || emphasized -> palette.textPrimary
        else -> palette.textSecondary
    }

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = CircleShape)
            .tvClick(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(iconSize),
            )
        } else if (badge != null) {
            Text(
                text = badge,
                style = TvType.Body.copy(fontSize = 13.sp, fontWeight = FontWeight.W700),
                color = tint,
            )
        }
    }
}

@Composable
private fun TvMiniPlayerProgress(
    position: PlaybackPosition,
    durationMs: Long,
    isPlaying: Boolean,
    onSeekBy: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = TvThemeColors.current
    val accent = LocalTvAccentColor.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) while (true) withFrameNanos { frame.longValue = it }
    }
    val second by remember(position) { derivedStateOf { position.positionMs / 1000L } }
    val barThickness by animateDpAsState(if (focused) 6.dp else 4.dp, tween(150), label = "miniBarThickness")

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = formatClock(second * 1000L),
            style = TvType.Caption.copy(fontSize = 11.5.sp),
            color = if (focused) palette.textPrimary else palette.textSecondary,
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .height(20.dp)
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> { onSeekBy(-10_000L); true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { onSeekBy(10_000L); true }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            onTogglePlay(); true
                        }
                        else -> false
                    }
                }
                .focusable(interactionSource = interaction)
                .drawBehind {
                    val now = frame.longValue
                    val liveMs = if (isPlaying && position.advancing && position.sampledAtNanos != 0L && now != 0L) {
                        val carried = ((now - position.sampledAtNanos) / 1_000_000L).coerceIn(0L, 1_500L)
                        (position.positionMs + carried).coerceAtMost(durationMs.coerceAtLeast(position.positionMs))
                    } else {
                        position.positionMs
                    }
                    val fraction = if (durationMs > 0L) (liveMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                    val h = barThickness.toPx()
                    val top = (size.height - h) / 2f
                    val radius = CornerRadius(h / 2f)
                    drawRoundRect(
                        color = Color.White.copy(alpha = if (focused) 0.28f else 0.18f),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, h),
                        cornerRadius = radius,
                    )
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(0f, top),
                        size = Size(size.width * fraction, h),
                        cornerRadius = radius,
                    )
                    val thumbRadius = if (focused) h * 1.15f else h * 0.95f
                    val thumbX = (size.width * fraction).coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
                    drawCircle(
                        color = Color.White,
                        radius = thumbRadius,
                        center = Offset(thumbX, size.height / 2f),
                    )
                },
        )
        Text(
            text = if (durationMs > 0L) formatClock(durationMs) else "0:00",
            style = TvType.Caption.copy(fontSize = 11.5.sp),
            color = palette.textSecondary,
        )
    }
}

/** The Mixify mark, for the few places that show the app itself. */
@Composable
fun TvAppMark(modifier: Modifier = Modifier, size: Dp = 96.dp) {
    Image(
        painter = painterResource(R.drawable.ic_mixify_launcher_foreground),
        contentDescription = "Mixify",
        modifier = modifier.size(size),
    )
}

private fun parseDurationTextMs(durationText: String?): Long {
    if (durationText.isNullOrBlank()) return 0L
    val parts = durationText.trim().split(':').mapNotNull { it.toLongOrNull() }
    return when (parts.size) {
        2 -> (parts[0] * 60L + parts[1]) * 1000L
        3 -> (parts[0] * 3600L + parts[1] * 60L + parts[2]) * 1000L
        else -> 0L
    }
}
