package com.mixify.music.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.mixify.music.R
import com.mixify.music.data.listentogether.IncomingChatBanner
import com.mixify.music.data.listentogether.ListenTogetherChatNotifications
import com.mixify.music.data.settings.AppSettings
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

private const val IN_APP_BANNER_TIMEOUT_MS = 4_500L

/**
 * WhatsApp-style in-app heads-up notification banner shown over Home, Explore, Library,
 * Now Playing, or any non-chat screen when a newly decrypted Listen Together message arrives.
 */
@Composable
fun ListenTogetherChatBannerOverlay(
    onOpenChat: (roomCode: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val banner by ListenTogetherChatNotifications.activeBanner.collectAsStateWithLifecycle()
    val notificationsEnabled by AppSettings.listenTogetherChatNotifications.collectAsStateWithLifecycle()
    val showPreviews by AppSettings.listenTogetherChatPreviews.collectAsStateWithLifecycle()

    LaunchedEffect(notificationsEnabled) {
        if (!notificationsEnabled) {
            ListenTogetherChatNotifications.dismissBanner()
        }
    }

    LaunchedEffect(banner?.messageId) {
        val current = banner ?: return@LaunchedEffect
        delay(IN_APP_BANNER_TIMEOUT_MS.milliseconds)
        if (ListenTogetherChatNotifications.activeBanner.value?.messageId == current.messageId) {
            ListenTogetherChatNotifications.dismissBanner()
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = banner != null && notificationsEnabled,
            enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        ) {
            val active = banner ?: return@AnimatedVisibility
            ChatHeadsUpBannerCard(
                banner = active,
                showPreviews = showPreviews,
                onClick = {
                    ListenTogetherChatNotifications.dismissBanner()
                    onOpenChat(active.roomCode)
                },
                onDismiss = {
                    ListenTogetherChatNotifications.dismissBanner()
                },
            )
        }
    }
}

@Composable
private fun ChatHeadsUpBannerCard(
    banner: IncomingChatBanner,
    showPreviews: Boolean,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    val displayText = if (showPreviews && !banner.isPreviewHidden) {
        banner.previewText
    } else {
        stringResource(R.string.listen_together_chat_notif_hidden_preview)
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 16.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .pointerInput(banner.messageId) {
                var cumulativeDrag = 0f
                detectVerticalDragGestures(
                    onDragEnd = { cumulativeDrag = 0f },
                    onDragCancel = { cumulativeDrag = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        cumulativeDrag += dragAmount
                        if (cumulativeDrag < -40f) {
                            onDismiss()
                        }
                    },
                )
            }
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp)) {
                if (banner.senderAvatarUrl != null) {
                    AsyncImage(
                        model = banner.senderAvatarUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = banner.senderName.take(1).uppercase(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(10.dp),
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = banner.senderName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "· ${stringResource(R.string.listen_together_chat_notif_title)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    if (banner.unreadCount > 1) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "${banner.unreadCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (showPreviews && !banner.isPreviewHidden) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
