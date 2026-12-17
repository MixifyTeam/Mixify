package com.mixify.music.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.mixify.music.R
import com.mixify.music.data.listentogether.ChatConnectionStatus
import com.mixify.music.data.listentogether.ChatMessage
import com.mixify.music.data.listentogether.ChatUiState
import com.mixify.music.data.listentogether.ListenTogetherChatCrypto
import com.mixify.music.ui.icons.SfIcons
import kotlinx.coroutines.launch

private val QUICK_EMOJIS = listOf("🔥", "❤️", "🎵", "🙌", "😂", "✨")
private const val GROUPING_GAP_MS = 2 * 60_000L

@Composable
internal fun PartyChatCard(
    chatState: ChatUiState,
    memberCount: Int,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Boolean,
    onClearError: () -> Unit,
    onRetryEncryption: () -> Unit = {},
    onExpand: () -> Unit,
) {
    var showSecurityInfo by remember { mutableStateOf(false) }

    if (showSecurityInfo) {
        ChatSecurityDialog(
            chatState = chatState,
            onDismiss = { showSecurityInfo = false },
        )
    }

    SettingsGroup(
        header = stringResource(R.string.listen_together_chat_header),
        footer = stringResource(R.string.listen_together_chat_footer),
    ) {
        // Card header bar: E2EE status pill, unread indicator, and expand action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = ROW_INSET, end = 8.dp, top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChatSecurityStatusPill(
                status = chatState.status,
                onClick = { showSecurityInfo = true },
            )
            Spacer(Modifier.weight(1f))
            if (chatState.unreadCount > 0) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.listen_together_chat_unread, chatState.unreadCount),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = "$memberCount",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 2.dp),
            )
            IconButton(
                onClick = onExpand,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = SfIcons.Fullscreen,
                    contentDescription = stringResource(R.string.listen_together_chat_expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        ChatWarningAndErrorBanners(
            chatState = chatState,
            onClearError = onClearError,
            onRetryEncryption = onRetryEncryption,
        )

        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

        ChatMessageViewport(
            messages = chatState.messages,
            modifier = Modifier
                .fillMaxWidth()
                .height(216.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)),
        )

        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))

        QuickEmojiStrip(
            enabled = chatState.canSend,
            onEmojiPick = { emoji ->
                val next = (draft + emoji).take(ListenTogetherChatCrypto.MAX_MESSAGE_CHARS)
                onDraftChange(next)
            },
        )

        ChatComposerRow(
            chatState = chatState,
            draft = draft,
            onDraftChange = onDraftChange,
            onSend = onSend,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PartyChatSheet(
    chatState: ChatUiState,
    memberCount: Int,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Boolean,
    onClearError: () -> Unit,
    onRetryEncryption: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSecurityInfo by remember { mutableStateOf(false) }

    if (showSecurityInfo) {
        ChatSecurityDialog(
            chatState = chatState,
            onDismiss = { showSecurityInfo = false },
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .imePadding()
                .navigationBarsPadding(),
        ) {
            // Sheet header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.listen_together_chat_header),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChatSecurityStatusPill(
                            status = chatState.status,
                            onClick = { showSecurityInfo = true },
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "$memberCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cancel),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            ChatWarningAndErrorBanners(
                chatState = chatState,
                onClearError = onClearError,
                onRetryEncryption = onRetryEncryption,
            )

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

            ChatMessageViewport(
                messages = chatState.messages,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.35f)),
            )

            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)

            QuickEmojiStrip(
                enabled = chatState.canSend,
                onEmojiPick = { emoji ->
                    val next = (draft + emoji).take(ListenTogetherChatCrypto.MAX_MESSAGE_CHARS)
                    onDraftChange(next)
                },
            )

            ChatComposerRow(
                chatState = chatState,
                draft = draft,
                onDraftChange = onDraftChange,
                onSend = onSend,
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun ChatSecurityStatusPill(
    status: ChatConnectionStatus,
    onClick: () -> Unit,
) {
    val (bg, fg, labelRes) = when (status) {
        ChatConnectionStatus.ENCRYPTED -> Triple(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
            MaterialTheme.colorScheme.primary,
            R.string.listen_together_chat_status_encrypted,
        )
        ChatConnectionStatus.SECURING -> Triple(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.onSurfaceVariant,
            R.string.listen_together_chat_status_securing,
        )
        ChatConnectionStatus.CONNECTING -> Triple(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.onSurfaceVariant,
            R.string.listen_together_chat_status_connecting,
        )
        ChatConnectionStatus.KEY_ERROR -> Triple(
            MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
            MaterialTheme.colorScheme.error,
            R.string.listen_together_chat_status_key_error,
        )
        ChatConnectionStatus.DISCONNECTED -> Triple(
            MaterialTheme.colorScheme.surface,
            MaterialTheme.colorScheme.onSurfaceVariant,
            R.string.listen_together_chat_status_disconnected,
        )
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (status == ChatConnectionStatus.ENCRYPTED) {
                Icons.Rounded.VerifiedUser
            } else {
                Icons.Rounded.Lock
            },
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(13.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ChatWarningAndErrorBanners(
    chatState: ChatUiState,
    onClearError: () -> Unit,
    onRetryEncryption: () -> Unit,
) {
    if (chatState.keyWarningMemberIds.isNotEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f))
                .padding(horizontal = ROW_INSET, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = SfIcons.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.listen_together_chat_key_warning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }

    val isKeyError = chatState.status == ChatConnectionStatus.KEY_ERROR
    val err = chatState.errorMessage?.takeIf { it.isNotBlank() }
    if (err != null || isKeyError) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f))
                .padding(start = ROW_INSET, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = err ?: stringResource(R.string.listen_together_chat_placeholder_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
            if (isKeyError) {
                TextButton(
                    onClick = onRetryEncryption,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.listen_together_chat_retry),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            if (err != null && !isKeyError) {
                IconButton(
                    onClick = onClearError,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatMessageViewport(
    messages: List<ChatMessage>,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var lastObservedCount by remember { mutableIntStateOf(messages.size) }
    var showJumpPill by remember { mutableStateOf(false) }

    val isAtBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount == 0 || lastVisible >= info.totalItemsCount - 2
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty() && messages.size > lastObservedCount) {
            val latest = messages.last()
            if (isAtBottom || latest.isOwn) {
                listState.animateScrollToItem(messages.lastIndex)
                showJumpPill = false
            } else {
                showJumpPill = true
            }
        } else if (messages.isEmpty()) {
            showJumpPill = false
        }
        lastObservedCount = messages.size
    }

    LaunchedEffect(isAtBottom) {
        if (isAtBottom) showJumpPill = false
    }

    Box(modifier = modifier) {
        if (messages.isEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(26.dp),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.listen_together_chat_empty_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.listen_together_chat_empty_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
            ) {
                itemsIndexed(
                    items = messages,
                    key = { _, msg -> msg.messageId },
                ) { index, msg ->
                    val prev = messages.getOrNull(index - 1)
                    val showSenderHeader = !msg.isOwn && (
                        prev == null ||
                            prev.senderMemberId != msg.senderMemberId ||
                            (msg.sentAtMs - prev.sentAtMs) > GROUPING_GAP_MS
                        )
                    ChatBubbleRow(
                        message = msg,
                        showSenderHeader = showSenderHeader,
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = showJumpPill,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
        ) {
            Surface(
                onClick = {
                    scope.launch {
                        if (messages.isNotEmpty()) {
                            listState.animateScrollToItem(messages.lastIndex)
                        }
                        showJumpPill = false
                    }
                },
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shadowElevation = 4.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(R.string.listen_together_chat_new_messages),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChatBubbleRow(
    message: ChatMessage,
    showSenderHeader: Boolean,
) {
    val timeLabel = remember(message.sentAtMs) {
        DateFormat.format("HH:mm", message.sentAtMs).toString()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (showSenderHeader) 6.dp else 0.dp),
        horizontalAlignment = if (message.isOwn) Alignment.End else Alignment.Start,
    ) {
        if (showSenderHeader) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 4.dp, bottom = 3.dp),
            ) {
                SenderMiniAvatar(
                    name = message.senderName,
                    avatarUrl = message.senderAvatarUrl,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = message.senderName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        val bubbleShape = if (message.isOwn) {
            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
        } else {
            RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
        }

        val containerColor = if (message.isOwn) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surface
        }
        val textColor = if (message.isOwn) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurface
        }
        val timeColor = if (message.isOwn) {
            MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.72f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }

        Box(
            modifier = Modifier
                .widthIn(max = 290.dp)
                .clip(bubbleShape)
                .background(containerColor)
                .then(
                    if (!message.isOwn) {
                        Modifier.border(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f), bubbleShape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(horizontalAlignment = if (message.isOwn) Alignment.End else Alignment.Start) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = textColor,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                    color = timeColor,
                )
            }
        }
    }
}

@Composable
private fun SenderMiniAvatar(name: String, avatarUrl: String?) {
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (!avatarUrl.isNullOrBlank()) {
            AsyncImage(
                model = avatarUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(18.dp).clip(CircleShape),
            )
        } else {
            Text(
                text = name.take(1).uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun QuickEmojiStrip(
    enabled: Boolean,
    onEmojiPick: (String) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        QUICK_EMOJIS.forEach { emoji ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(enabled = enabled) { onEmojiPick(emoji) }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = emoji, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun ChatComposerRow(
    chatState: ChatUiState,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: (String) -> Boolean,
) {
    val placeholder = when (chatState.status) {
        ChatConnectionStatus.ENCRYPTED -> stringResource(R.string.listen_together_chat_placeholder)
        ChatConnectionStatus.SECURING -> stringResource(R.string.listen_together_chat_placeholder_securing)
        ChatConnectionStatus.KEY_ERROR -> stringResource(R.string.listen_together_chat_placeholder_error)
        else -> stringResource(R.string.listen_together_chat_placeholder_reconnecting)
    }

    val submit: () -> Unit = {
        if (chatState.canSend && draft.isNotBlank()) {
            if (onSend(draft)) {
                onDraftChange("")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp, max = 108.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(0.75.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { next ->
                        if (next.length <= ListenTogetherChatCrypto.MAX_MESSAGE_CHARS) {
                            onDraftChange(next)
                        } else {
                            onDraftChange(next.take(ListenTogetherChatCrypto.MAX_MESSAGE_CHARS))
                        }
                    },
                    enabled = chatState.canSend,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.width(8.dp))

            val canTapSend = chatState.canSend && draft.isNotBlank()
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (canTapSend) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                    )
                    .clickable(enabled = canTapSend, onClick = submit),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = stringResource(R.string.listen_together_chat_send),
                    tint = if (canTapSend) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    modifier = Modifier.size(19.dp),
                )
            }
        }

        if (draft.length > 800) {
            Text(
                text = stringResource(
                    R.string.listen_together_chat_char_limit,
                    draft.length,
                    ListenTogetherChatCrypto.MAX_MESSAGE_CHARS,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = if (draft.length >= ListenTogetherChatCrypto.MAX_MESSAGE_CHARS) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(top = 4.dp, end = 54.dp),
            )
        }
    }
}

@Composable
private fun ChatSecurityDialog(
    chatState: ChatUiState,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val copyLabel = stringResource(R.string.listen_together_chat_copy_safety_code)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.listen_together_chat_security_title),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.listen_together_chat_security_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val fingerprint = chatState.safetyFingerprint
                if (!fingerprint.isNullOrBlank()) {
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(
                            R.string.listen_together_chat_safety_code,
                            chatState.currentEpoch,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = fingerprint,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("safety_code", fingerprint))
                                Toast.makeText(
                                    context,
                                    copyLabel,
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                        ) {
                            Text(copyLabel)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.wear_os_done))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    )
}
