package com.mixify.music.data.listentogether

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.mixify.music.R
import com.mixify.music.data.DebugLog as Log
import com.mixify.music.data.settings.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class IncomingChatBanner(
    val roomCode: String,
    val messageId: String,
    val senderName: String,
    val senderAvatarUrl: String?,
    val previewText: String,
    val isPreviewHidden: Boolean,
    val sentAtMs: Long,
    val unreadCount: Int,
)

enum class ChatNotificationDelivery {
    SUPPRESS,
    IN_APP_BANNER,
    SYSTEM_NOTIFICATION,
}

data class ChatNotificationPolicyInput(
    val enabled: Boolean,
    val inParty: Boolean,
    val activeRoomCode: String?,
    val eventRoomCode: String,
    val isOwnMessage: Boolean,
    val isChatVisiblyOpen: Boolean,
    val isAppForeground: Boolean,
    val alreadyNotified: Boolean,
)

data class ChatNotificationDisplayContent(
    val title: String,
    val body: String,
    val publicTitle: String,
    val publicBody: String,
    val isPreviewHidden: Boolean,
)

/**
 * Coordinates WhatsApp-style incoming message notifications for Listen Together E2EE chat.
 *
 * Security & privacy invariants:
 * - Triggered ONLY locally after AES-256-GCM decryption and Ed25519 signature verification.
 * - Never sends or logs plaintext message contents or cryptographic keys.
 * - [PendingIntent]s carry only safe routing extras ([PartyChatDeepLink]).
 * - System notifications use [NotificationCompat.VISIBILITY_PRIVATE] with a generic public
 *   version so lock screens never reveal message contents or sender names.
 */
object ListenTogetherChatNotifications {

    const val CHANNEL_ID = "listen_together_chat"
    const val NOTIFICATION_ID = 4202

    private const val TAG = "ListenTogetherChatNotif"
    private const val PREFS = "bitchord_listen_together"
    private const val KEY_PERMISSION_PROMPTED = "chat_notif_permission_prompted"
    private const val MAX_STACKED_MESSAGES = 6
    private const val MAX_NOTIFIED_IDS = 1000

    private val lock = Any()
    private var appContext: Context? = null
    private var activeRoomForStack: String? = null
    private val stackedSystemMessages = mutableListOf<ChatMessage>()
    private val notifiedMessageIds = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val added = super.add(element)
            if (added && size > MAX_NOTIFIED_IDS) {
                val it = iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return added
        }
    }

    @Volatile
    private var appForeground: Boolean = true

    private val _activeBanner = MutableStateFlow<IncomingChatBanner?>(null)
    val activeBanner: StateFlow<IncomingChatBanner?> = _activeBanner.asStateFlow()

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        createNotificationChannel(app)
        cancelSystemNotifications(app)
    }

    fun setAppForeground(foreground: Boolean) {
        appForeground = foreground
    }

    fun onChatVisibilityChanged(visible: Boolean) {
        if (!visible) return
        _activeBanner.value = null
        synchronized(lock) {
            stackedSystemMessages.clear()
        }
        appContext?.let(::cancelSystemNotifications)
    }

    fun onPartyEnded() {
        _activeBanner.value = null
        synchronized(lock) {
            activeRoomForStack = null
            stackedSystemMessages.clear()
            notifiedMessageIds.clear()
        }
        appContext?.let(::cancelSystemNotifications)
    }

    fun dismissBanner() {
        _activeBanner.value = null
    }

    fun onIncomingMessage(
        event: IncomingChatNotification,
        partyState: ListenTogether.State,
        isChatVisiblyOpen: Boolean,
    ) {
        val context = appContext
        val enabled = runCatching { AppSettings.listenTogetherChatNotifications.value }.getOrDefault(true)
        val showPreviews = runCatching { AppSettings.listenTogetherChatPreviews.value }.getOrDefault(true)

        val delivery = synchronized(lock) {
            val alreadyNotified = notifiedMessageIds.contains(event.message.messageId)
            val evaluated = evaluateDelivery(
                ChatNotificationPolicyInput(
                    enabled = enabled,
                    inParty = partyState.inParty,
                    activeRoomCode = partyState.code,
                    eventRoomCode = event.roomCode,
                    isOwnMessage = event.message.isOwn,
                    isChatVisiblyOpen = isChatVisiblyOpen,
                    isAppForeground = appForeground,
                    alreadyNotified = alreadyNotified,
                ),
            )
            if (evaluated != ChatNotificationDelivery.SUPPRESS) {
                notifiedMessageIds.add(event.message.messageId)
                if (activeRoomForStack != event.roomCode) {
                    activeRoomForStack = event.roomCode
                    stackedSystemMessages.clear()
                }
                if (evaluated == ChatNotificationDelivery.SYSTEM_NOTIFICATION) {
                    stackedSystemMessages.add(event.message)
                    while (stackedSystemMessages.size > MAX_STACKED_MESSAGES) {
                        stackedSystemMessages.removeAt(0)
                    }
                }
            }
            evaluated
        }

        when (delivery) {
            ChatNotificationDelivery.SUPPRESS -> Unit
            ChatNotificationDelivery.IN_APP_BANNER -> {
                Log.d(
                    TAG,
                    "Showing in-app chat banner room=${event.roomCode} msgId=${event.message.messageId} " +
                        "epoch=${event.message.epoch} unread=${event.unreadCount}",
                )
                _activeBanner.value = formatBanner(event, showPreviews = showPreviews)
            }
            ChatNotificationDelivery.SYSTEM_NOTIFICATION -> {
                _activeBanner.value = null
                if (context != null) {
                    val snapshot = synchronized(lock) { stackedSystemMessages.toList() }
                    Log.d(
                        TAG,
                        "Posting system chat notification room=${event.roomCode} msgId=${event.message.messageId} " +
                            "epoch=${event.message.epoch} unread=${event.unreadCount} stacked=${snapshot.size}",
                    )
                    postSystemNotification(
                        context = context,
                        event = event,
                        stackedMessages = snapshot,
                        showPreviews = showPreviews,
                    )
                }
            }
        }
    }

    internal fun evaluateDelivery(input: ChatNotificationPolicyInput): ChatNotificationDelivery {
        if (!input.enabled) return ChatNotificationDelivery.SUPPRESS
        if (!input.inParty || input.activeRoomCode.isNullOrBlank()) return ChatNotificationDelivery.SUPPRESS
        if (!input.activeRoomCode.equals(input.eventRoomCode, ignoreCase = true)) {
            return ChatNotificationDelivery.SUPPRESS
        }
        if (input.isOwnMessage) return ChatNotificationDelivery.SUPPRESS
        if (input.isChatVisiblyOpen) return ChatNotificationDelivery.SUPPRESS
        if (input.alreadyNotified) return ChatNotificationDelivery.SUPPRESS
        return if (input.isAppForeground) {
            ChatNotificationDelivery.IN_APP_BANNER
        } else {
            ChatNotificationDelivery.SYSTEM_NOTIFICATION
        }
    }

    internal fun formatBanner(
        event: IncomingChatNotification,
        showPreviews: Boolean,
    ): IncomingChatBanner = IncomingChatBanner(
        roomCode = event.roomCode,
        messageId = event.message.messageId,
        senderName = event.message.senderName,
        senderAvatarUrl = event.message.senderAvatarUrl,
        previewText = if (showPreviews) event.message.text else HIDDEN_PREVIEW_FALLBACK,
        isPreviewHidden = !showPreviews,
        sentAtMs = event.message.sentAtMs,
        unreadCount = event.unreadCount,
    )

    internal fun formatDisplayContent(
        message: ChatMessage,
        unreadCount: Int,
        showPreviews: Boolean,
    ): ChatNotificationDisplayContent {
        val count = unreadCount.coerceAtLeast(1)
        val publicBody = if (count > 1) {
            "$count new encrypted party messages"
        } else {
            "New encrypted party message"
        }
        return if (showPreviews) {
            ChatNotificationDisplayContent(
                title = "${message.senderName} · Party chat",
                body = message.text,
                publicTitle = "Listen Together",
                publicBody = publicBody,
                isPreviewHidden = false,
            )
        } else {
            ChatNotificationDisplayContent(
                title = "Party chat",
                body = if (count > 1) "$count new encrypted messages" else HIDDEN_PREVIEW_FALLBACK,
                publicTitle = "Listen Together",
                publicBody = publicBody,
                isPreviewHidden = true,
            )
        }
    }

    fun hasPostNotificationsPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun consumeShouldPromptPermissionOnPartyEnter(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (!runCatching { AppSettings.listenTogetherChatNotifications.value }.getOrDefault(true)) return false
        if (hasPostNotificationsPermission(context)) return false
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_PERMISSION_PROMPTED, false)) return false
        prefs.edit().putBoolean(KEY_PERMISSION_PROMPTED, true).apply()
        return true
    }

    fun openChannelNotificationSettings(context: Context) {
        val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL_ID)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appNotifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val appDetailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(channelIntent) }
            .recoverCatching { context.startActivity(appNotifIntent) }
            .recoverCatching { context.startActivity(appDetailsIntent) }
    }

    private fun createNotificationChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.listen_together_chat_notif_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.listen_together_chat_notif_channel_desc)
            enableVibration(true)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        manager.createNotificationChannel(channel)
    }

    private fun postSystemNotification(
        context: Context,
        event: IncomingChatNotification,
        stackedMessages: List<ChatMessage>,
        showPreviews: Boolean,
    ) {
        if (!hasPostNotificationsPermission(context)) return
        createNotificationChannel(context)

        val unreadCount = event.unreadCount.coerceAtLeast(stackedMessages.size.coerceAtLeast(1))
        val display = formatDisplayContent(
            message = event.message,
            unreadCount = unreadCount,
            showPreviews = showPreviews,
        )

        val launchIntent = PartyChatDeepLink.createChatIntent(context, event.roomCode)
        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(display.publicTitle)
            .setContentText(display.publicBody)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(display.title)
            .setContentText(display.body)
            .setWhen(event.message.sentAtMs)
            .setShowWhen(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(true)
            .setNumber(unreadCount)
            .setContentIntent(pendingIntent)

        if (showPreviews) {
            val me = Person.Builder()
                .setName(context.getString(R.string.listen_together_you))
                .setKey("local_user")
                .build()
            val style = NotificationCompat.MessagingStyle(me)
                .setGroupConversation(true)
                .setConversationTitle(context.getString(R.string.listen_together_chat_notif_title))
            val messagesToShow = stackedMessages.ifEmpty { listOf(event.message) }
            messagesToShow.forEach { msg ->
                val sender = Person.Builder()
                    .setName(msg.senderName)
                    .setKey(msg.senderMemberId)
                    .build()
                style.addMessage(msg.text, msg.sentAtMs, sender)
            }
            builder.setStyle(style)
        }

        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing notification permission: ${e.message}")
        }
    }

    private fun cancelSystemNotifications(context: Context) {
        runCatching {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }
    }

    private const val HIDDEN_PREVIEW_FALLBACK = "New encrypted message"
}
