package com.mixify.music

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.mixify.music.auth.SignedIn
import com.mixify.music.data.OfflinePlaylists
import com.mixify.music.data.lyrics.LyricLine
import com.mixify.music.data.model.LikeStatus
import com.mixify.music.data.model.artworkAt
import com.mixify.music.data.settings.AppSettings
import com.mixify.music.data.settings.LockScreenStyle
import com.mixify.music.playback.PlaybackPosition
import com.mixify.music.playback.rememberMediaController
import com.mixify.music.playback.rememberPlayerState
import com.mixify.music.ui.MainViewModel
import com.mixify.music.ui.player.SyncedLyricsPanel
import com.mixify.music.ui.theme.AccentRed
import com.mixify.music.ui.theme.MixifyTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Full-screen / notification bar lock screen player.
 *
 * Kab dikhti hai: jab screen ON ho, phone locked ho aur gana chal raha ho
 * (PlaybackService ye launch karta hai).
 *
 * Kab band hoti hai: screen OFF hone par, phone unlock hone par (USER_PRESENT),
 * ya "Unlock" dabane par. Screen ko khud ON nahi karti aur screen ko jagaye
 * bhi nahi rakhti, to power button se screen normal band hoti hai.
 */
class LockScreenActivity : ComponentActivity() {

    companion object {
        const val ACTION_CLOSE_LOCK_SCREEN = "com.mixify.music.ACTION_CLOSE_LOCK_SCREEN"

        /** Lock screen abhi khuli hai ya nahi. PlaybackService.onTaskRemoved isse padhta hai. */
        @Volatile
        var isOpen: Boolean = false

        /** Lock screen aakhri baar kab band hui (SystemClock.elapsedRealtime). */
        @Volatile
        var lastClosedAt: Long = 0L

        @Volatile
        var isFinishingLockTask: Boolean = false

        @Volatile
        var finishingLockTaskAt: Long = 0L
    }

    private val viewModel: MainViewModel by viewModels()

    private fun dismissAndFinish() {
        isFinishingLockTask = true
        finishingLockTaskAt = SystemClock.elapsedRealtime()
        finishAndRemoveTask()
    }

    // Screen band ya phone unlock hote hi lock screen hata do.
    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            dismissAndFinish()
        }
    }
    private var closeReceiverRegistered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!AppSettings.customLockScreen.value || AppSettings.lockScreenStyle.value != LockScreenStyle.FULL_SCREEN) {
            dismissAndFinish()
            return
        }
        isOpen = true
        enableEdgeToEdge()
        onBackPressedDispatcher.addCallback(this) {
            dismissAndFinish()
        }

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        notificationManager?.cancel(10023)

        // Sirf keyguard ke upar dikhna hai. Screen ko ON karne wala flag
        // (turnScreenOn) aur KEEP_SCREEN_ON jaan-bujhkar nahi lagaya.
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(ACTION_CLOSE_LOCK_SCREEN)
        }
        try {
            ContextCompat.registerReceiver(
                this, closeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            closeReceiverRegistered = true
        } catch (_: Exception) {
        }

        setContent {
            MixifyTheme(darkTheme = true) {
                LockScreen(
                    viewModel = viewModel,
                    onDismiss = { dismissKeyguardAndFinish() },
                    onFinish = { dismissAndFinish() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!AppSettings.customLockScreen.value || AppSettings.lockScreenStyle.value != LockScreenStyle.FULL_SCREEN) {
            dismissAndFinish()
        }
    }

    private fun dismissKeyguardAndFinish() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (Build.VERSION.SDK_INT >= 26) {
            // PIN / pattern ho to uski screen upar aati hai. Activity tabhi band
            // karo jab unlock ho jaye, warna PIN screen beech me kat sakti hai.
            km.requestDismissKeyguard(
                this,
                object : KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() {
                        dismissAndFinish()
                    }

                    override fun onDismissError() {
                        dismissAndFinish()
                    }
                },
            )
        } else {
            dismissAndFinish()
        }
    }

    override fun onDestroy() {
        if (closeReceiverRegistered) {
            try {
                unregisterReceiver(closeReceiver)
            } catch (_: Exception) {
            }
            closeReceiverRegistered = false
        }
        isOpen = false
        isFinishingLockTask = false
        lastClosedAt = SystemClock.elapsedRealtime()
        super.onDestroy()
    }
}

@Composable
private fun LockScreen(
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onFinish: () -> Unit,
) {
    val controller = rememberMediaController()
    val player = rememberPlayerState(controller)
    val song = player.song
    val lyrics by viewModel.lyrics.collectAsStateWithLifecycle()
    val likes by viewModel.likeStatuses.collectAsStateWithLifecycle()
    val offlineLiked by OfflinePlaylists.liked.collectAsStateWithLifecycle()
    val liked = song?.let { s ->
        val uri = s.localUri
        if (uri != null) uri in offlineLiked else likes[s.videoId] == LikeStatus.LIKE
    } == true
    val lockScreenStyle by AppSettings.lockScreenStyle.collectAsStateWithLifecycle()
    val customLockScreen by AppSettings.customLockScreen.collectAsStateWithLifecycle()

    // Mode switching: if Full Screen mode is disabled or Notification Bar is chosen, close lock screen immediately.
    LaunchedEffect(customLockScreen, lockScreenStyle) {
        if (!customLockScreen || lockScreenStyle != LockScreenStyle.FULL_SCREEN) {
            onFinish()
        }
    }

    val context = LocalContext.current
    val signedIn by SignedIn.state(context).collectAsStateWithLifecycle()
    val canLike = true

    // Finish activity automatically when playback genuinely stops or song queue is empty.
    LaunchedEffect(controller, player.isPlaying, song) {
        if (controller != null) {
            delay(2000)
            val mediaCount = controller.mediaItemCount
            val isEnded = controller.playbackState == androidx.media3.common.Player.STATE_ENDED
            val isIdle = controller.playbackState == androidx.media3.common.Player.STATE_IDLE
            if (isEnded || (mediaCount == 0 && isIdle && !player.isPlaying)) {
                onFinish()
            }
        }
    }

    // Lyrics follow the playing track.
    LaunchedEffect(song?.videoId, player.durationMs) {
        song?.let {
            viewModel.loadLyrics(
                it.videoId, it.title, it.artist,
                player.durationMs.takeIf { ms -> ms > 0L } ?: 0L,
                it.albumName, it.localUri,
            )
        }
    }

    // Clock, refreshed each second.
    var now by remember { mutableStateOf(Date()) }
    LaunchedEffect(Unit) { while (true) { now = Date(); delay(1000) } }
    val timeText = remember(now) { SimpleDateFormat("HH:mm", Locale.getDefault()).format(now) }
    val dateText = remember(now) { SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(now) }

    val positionMs = player.position.positionMs
    var isWide by remember(song?.videoId) { mutableStateOf(false) }
    val isWideCover = isWide && lockScreenStyle == LockScreenStyle.FULL_SCREEN

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Sharp album art, no blur.
        AsyncImage(
            model = song?.artworkAt(1200),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.Center,
            onSuccess = { state ->
                val size = state.painter.intrinsicSize
                if (size.width > 0f && size.height > 0f) {
                    isWide = (size.width / size.height) >= 1.3f
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (isWideCover) {
                        Modifier.graphicsLayer {
                            scaleX = 1.15f
                            scaleY = 1.15f
                        }
                    } else {
                        Modifier
                    },
                ),
        )
        // Light overall dim.
        Box(Modifier.fillMaxSize().background(Color(0x26000000)))
        // Black fade at the top (behind time + lyrics).
        if (isWideCover) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.45f),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.45f)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0xF2000000),
                            0.55f to Color(0xB3000000),
                            1f to Color.Transparent,
                        ),
                    ),
            )
        }
        // Black fade at the bottom (behind title + controls).
        if (isWideCover) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.55f)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.5f to Color.Black.copy(alpha = 0.6f),
                            1f to Color.Black,
                        ),
                    ),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.35f)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.5f to Color(0xB3000000),
                            1f to Color(0xF2000000),
                        ),
                    ),
            )
        }

        when (lockScreenStyle) {
            LockScreenStyle.FULL_SCREEN -> {
                FullScreenLockLayout(
                    timeText = timeText,
                    dateText = dateText,
                    songTitle = song?.title.orEmpty(),
                    songArtist = song?.artist.orEmpty(),
                    lyrics = lyrics,
                    trackKey = song?.videoId.orEmpty(),
                    position = player.position,
                    isPlaying = player.isPlaying,
                    liked = liked,
                    canLike = canLike,
                    onPrevious = { controller?.seekToPrevious() },
                    onPlayPause = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    onNext = { controller?.seekToNext() },
                    onToggleLike = {
                        song?.let { s ->
                            if (s.localUri != null) OfflinePlaylists.toggleLike(s) else viewModel.toggleLike(s.videoId, s)
                        }
                    },
                    onDismiss = onDismiss,
                )
            }
            LockScreenStyle.NOTIFICATION_BAR -> {
                SideEffect { onFinish() }
                NotificationBarLockLayout(
                    timeText = timeText,
                    dateText = dateText,
                    songArtworkUrl = song?.artworkAt(300),
                    songTitle = song?.title.orEmpty(),
                    songArtist = song?.artist.orEmpty(),
                    positionMs = positionMs,
                    durationMs = player.durationMs,
                    isPlaying = player.isPlaying,
                    liked = liked,
                    canLike = canLike,
                    onPrevious = { controller?.seekToPrevious() },
                    onPlayPause = { controller?.let { if (it.isPlaying) it.pause() else it.play() } },
                    onNext = { controller?.seekToNext() },
                    onToggleLike = {
                        song?.let { s ->
                            if (s.localUri != null) OfflinePlaylists.toggleLike(s) else viewModel.toggleLike(s.videoId, s)
                        }
                    },
                    onSeek = { posMs -> controller?.seekTo(posMs) },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun FullScreenLockLayout(
    timeText: String,
    dateText: String,
    songTitle: String,
    songArtist: String,
    lyrics: List<LyricLine>?,
    trackKey: String,
    position: PlaybackPosition,
    isPlaying: Boolean,
    liked: Boolean,
    canLike: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        // Time with the date beside it.
        Row(verticalAlignment = Alignment.Bottom) {
            Text(timeText, color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.W600)
            Spacer(Modifier.width(10.dp))
            Text(
                dateText, color = Color(0xCCFFFFFF), fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }

        Spacer(Modifier.height(24.dp))

        // Synced lyrics panel or fallback title.
        val l = lyrics
        if (l.isNullOrEmpty()) {
            Text(
                songTitle.ifEmpty { "Mixify" },
                color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.W800,
            )
        } else {
            SyncedLyricsPanel(
                lines = l,
                trackKey = trackKey,
                position = position,
                looking = false,
                isPlaying = isPlaying,
                onSeekToLine = {},
                centerFocus = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .clipToBounds()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }

        Spacer(Modifier.weight(1f))

        // Title + artist
        Text(
            songTitle, color = Color.White, fontSize = 16.sp,
            fontWeight = FontWeight.W700, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(
            songArtist, color = Color(0xCCFFFFFF), fontSize = 13.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )

        Spacer(Modifier.height(24.dp))

        // Controls
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.SkipPrevious, "Previous", tint = Color.White,
                modifier = Modifier.size(34.dp).clickable { onPrevious() },
            )
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                "Play/Pause", tint = Color.White,
                modifier = Modifier.size(44.dp).clickable { onPlayPause() },
            )
            Icon(
                Icons.Filled.SkipNext, "Next", tint = Color.White,
                modifier = Modifier.size(34.dp).clickable { onNext() },
            )
            if (canLike) {
                Icon(
                    if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    "Like", tint = if (liked) AccentRed else Color.White,
                    modifier = Modifier.size(28.dp).clickable { onToggleLike() },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        Text(
            "Unlock", color = Color(0x80FFFFFF), fontSize = 12.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onDismiss() },
        )
    }
}

@Composable
private fun NotificationBarLockLayout(
    timeText: String,
    dateText: String,
    songArtworkUrl: Any?,
    songTitle: String,
    songArtist: String,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    liked: Boolean,
    canLike: Boolean,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleLike: () -> Unit,
    onSeek: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        // Time with the date beside it.
        Row(verticalAlignment = Alignment.Bottom) {
            Text(timeText, color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.W600)
            Spacer(Modifier.width(10.dp))
            Text(
                dateText, color = Color(0xCCFFFFFF), fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 14.dp),
            )
        }

        Spacer(Modifier.weight(1f))

        // Compact notification-bar card.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xE61E1E1E))
                .padding(16.dp),
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AsyncImage(
                        model = songArtworkUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.DarkGray),
                    )

                    Spacer(Modifier.width(12.dp))

                    Column(Modifier.weight(1f)) {
                        Text(
                            songTitle.ifEmpty { "Mixify" },
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            songArtist.ifEmpty { "Playing" },
                            color = Color(0xCCFFFFFF),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (canLike) {
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            "Like", tint = if (liked) AccentRed else Color.White,
                            modifier = Modifier.size(24.dp).clickable { onToggleLike() },
                        )
                    }

                    Spacer(Modifier.width(12.dp))

                    Icon(
                        Icons.Filled.SkipPrevious, "Previous", tint = Color.White,
                        modifier = Modifier.size(28.dp).clickable { onPrevious() },
                    )

                    Spacer(Modifier.width(12.dp))

                    Icon(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        "Play/Pause", tint = Color.White,
                        modifier = Modifier.size(36.dp).clickable { onPlayPause() },
                    )

                    Spacer(Modifier.width(12.dp))

                    Icon(
                        Icons.Filled.SkipNext, "Next", tint = Color.White,
                        modifier = Modifier.size(28.dp).clickable { onNext() },
                    )
                }

                Spacer(Modifier.height(8.dp))

                SeekBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeek = onSeek,
                )
            }
        }

        Spacer(Modifier.height(24.dp))

        Text(
            "Unlock", color = Color(0x99FFFFFF), fontSize = 13.sp,
            fontWeight = FontWeight.W500,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onDismiss() },
        )

        Spacer(Modifier.height(8.dp))

        Text(
            "MIXIFY", color = Color(0x66FFFFFF), fontSize = 11.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

@Composable
private fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Long) -> Unit,
) {
    var draggingProgress by remember { mutableStateOf<Float?>(null) }
    val safeDuration = durationMs.coerceAtLeast(1L)
    val currentPosition = draggingProgress ?: positionMs.toFloat()
    val progressPercent = (currentPosition / safeDuration.toFloat()).coerceIn(0f, 1f)

    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = progressPercent,
            onValueChange = { percent ->
                draggingProgress = percent * safeDuration
            },
            onValueChangeFinished = {
                draggingProgress?.let { onSeek(it.toLong()) }
                draggingProgress = null
            },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
            ),
            modifier = Modifier.fillMaxWidth().height(24.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                formatTime(currentPosition.toLong()),
                color = Color(0xCCFFFFFF),
                fontSize = 11.sp,
            )
            Text(
                formatTime(safeDuration),
                color = Color(0xCCFFFFFF),
                fontSize = 11.sp,
            )
        }
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "0:00"
    val totalSeconds = ms / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
}