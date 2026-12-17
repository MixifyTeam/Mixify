package com.mixify.music.data.listentogether

import com.mixify.music.data.DebugLog as Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.util.UUID

/**
 * Manages per-session ephemeral E2EE chat state, key distribution, key rotation on
 * membership changes, message encryption/decryption, replay protection, and ordering.
 *
 * Security invariants:
 * - Keys and messages exist ONLY in volatile memory for the active party session and are
 *   wiped on [reset].
 * - Never logs plaintext message text or cryptographic keys.
 * - Never falls back to unencrypted chat when key exchange fails or times out.
 * - New members trigger immediate group key rotation and never receive earlier epoch keys.
 * - Departing or kicked members trigger immediate group key rotation and are excluded.
 */
internal class ListenTogetherChatSession(
    private val sendFrame: (JsonObject) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onIncomingNotification: (IncomingChatNotification) -> Unit = {},
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val lock = Any()
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var roomCode: String? = null
    private var localMember: PartyMember? = null
    private var membersById: Map<String, PartyMember> = emptyMap()
    private var connectionLive: Boolean = false

    private var sessionKeys: ListenTogetherChatCrypto.SessionKeys? = null
    private var keySeq: Long = 1L

    private class VerifiedPeerKey(
        val identityPub: ByteArray,
        val dhPub: ByteArray,
        val keySeq: Long,
    )

    private val verifiedPeers = mutableMapOf<String, VerifiedPeerKey>()
    private val keyWarningMemberIds = mutableSetOf<String>()

    // Epoch -> 32-byte AES-256 room key
    private val epochKeys = LinkedHashMap<Long, ByteArray>()
    private var currentEpoch: Long = 0L
    private var maxSeenEpoch: Long = 0L
    private var joinedEpochFloor: Long = 0L
    private var currentEpochUsedForMessages: Boolean = false
    private var currentEpochAuthorizedMembers: Set<String> = emptySet()
    private var distributedToInCurrentEpoch: MutableSet<String> = mutableSetOf()
    private var awaitingRotationFromRemovedMember: Boolean = false

    // Bounded handshake retry / timeout state
    private var securingStartedAtMs: Long = 0L
    private var lastHandshakeRetryAtMs: Long = 0L
    private var handshakeRetryCount: Int = 0
    private var hostSyncRetryCount: Int = 0
    private var lastHostSyncRetryAtMs: Long = 0L
    private var handshakeTimedOut: Boolean = false
    private var receivedPeerChatFrame: Boolean = false
    private var lastLoggedStatus: ChatConnectionStatus? = null

    private var localSenderSeq: Long = 0L
    private val seenMessageIds = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val added = super.add(element)
            if (added && size > MAX_SEEN_MESSAGE_IDS) {
                val it = iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            return added
        }
    }

    // Keyed by "$senderMemberId:$epoch" -> set of seen senderSeq values for replay prevention
    private val seenSeqsBySenderEpoch = mutableMapOf<String, MutableSet<Long>>()

    private data class PendingFrame(
        val receivedAtMs: Long,
        val senderMemberId: String,
        val epoch: Long,
        val frame: ChatMessageWireFrame,
    )

    private class PendingAnnounce(
        val receivedAtMs: Long,
        val identityPub: ByteArray,
        val dhPub: ByteArray,
        val frame: ChatKeyAnnounceFrame,
    )

    private data class PendingKeyDist(
        val receivedAtMs: Long,
        val frame: ChatKeyDistFrame,
    )

    private val pendingMessages = mutableListOf<PendingFrame>()
    private val pendingKeyAnnounces = linkedMapOf<String, PendingAnnounce>()
    private val pendingKeyDist = mutableListOf<PendingKeyDist>()
    private val pendingNotifications = mutableListOf<IncomingChatNotification>()

    private var appForeground: Boolean = true
    private var chatObscured: Boolean = false

    fun setPanelOpen(open: Boolean) {
        synchronized(lock) {
            updateVisibilityLocked(panelOpen = open)
        }
    }

    fun setAppForeground(foreground: Boolean) {
        synchronized(lock) {
            updateVisibilityLocked(foreground = foreground)
        }
    }

    fun setChatObscured(obscured: Boolean) {
        synchronized(lock) {
            updateVisibilityLocked(obscured = obscured)
        }
    }

    fun isChatVisiblyOpen(): Boolean = synchronized(lock) {
        isChatVisibleLocked()
    }

    private fun isChatVisibleLocked(): Boolean =
        _state.value.isPanelOpen && appForeground && !chatObscured

    private fun updateVisibilityLocked(
        panelOpen: Boolean = _state.value.isPanelOpen,
        foreground: Boolean = appForeground,
        obscured: Boolean = chatObscured,
    ) {
        appForeground = foreground
        chatObscured = obscured
        val visible = panelOpen && foreground && !obscured
        _state.update { current ->
            current.copy(
                isPanelOpen = panelOpen,
                unreadCount = if (visible) 0 else current.unreadCount,
            )
        }
    }

    private fun drainPendingNotificationsLocked(): List<IncomingChatNotification> {
        if (pendingNotifications.isEmpty()) return emptyList()
        val drained = pendingNotifications.toList()
        pendingNotifications.clear()
        return drained
    }

    fun clearError() {
        synchronized(lock) {
            _state.update { it.copy(errorMessage = null) }
        }
    }

    fun setError(message: String?) {
        synchronized(lock) {
            _state.update { it.copy(errorMessage = message) }
        }
    }

    fun needsHandshakeTick(): Boolean {
        synchronized(lock) {
            val code = roomCode ?: return false
            val me = localMember ?: return false
            if (!connectionLive || handshakeTimedOut || code.isBlank()) return false
            if (awaitingRotationFromRemovedMember || currentEpoch == 0L || !epochKeys.containsKey(currentEpoch)) {
                return true
            }
            if (me.isHost && hostSyncRetryCount < MAX_HANDSHAKE_RETRIES) {
                return membersById.keys.any { memberId ->
                    memberId != me.memberId &&
                        (!verifiedPeers.containsKey(memberId) || memberId !in distributedToInCurrentEpoch)
                }
            }
            return false
        }
    }

    fun onHandshakeTick() {
        synchronized(lock) {
            val code = roomCode ?: return
            val me = localMember ?: return
            if (!connectionLive || handshakeTimedOut) return

            val now = nowMs()
            val needsEpochKey = awaitingRotationFromRemovedMember ||
                currentEpoch == 0L ||
                !epochKeys.containsKey(currentEpoch)

            if (needsEpochKey) {
                if (securingStartedAtMs == 0L) {
                    securingStartedAtMs = now
                    lastHandshakeRetryAtMs = now
                    return
                }
                if (now - securingStartedAtMs >= HANDSHAKE_TIMEOUT_MS &&
                    handshakeRetryCount >= MAX_HANDSHAKE_RETRIES
                ) {
                    handshakeTimedOut = true
                    val reasonMsg = if (!receivedPeerChatFrame) {
                        "Secure key exchange timed out. The server or another device may not support encrypted chat yet."
                    } else {
                        "Timed out waiting for the host's encryption key. Tap Retry Encryption to try again."
                    }
                    Log.w(
                        TAG,
                        "Chat handshake timed out room=$code member=${me.memberId} host=${me.isHost} " +
                            "epoch=$currentEpoch retries=$handshakeRetryCount peerFrames=$receivedPeerChatFrame",
                    )
                    _state.update { it.copy(errorMessage = reasonMsg) }
                    refreshStatusLocked()
                    return
                }
                if (now - lastHandshakeRetryAtMs >= HANDSHAKE_RETRY_INTERVAL_MS &&
                    handshakeRetryCount < MAX_HANDSHAKE_RETRIES
                ) {
                    handshakeRetryCount++
                    lastHandshakeRetryAtMs = now
                    Log.d(
                        TAG,
                        "Retrying chat handshake attempt=$handshakeRetryCount/$MAX_HANDSHAKE_RETRIES " +
                            "room=$code member=${me.memberId} host=${me.isHost} epoch=$currentEpoch",
                    )
                    publishKeyAnnounce(targetMemberId = null, replyExpected = true)
                    if (me.isHost) {
                        ensureHostEpochAndDistributeLocked()
                    } else {
                        sendKeyRequest(reason = "retry_$handshakeRetryCount", epoch = currentEpoch)
                    }
                    refreshStatusLocked()
                }
                return
            }

            if (me.isHost && hostSyncRetryCount < MAX_HANDSHAKE_RETRIES) {
                val missingVerified = membersById.keys.filter {
                    it != me.memberId && !verifiedPeers.containsKey(it)
                }
                val missingDist = membersById.keys.filter {
                    it != me.memberId && verifiedPeers.containsKey(it) && it !in distributedToInCurrentEpoch
                }
                if ((missingVerified.isNotEmpty() || missingDist.isNotEmpty()) &&
                    now - lastHostSyncRetryAtMs >= HANDSHAKE_RETRY_INTERVAL_MS
                ) {
                    hostSyncRetryCount++
                    lastHostSyncRetryAtMs = now
                    Log.d(
                        TAG,
                        "Host chat sync retry attempt=$hostSyncRetryCount room=$code epoch=$currentEpoch " +
                            "unverified=${missingVerified.size} undistributed=${missingDist.size}",
                    )
                    if (missingVerified.isNotEmpty()) {
                        publishKeyAnnounce(targetMemberId = null, replyExpected = true)
                    }
                    if (missingDist.isNotEmpty()) {
                        ensureHostEpochAndDistributeLocked()
                    }
                }
            }
        }
    }

    fun retryEncryption() {
        synchronized(lock) {
            val code = roomCode ?: return
            val me = localMember ?: return
            val now = nowMs()
            handshakeTimedOut = false
            handshakeRetryCount = 0
            hostSyncRetryCount = 0
            securingStartedAtMs = now
            lastHandshakeRetryAtMs = now
            lastHostSyncRetryAtMs = now
            keySeq++
            _state.update { it.copy(errorMessage = null) }
            Log.i(
                TAG,
                "Manual retryEncryption room=$code member=${me.memberId} host=${me.isHost} " +
                    "epoch=$currentEpoch keySeq=$keySeq live=$connectionLive",
            )
            if (connectionLive) {
                publishKeyAnnounce(targetMemberId = null, replyExpected = true)
                if (me.isHost) {
                    ensureHostEpochAndDistributeLocked()
                } else {
                    sendKeyRequest(reason = "manual_retry", epoch = currentEpoch)
                }
            }
            refreshStatusLocked()
        }
    }

    fun onConnectionStateChanged(connection: ListenTogether.Connection) {
        synchronized(lock) {
            val wasLive = connectionLive
            connectionLive = connection == ListenTogether.Connection.LIVE
            if (roomCode == null) {
                _state.value = ChatUiState(status = ChatConnectionStatus.DISCONNECTED)
                return
            }
            if (connectionLive && !wasLive) {
                val now = nowMs()
                handshakeTimedOut = false
                handshakeRetryCount = 0
                hostSyncRetryCount = 0
                securingStartedAtMs = now
                lastHandshakeRetryAtMs = now
                lastHostSyncRetryAtMs = now
                Log.d(
                    TAG,
                    "Chat transport live room=$roomCode member=${localMember?.memberId} " +
                        "host=${localMember?.isHost == true} epoch=$currentEpoch",
                )
                // Reconnected inside the same session: re-announce public key and verify key sync.
                publishKeyAnnounce(targetMemberId = null, replyExpected = true)
                if (localMember?.isHost == true) {
                    ensureHostEpochAndDistributeLocked()
                } else {
                    sendKeyRequest(reason = "reconnect", epoch = currentEpoch)
                }
            } else if (!connectionLive) {
                securingStartedAtMs = 0L
            }
            refreshStatusLocked()
        }
    }

    fun onWelcome(
        code: String,
        you: PartyMember?,
        members: List<PartyMember>,
        connection: ListenTogether.Connection,
    ) {
        val notificationsToDispatch = synchronized(lock) {
            val isNewParty = roomCode != code || localMember?.memberId != you?.memberId
            if (isNewParty) {
                resetLocked(keepPanelOpen = _state.value.isPanelOpen)
                roomCode = code
                sessionKeys = ListenTogetherChatCrypto.generateSessionKeys()
                keySeq = 1L
            }
            localMember = you
            membersById = members.associateBy { it.memberId }
            connectionLive = connection == ListenTogether.Connection.LIVE

            val keys = sessionKeys
            val me = you
            if (keys != null && me != null) {
                verifiedPeers[me.memberId] = VerifiedPeerKey(
                    identityPub = keys.signPublicBytes.copyOf(),
                    dhPub = keys.dhPublicBytes.copyOf(),
                    keySeq = keySeq,
                )
            }

            if (connectionLive && me != null) {
                val now = nowMs()
                if (securingStartedAtMs == 0L) {
                    securingStartedAtMs = now
                }
                lastHandshakeRetryAtMs = now
                lastHostSyncRetryAtMs = now
                publishKeyAnnounce(targetMemberId = null, replyExpected = true)
            }

            flushPendingKeyAnnouncesLocked()

            if (me?.isHost == true) {
                if (isNewParty || currentEpoch == 0L) {
                    rotateEpochLocked(reason = "host_welcome")
                } else {
                    ensureHostEpochAndDistributeLocked()
                }
            } else if (connectionLive && currentEpoch == 0L) {
                sendKeyRequest(reason = "join", epoch = 0L)
            }

            flushPendingKeyDistLocked()
            flushPendingMessagesLocked()
            Log.d(
                TAG,
                "Chat welcome room=$code member=${me?.memberId} host=${me?.isHost == true} " +
                    "members=${members.size} epoch=$currentEpoch live=$connectionLive",
            )
            refreshStatusLocked()
            drainPendingNotificationsLocked()
        }
        notificationsToDispatch.forEach(onIncomingNotification)
    }

    fun onMembersChanged(members: List<PartyMember>, you: PartyMember?) {
        val notificationsToDispatch = synchronized(lock) {
            val code = roomCode ?: return
            val prevMembers = membersById.keys
            val prevIsHost = localMember?.isHost == true
            membersById = members.associateBy { it.memberId }
            if (you != null) {
                localMember = you
            }
            val me = localMember

            val currentIds = membersById.keys
            val removed = prevMembers - currentIds
            val added = currentIds - prevMembers
            val promotedToHost = !prevIsHost && (me?.isHost == true)

            // Drop pending frames and verification entries for removed members
            if (removed.isNotEmpty()) {
                pendingMessages.removeAll { it.senderMemberId in removed }
                removed.forEach { id ->
                    val dropped = pendingKeyAnnounces.remove(id)
                    dropped?.identityPub?.fill(0)
                    dropped?.dhPub?.fill(0)
                }
                verifiedPeers.keys.removeAll(removed)
                keyWarningMemberIds.removeAll(removed)
            }

            if (added.isNotEmpty()) {
                hostSyncRetryCount = 0
                lastHostSyncRetryAtMs = nowMs()
            }

            flushPendingKeyAnnouncesLocked()

            if (me?.isHost == true) {
                awaitingRotationFromRemovedMember = false
                if (promotedToHost || removed.isNotEmpty() || added.isNotEmpty() || currentEpoch == 0L) {
                    rotateEpochLocked(
                        reason = when {
                            promotedToHost -> "host_promoted"
                            removed.isNotEmpty() -> "member_removed"
                            added.isNotEmpty() -> "member_added"
                            else -> "init"
                        },
                    )
                } else {
                    ensureHostEpochAndDistributeLocked()
                }
            } else {
                if (removed.isNotEmpty()) {
                    // Pause sending under the old epoch briefly until the host pushes the rotated key.
                    awaitingRotationFromRemovedMember = true
                    val now = nowMs()
                    securingStartedAtMs = now
                    lastHandshakeRetryAtMs = now
                    handshakeRetryCount = 0
                    handshakeTimedOut = false
                }
            }

            flushPendingKeyDistLocked()
            flushPendingMessagesLocked()
            Log.d(
                TAG,
                "Chat members updated room=$code count=${currentIds.size} added=${added.size} " +
                    "removed=${removed.size} epoch=$currentEpoch verified=${verifiedPeers.size}",
            )
            refreshStatusLocked()
            drainPendingNotificationsLocked()
        }
        notificationsToDispatch.forEach(onIncomingNotification)
    }

    fun onFrame(kind: String, frame: JsonObject) {
        val notificationsToDispatch = synchronized(lock) {
            when (kind) {
                ChatKeyAnnounceFrame.TYPE -> {
                    val parsed = runCatching { json.decodeFromJsonElement<ChatKeyAnnounceFrame>(frame) }.getOrNull()
                    if (parsed == null) {
                        Log.w(TAG, "Failed to parse chatKeyAnnounce frame")
                        return
                    }
                    handleKeyAnnounceLocked(parsed)
                }
                ChatKeyDistFrame.TYPE -> {
                    val parsed = runCatching { json.decodeFromJsonElement<ChatKeyDistFrame>(frame) }.getOrNull()
                    if (parsed == null) {
                        Log.w(TAG, "Failed to parse chatKeyDist frame")
                        return
                    }
                    handleKeyDistLocked(parsed)
                }
                ChatKeyRequestFrame.TYPE -> {
                    val parsed = runCatching { json.decodeFromJsonElement<ChatKeyRequestFrame>(frame) }.getOrNull()
                    if (parsed == null) {
                        Log.w(TAG, "Failed to parse chatKeyRequest frame")
                        return
                    }
                    handleKeyRequestLocked(parsed)
                }
                ChatMessageWireFrame.TYPE -> {
                    val parsed = runCatching { json.decodeFromJsonElement<ChatMessageWireFrame>(frame) }.getOrNull()
                    if (parsed == null) {
                        Log.w(TAG, "Failed to parse chatMessage frame")
                        return
                    }
                    handleChatMessageLocked(parsed)
                }
            }
            drainPendingNotificationsLocked()
        }
        notificationsToDispatch.forEach(onIncomingNotification)
    }

    fun sendMessage(rawText: String): Result<ChatMessage> {
        synchronized(lock) {
            val code = roomCode
                ?: return Result.failure(IllegalStateException("Join a party before sending chat messages."))
            val me = localMember
                ?: return Result.failure(IllegalStateException("Party membership is not active."))
            val keys = sessionKeys
                ?: return Result.failure(IllegalStateException("Chat keys are not initialized."))
            if (!connectionLive) {
                return Result.failure(IllegalStateException("Reconnecting to party…"))
            }
            if (handshakeTimedOut) {
                return Result.failure(IllegalStateException("Encryption is not established yet. Tap Retry Encryption."))
            }
            if (awaitingRotationFromRemovedMember) {
                return Result.failure(IllegalStateException("Rotating group encryption key…"))
            }
            val epoch = currentEpoch
            val roomKey = epochKeys[epoch]
                ?: return Result.failure(IllegalStateException("Waiting for group encryption key…"))

            val trimmed = rawText.trim()
            if (trimmed.isEmpty()) {
                return Result.failure(IllegalArgumentException("Message cannot be empty."))
            }
            if (trimmed.length > ListenTogetherChatCrypto.MAX_MESSAGE_CHARS) {
                return Result.failure(
                    IllegalArgumentException("Message exceeds ${ListenTogetherChatCrypto.MAX_MESSAGE_CHARS} characters."),
                )
            }
            val sentAtMs = nowMs()
            val payload = ChatPlaintextPayload(
                text = trimmed,
                senderName = me.displayName.ifBlank { "You" },
                sentAtMs = sentAtMs,
            )
            val payloadBytes = json.encodeToString(ChatPlaintextPayload.serializer(), payload).toByteArray(Charsets.UTF_8)
            if (payloadBytes.size > ListenTogetherChatCrypto.MAX_MESSAGE_UTF8_BYTES) {
                return Result.failure(IllegalArgumentException("Message is too large."))
            }

            val messageId = UUID.randomUUID().toString()
            val seq = ++localSenderSeq
            val encrypted = ListenTogetherChatCrypto.encryptMessage(
                roomKey = roomKey,
                senderSignPriv = keys.signPrivate,
                roomCode = code,
                epoch = epoch,
                senderMemberId = me.memberId,
                messageId = messageId,
                senderSeq = seq,
                plaintextPayloadBytes = payloadBytes,
            )
            currentEpochUsedForMessages = true
            seenMessageIds.add(messageId)
            markSeqSeenLocked(me.memberId, epoch, seq)

            val wireFrame = ChatMessageWireFrame(
                senderMemberId = me.memberId,
                messageId = messageId,
                epoch = epoch,
                senderSeq = seq,
                salt = encrypted.saltB64,
                iv = encrypted.ivB64,
                ciphertext = encrypted.ciphertextB64,
                signature = encrypted.signatureB64,
            )
            Log.d(TAG, "SEND chatMessage room=$code epoch=$epoch seq=$seq msgId=$messageId")
            sendFrame(json.encodeToJsonElement(wireFrame).jsonObject)

            val localMsg = ChatMessage(
                messageId = messageId,
                epoch = epoch,
                senderMemberId = me.memberId,
                senderName = payload.senderName,
                senderAvatarUrl = me.avatarUrl,
                text = trimmed,
                sentAtMs = sentAtMs,
                senderSeq = seq,
                isOwn = true,
                verified = true,
            )
            appendMessageLocked(localMsg, incrementUnread = false)
            _state.update { it.copy(errorMessage = null) }
            refreshStatusLocked()
            return Result.success(localMsg)
        }
    }

    fun reset(keepPanelOpen: Boolean = false) {
        synchronized(lock) {
            resetLocked(keepPanelOpen = keepPanelOpen)
        }
    }

    private fun resetLocked(keepPanelOpen: Boolean) {
        sessionKeys?.wipe()
        sessionKeys = null
        epochKeys.values.forEach { it.fill(0) }
        epochKeys.clear()
        verifiedPeers.values.forEach {
            it.identityPub.fill(0)
            it.dhPub.fill(0)
        }
        verifiedPeers.clear()
        pendingKeyAnnounces.values.forEach {
            it.identityPub.fill(0)
            it.dhPub.fill(0)
        }
        pendingKeyAnnounces.clear()
        keyWarningMemberIds.clear()
        pendingMessages.clear()
        pendingKeyDist.clear()
        pendingNotifications.clear()
        seenMessageIds.clear()
        seenSeqsBySenderEpoch.clear()
        roomCode = null
        localMember = null
        membersById = emptyMap()
        connectionLive = false
        currentEpoch = 0L
        maxSeenEpoch = 0L
        joinedEpochFloor = 0L
        currentEpochUsedForMessages = false
        currentEpochAuthorizedMembers = emptySet()
        distributedToInCurrentEpoch.clear()
        awaitingRotationFromRemovedMember = false
        securingStartedAtMs = 0L
        lastHandshakeRetryAtMs = 0L
        handshakeRetryCount = 0
        hostSyncRetryCount = 0
        lastHostSyncRetryAtMs = 0L
        handshakeTimedOut = false
        receivedPeerChatFrame = false
        lastLoggedStatus = null
        localSenderSeq = 0L
        keySeq = 1L
        _state.value = ChatUiState(
            status = ChatConnectionStatus.DISCONNECTED,
            isPanelOpen = keepPanelOpen,
        )
    }

    private fun handleKeyAnnounceLocked(announce: ChatKeyAnnounceFrame) {
        val code = roomCode ?: return
        val me = localMember ?: return
        val senderId = announce.senderMemberId
        if (senderId.isBlank() || senderId == me.memberId) return

        receivedPeerChatFrame = true

        val idPub = runCatching {
            ListenTogetherChatCrypto.decodeB64(announce.identityPub, ListenTogetherChatCrypto.KEY_BYTES)
        }.getOrNull() ?: run {
            Log.w(TAG, "Rejected chatKeyAnnounce with invalid identityPub length sender=$senderId")
            return
        }
        val dhPub = runCatching {
            ListenTogetherChatCrypto.decodeB64(announce.dhPub, ListenTogetherChatCrypto.KEY_BYTES)
        }.getOrNull() ?: run {
            idPub.fill(0)
            Log.w(TAG, "Rejected chatKeyAnnounce with invalid dhPub length sender=$senderId")
            return
        }
        val sig = runCatching {
            ListenTogetherChatCrypto.decodeB64(announce.signature, ListenTogetherChatCrypto.ED25519_SIG_BYTES)
        }.getOrNull() ?: run {
            idPub.fill(0)
            dhPub.fill(0)
            Log.w(TAG, "Rejected chatKeyAnnounce with invalid signature length sender=$senderId")
            return
        }

        val verified = ListenTogetherChatCrypto.verifyKeyAnnounce(
            roomCode = code,
            memberId = senderId,
            identityPub = idPub,
            dhPub = dhPub,
            keySeq = announce.keySeq,
            timestampMs = announce.timestampMs,
            signature = sig,
        )
        if (!verified) {
            idPub.fill(0)
            dhPub.fill(0)
            Log.w(TAG, "Rejected invalid chatKeyAnnounce signature for member=$senderId keySeq=${announce.keySeq}")
            return
        }

        if (!membersById.containsKey(senderId)) {
            pruneExpiredPendingAnnouncesLocked()
            if (pendingKeyAnnounces.size >= MAX_PENDING_ANNOUNCES && !pendingKeyAnnounces.containsKey(senderId)) {
                val oldestKey = pendingKeyAnnounces.entries.firstOrNull()?.key
                if (oldestKey != null) {
                    pendingKeyAnnounces.remove(oldestKey)?.let {
                        it.identityPub.fill(0)
                        it.dhPub.fill(0)
                    }
                }
            }
            pendingKeyAnnounces.remove(senderId)?.let {
                it.identityPub.fill(0)
                it.dhPub.fill(0)
            }
            pendingKeyAnnounces[senderId] = PendingAnnounce(
                receivedAtMs = nowMs(),
                identityPub = idPub,
                dhPub = dhPub,
                frame = announce,
            )
            Log.d(
                TAG,
                "Deferred chatKeyAnnounce pending membership sender=$senderId keySeq=${announce.keySeq}",
            )
            return
        }

        acceptVerifiedAnnounceLocked(senderId, idPub, dhPub, announce)
        flushPendingKeyDistLocked()
        flushPendingMessagesLocked()
        refreshStatusLocked()
    }

    private fun acceptVerifiedAnnounceLocked(
        senderId: String,
        idPub: ByteArray,
        dhPub: ByteArray,
        announce: ChatKeyAnnounceFrame,
    ) {
        val me = localMember ?: return
        val existing = verifiedPeers[senderId]
        if (existing != null && announce.keySeq < existing.keySeq) {
            idPub.fill(0)
            dhPub.fill(0)
            Log.d(TAG, "Ignored stale chatKeyAnnounce sender=$senderId keySeq=${announce.keySeq} < ${existing.keySeq}")
            return
        }
        val keyChanged = existing != null &&
            (!existing.identityPub.contentEquals(idPub) || !existing.dhPub.contentEquals(dhPub))
        if (existing != null && !existing.identityPub.contentEquals(idPub)) {
            // Surface a visible security notice if a member's key unexpectedly changes mid-session.
            keyWarningMemberIds.add(senderId)
        }
        if (existing != null && !keyChanged && announce.keySeq == existing.keySeq) {
            idPub.fill(0)
            dhPub.fill(0)
            Log.d(
                TAG,
                "RECV duplicate chatKeyAnnounce sender=$senderId keySeq=${announce.keySeq} replyExpected=${announce.replyExpected}",
            )
        } else {
            existing?.let {
                it.identityPub.fill(0)
                it.dhPub.fill(0)
            }
            verifiedPeers[senderId] = VerifiedPeerKey(
                identityPub = idPub,
                dhPub = dhPub,
                keySeq = announce.keySeq,
            )
            Log.d(
                TAG,
                "RECV verified chatKeyAnnounce sender=$senderId keySeq=${announce.keySeq} " +
                    "replyExpected=${announce.replyExpected} keyChanged=$keyChanged verifiedCount=${verifiedPeers.size}",
            )
        }

        if (announce.replyExpected && connectionLive) {
            publishKeyAnnounce(targetMemberId = senderId, replyExpected = false)
        }

        if (me.isHost) {
            if (keyChanged) {
                distributedToInCurrentEpoch.remove(senderId)
                rotateEpochLocked(reason = "member_key_changed")
            } else if (senderId !in distributedToInCurrentEpoch) {
                if (currentEpoch == 0L || (currentEpochUsedForMessages && senderId !in currentEpochAuthorizedMembers)) {
                    rotateEpochLocked(reason = "new_member_key_ready")
                } else {
                    currentEpochAuthorizedMembers = currentEpochAuthorizedMembers + senderId
                    distributeCurrentEpochToLocked(listOf(senderId))
                }
            }
        }
    }

    private fun handleKeyDistLocked(dist: ChatKeyDistFrame) {
        val code = roomCode ?: return
        val me = localMember ?: return
        val keys = sessionKeys ?: return
        val hostId = dist.senderMemberId
        if (hostId == me.memberId) return

        receivedPeerChatFrame = true

        val hostMember = membersById[hostId]
        if (hostMember == null) {
            queuePendingKeyDistLocked(dist)
            Log.d(TAG, "Deferred chatKeyDist pending membership sender=$hostId epoch=${dist.epoch}")
            return
        }
        if (!hostMember.isHost) {
            Log.w(TAG, "Rejected chatKeyDist from non-host member=$hostId epoch=${dist.epoch}")
            return
        }

        val hostPeer = verifiedPeers[hostId]
        if (hostPeer == null) {
            queuePendingKeyDistLocked(dist)
            Log.d(TAG, "Deferred chatKeyDist missing host verified key host=$hostId epoch=${dist.epoch}")
            if (connectionLive) {
                publishKeyAnnounce(targetMemberId = hostId, replyExpected = true)
            }
            return
        }

        val hostDhPub = runCatching {
            ListenTogetherChatCrypto.decodeB64(dist.hostDhPub, ListenTogetherChatCrypto.KEY_BYTES)
        }.getOrNull() ?: return
        if (!hostDhPub.contentEquals(hostPeer.dhPub)) {
            Log.w(TAG, "Rejected chatKeyDist with mismatched host DH key host=$hostId epoch=${dist.epoch}")
            return
        }
        val sig = runCatching {
            ListenTogetherChatCrypto.decodeB64(dist.signature, ListenTogetherChatCrypto.ED25519_SIG_BYTES)
        }.getOrNull() ?: return

        val sigValid = ListenTogetherChatCrypto.verifyKeyDistribution(
            hostSignPub = hostPeer.identityPub,
            roomCode = code,
            epoch = dist.epoch,
            hostMemberId = hostId,
            hostDhPub = hostDhPub,
            memberIds = dist.memberIds,
            envelopes = dist.envelopes,
            timestampMs = dist.timestampMs,
            signature = sig,
        )
        if (!sigValid) {
            Log.w(TAG, "Rejected chatKeyDist with invalid host signature host=$hostId epoch=${dist.epoch}")
            return
        }

        if (dist.epoch <= 0L || (joinedEpochFloor > 0L && dist.epoch < joinedEpochFloor)) {
            Log.w(TAG, "Rejected historical epoch=${dist.epoch} below floor=$joinedEpochFloor")
            return
        }
        if (dist.epoch < currentEpoch) {
            // Never downgrade active group encryption epoch.
            return
        }
        if (dist.epoch == currentEpoch && epochKeys.containsKey(dist.epoch)) {
            awaitingRotationFromRemovedMember = false
            handshakeTimedOut = false
            handshakeRetryCount = 0
            securingStartedAtMs = 0L
            refreshStatusLocked()
            return
        }

        val myEnvelope = dist.envelopes.firstOrNull { it.recipientMemberId == me.memberId } ?: run {
            Log.w(TAG, "chatKeyDist epoch=${dist.epoch} did not include envelope for member=${me.memberId}")
            return
        }
        val unwrapped = runCatching {
            ListenTogetherChatCrypto.unwrapGroupKey(
                recipientDhPriv = keys.dhPrivate,
                recipientDhPubBytes = keys.dhPublicBytes,
                hostDhPubBytes = hostDhPub,
                wrapped = myEnvelope,
                roomCode = code,
                epoch = dist.epoch,
                hostMemberId = hostId,
                recipientMemberId = me.memberId,
            )
        }.getOrElse {
            Log.w(TAG, "Failed to unwrap group key epoch=${dist.epoch} host=$hostId")
            _state.update {
                it.copy(
                    status = ChatConnectionStatus.KEY_ERROR,
                    errorMessage = "Could not verify group encryption key. Tap Retry Encryption to try again.",
                )
            }
            return
        }

        storeEpochKeyLocked(dist.epoch, unwrapped)
        if (joinedEpochFloor == 0L) {
            joinedEpochFloor = dist.epoch
        }
        if (dist.epoch > maxSeenEpoch) maxSeenEpoch = dist.epoch
        currentEpoch = dist.epoch
        currentEpochUsedForMessages = false
        currentEpochAuthorizedMembers = dist.memberIds.toSet()
        awaitingRotationFromRemovedMember = false
        handshakeTimedOut = false
        handshakeRetryCount = 0
        securingStartedAtMs = 0L
        localSenderSeq = 0L

        _state.update { it.copy(errorMessage = null) }
        Log.i(TAG, "RECV chatKeyDist installed group key room=$code epoch=${dist.epoch} host=$hostId")
        flushPendingMessagesLocked()
        refreshStatusLocked()
    }

    private fun handleKeyRequestLocked(req: ChatKeyRequestFrame) {
        val me = localMember ?: return
        if (!me.isHost) return
        val requesterId = req.senderMemberId
        if (requesterId.isBlank() || requesterId == me.memberId) return

        receivedPeerChatFrame = true

        if (!membersById.containsKey(requesterId)) {
            Log.d(TAG, "Ignored chatKeyRequest from non-member=$requesterId reason=${req.reason}")
            return
        }
        if (!verifiedPeers.containsKey(requesterId)) {
            Log.d(
                TAG,
                "RECV chatKeyRequest from unverified member=$requesterId reason=${req.reason}; prompting key announce",
            )
            if (connectionLive) {
                publishKeyAnnounce(targetMemberId = requesterId, replyExpected = true)
            }
            return
        }

        Log.d(
            TAG,
            "RECV chatKeyRequest from=$requesterId reason=${req.reason} reqEpoch=${req.epoch} currentEpoch=$currentEpoch",
        )
        if (currentEpoch == 0L) {
            rotateEpochLocked(reason = "request_init")
            return
        }
        if (requesterId in currentEpochAuthorizedMembers || !currentEpochUsedForMessages) {
            currentEpochAuthorizedMembers = currentEpochAuthorizedMembers + requesterId
            distributeCurrentEpochToLocked(listOf(requesterId))
        } else {
            // Never share an already-used epoch key with a member who wasn't part of it.
            rotateEpochLocked(reason = "request_rotate")
        }
    }

    private fun handleChatMessageLocked(wire: ChatMessageWireFrame) {
        val me = localMember ?: return
        val senderId = wire.senderMemberId
        if (senderId.isBlank() || senderId == me.memberId) return
        receivedPeerChatFrame = true
        if (!membersById.containsKey(senderId)) {
            Log.w(TAG, "Dropped chat message from unauthorized non-member=$senderId")
            return
        }
        if (wire.messageId.isBlank() || wire.messageId.length > 128 || wire.epoch <= 0L || wire.senderSeq <= 0L) {
            return
        }
        if (seenMessageIds.contains(wire.messageId)) {
            return
        }
        if (isSeqSeenLocked(senderId, wire.epoch, wire.senderSeq)) {
            return
        }
        if (joinedEpochFloor > 0L && wire.epoch < joinedEpochFloor) {
            return
        }

        val peerKey = verifiedPeers[senderId]
        val roomKey = epochKeys[wire.epoch]
        if (peerKey == null || roomKey == null) {
            if (pendingMessages.size < MAX_PENDING_MESSAGES && wire.epoch >= currentEpoch) {
                pendingMessages.add(PendingFrame(nowMs(), senderId, wire.epoch, wire))
                Log.d(
                    TAG,
                    "Buffered pending chatMessage sender=$senderId epoch=${wire.epoch} " +
                        "hasPeer=${peerKey != null} hasKey=${roomKey != null}",
                )
                if (peerKey == null && connectionLive) {
                    publishKeyAnnounce(targetMemberId = senderId, replyExpected = true)
                }
                if (roomKey == null && !me.isHost && connectionLive) {
                    sendKeyRequest(reason = "pending_msg", epoch = currentEpoch)
                }
            }
            return
        }

        processDecryptedMessageLocked(wire, peerKey, roomKey)
    }

    private fun processDecryptedMessageLocked(
        wire: ChatMessageWireFrame,
        peerKey: VerifiedPeerKey,
        roomKey: ByteArray,
    ): Boolean {
        val code = roomCode ?: return false
        val senderId = wire.senderMemberId
        if (seenMessageIds.contains(wire.messageId) || isSeqSeenLocked(senderId, wire.epoch, wire.senderSeq)) {
            return false
        }
        val plaintextBytes = runCatching {
            ListenTogetherChatCrypto.verifyAndDecryptMessage(
                roomKey = roomKey,
                senderSignPub = peerKey.identityPub,
                roomCode = code,
                epoch = wire.epoch,
                senderMemberId = senderId,
                messageId = wire.messageId,
                senderSeq = wire.senderSeq,
                saltB64 = wire.salt,
                ivB64 = wire.iv,
                ciphertextB64 = wire.ciphertext,
                signatureB64 = wire.signature,
            )
        }.getOrElse {
            Log.w(TAG, "Rejected tampered or unverified chat message from=$senderId epoch=${wire.epoch}")
            return false
        }

        val payload = runCatching {
            json.decodeFromString(ChatPlaintextPayload.serializer(), plaintextBytes.toString(Charsets.UTF_8))
        }.getOrNull() ?: return false

        val cleanText = payload.text.trim()
        if (cleanText.isEmpty() || cleanText.length > ListenTogetherChatCrypto.MAX_MESSAGE_CHARS) {
            return false
        }

        seenMessageIds.add(wire.messageId)
        markSeqSeenLocked(senderId, wire.epoch, wire.senderSeq)
        if (wire.epoch == currentEpoch) {
            currentEpochUsedForMessages = true
        }

        val member = membersById[senderId]
        val msg = ChatMessage(
            messageId = wire.messageId,
            epoch = wire.epoch,
            senderMemberId = senderId,
            senderName = member?.displayName?.takeIf { it.isNotBlank() } ?: payload.senderName.ifBlank { "Listener" },
            senderAvatarUrl = member?.avatarUrl,
            text = cleanText,
            sentAtMs = payload.sentAtMs,
            senderSeq = wire.senderSeq,
            isOwn = false,
            verified = true,
        )
        Log.d(TAG, "RECV verified chatMessage from=$senderId epoch=${wire.epoch} seq=${wire.senderSeq}")
        val chatVisible = isChatVisibleLocked()
        appendMessageLocked(msg, incrementUnread = !chatVisible)
        if (!chatVisible) {
            pendingNotifications.add(
                IncomingChatNotification(
                    roomCode = code,
                    message = msg,
                    unreadCount = _state.value.unreadCount,
                ),
            )
        }
        return true
    }

    private fun pruneExpiredPendingAnnouncesLocked() {
        val cutoff = nowMs() - PENDING_MESSAGE_TTL_MS
        val it = pendingKeyAnnounces.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.receivedAtMs < cutoff) {
                entry.value.identityPub.fill(0)
                entry.value.dhPub.fill(0)
                it.remove()
            }
        }
    }

    private fun flushPendingKeyAnnouncesLocked() {
        pruneExpiredPendingAnnouncesLocked()
        if (pendingKeyAnnounces.isEmpty()) return
        val readyIds = pendingKeyAnnounces.keys.filter { membersById.containsKey(it) }
        readyIds.forEach { senderId ->
            val pending = pendingKeyAnnounces.remove(senderId) ?: return@forEach
            Log.d(TAG, "Flushing deferred chatKeyAnnounce sender=$senderId keySeq=${pending.frame.keySeq}")
            acceptVerifiedAnnounceLocked(senderId, pending.identityPub, pending.dhPub, pending.frame)
        }
    }

    private fun queuePendingKeyDistLocked(dist: ChatKeyDistFrame) {
        val cutoff = nowMs() - PENDING_MESSAGE_TTL_MS
        pendingKeyDist.removeAll { it.receivedAtMs < cutoff }
        pendingKeyDist.removeAll { it.frame.senderMemberId == dist.senderMemberId && it.frame.epoch == dist.epoch }
        if (pendingKeyDist.size >= MAX_PENDING_MESSAGES) {
            pendingKeyDist.removeAt(0)
        }
        pendingKeyDist.add(PendingKeyDist(nowMs(), dist))
    }

    private fun flushPendingKeyDistLocked() {
        if (pendingKeyDist.isEmpty()) return
        val cutoff = nowMs() - PENDING_MESSAGE_TTL_MS
        pendingKeyDist.removeAll { it.receivedAtMs < cutoff }
        if (pendingKeyDist.isEmpty()) return
        val snapshot = pendingKeyDist.toList()
        pendingKeyDist.clear()
        snapshot.forEach { handleKeyDistLocked(it.frame) }
    }

    private fun flushPendingMessagesLocked() {
        if (pendingMessages.isEmpty()) return
        val cutoff = nowMs() - PENDING_MESSAGE_TTL_MS
        pendingMessages.removeAll { it.receivedAtMs < cutoff }
        val iterator = pendingMessages.iterator()
        while (iterator.hasNext()) {
            val pending = iterator.next()
            val peer = verifiedPeers[pending.senderMemberId]
            val key = epochKeys[pending.epoch]
            if (peer != null && key != null) {
                iterator.remove()
                processDecryptedMessageLocked(pending.frame, peer, key)
            }
        }
    }

    private fun rotateEpochLocked(reason: String) {
        val me = localMember ?: return
        if (!me.isHost) return
        val nextEpoch = maxOf(currentEpoch, maxSeenEpoch) + 1L
        val newKey = ListenTogetherChatCrypto.generateGroupKey()
        storeEpochKeyLocked(nextEpoch, newKey)
        currentEpoch = nextEpoch
        maxSeenEpoch = nextEpoch
        if (joinedEpochFloor == 0L) joinedEpochFloor = nextEpoch
        currentEpochUsedForMessages = false
        handshakeTimedOut = false
        handshakeRetryCount = 0
        hostSyncRetryCount = 0
        securingStartedAtMs = 0L
        localSenderSeq = 0L
        val verifiedMembers = membersById.keys
            .filter { it == me.memberId || verifiedPeers.containsKey(it) }
            .toSet()
        currentEpochAuthorizedMembers = verifiedMembers
        distributedToInCurrentEpoch = mutableSetOf(me.memberId)

        val recipients = membersById.keys.filter { it != me.memberId && verifiedPeers.containsKey(it) }
        if (recipients.isNotEmpty() && connectionLive) {
            distributeCurrentEpochToLocked(recipients)
        }
        Log.d(TAG, "Rotated chat group key epoch=$nextEpoch reason=$reason recipients=${recipients.size}")
    }

    private fun ensureHostEpochAndDistributeLocked() {
        val me = localMember ?: return
        if (!me.isHost) return
        if (currentEpoch == 0L) {
            rotateEpochLocked(reason = "host_ensure")
            return
        }
        val missing = membersById.keys.filter {
            it != me.memberId &&
                verifiedPeers.containsKey(it) &&
                it !in distributedToInCurrentEpoch
        }
        if (missing.isEmpty()) return
        val unapprovedForUsedEpoch = missing.any { it !in currentEpochAuthorizedMembers }
        if (currentEpochUsedForMessages && unapprovedForUsedEpoch) {
            rotateEpochLocked(reason = "host_ensure_fresh")
        } else {
            currentEpochAuthorizedMembers = currentEpochAuthorizedMembers + missing
            distributeCurrentEpochToLocked(missing)
        }
    }

    private fun distributeCurrentEpochToLocked(recipientIds: List<String>) {
        val code = roomCode ?: return
        val me = localMember ?: return
        val keys = sessionKeys ?: return
        if (!me.isHost || !connectionLive) return
        val epoch = currentEpoch
        val roomKey = epochKeys[epoch] ?: return

        val readyRecipients = recipientIds.filter { it != me.memberId && verifiedPeers.containsKey(it) }
        if (readyRecipients.isEmpty()) return

        val envelopes = readyRecipients.mapNotNull { recipientId ->
            val peer = verifiedPeers[recipientId] ?: return@mapNotNull null
            ListenTogetherChatCrypto.wrapGroupKeyForRecipient(
                hostDhPriv = keys.dhPrivate,
                hostDhPubBytes = keys.dhPublicBytes,
                recipientDhPubBytes = peer.dhPub,
                roomKey = roomKey,
                roomCode = code,
                epoch = epoch,
                hostMemberId = me.memberId,
                recipientMemberId = recipientId,
            )
        }
        if (envelopes.isEmpty()) return

        val memberIdsList = currentEpochAuthorizedMembers.toList().sorted()
        val ts = nowMs()
        val sig = ListenTogetherChatCrypto.signKeyDistribution(
            hostSignPriv = keys.signPrivate,
            roomCode = code,
            epoch = epoch,
            hostMemberId = me.memberId,
            hostDhPub = keys.dhPublicBytes,
            memberIds = memberIdsList,
            envelopes = envelopes,
            timestampMs = ts,
        )
        val targetId = if (envelopes.size == 1) envelopes.first().recipientMemberId else null
        val frame = ChatKeyDistFrame(
            senderMemberId = me.memberId,
            targetMemberId = targetId,
            epoch = epoch,
            hostDhPub = keys.dhPublicB64,
            memberIds = memberIdsList,
            envelopes = envelopes,
            timestampMs = ts,
            signature = ListenTogetherChatCrypto.encodeB64(sig),
        )
        distributedToInCurrentEpoch.addAll(readyRecipients)
        Log.d(
            TAG,
            "SEND chatKeyDist room=$code epoch=$epoch target=${targetId ?: "broadcast"} " +
                "envelopes=${envelopes.size}",
        )
        sendFrame(json.encodeToJsonElement(frame).jsonObject)
    }

    private fun publishKeyAnnounce(targetMemberId: String?, replyExpected: Boolean) {
        val code = roomCode ?: return
        val me = localMember ?: return
        val keys = sessionKeys ?: return
        val ts = nowMs()
        val sig = ListenTogetherChatCrypto.signKeyAnnounce(
            signPriv = keys.signPrivate,
            roomCode = code,
            memberId = me.memberId,
            identityPub = keys.signPublicBytes,
            dhPub = keys.dhPublicBytes,
            keySeq = keySeq,
            timestampMs = ts,
        )
        val frame = ChatKeyAnnounceFrame(
            senderMemberId = me.memberId,
            targetMemberId = targetMemberId,
            identityPub = keys.signPublicB64,
            dhPub = keys.dhPublicB64,
            keySeq = keySeq,
            timestampMs = ts,
            replyExpected = replyExpected,
            signature = ListenTogetherChatCrypto.encodeB64(sig),
        )
        Log.d(
            TAG,
            "SEND chatKeyAnnounce room=$code sender=${me.memberId} target=${targetMemberId ?: "all"} " +
                "keySeq=$keySeq replyExpected=$replyExpected",
        )
        sendFrame(json.encodeToJsonElement(frame).jsonObject)
    }

    private fun sendKeyRequest(reason: String, epoch: Long) {
        val me = localMember ?: return
        if (!connectionLive || me.isHost) return
        val frame = ChatKeyRequestFrame(
            senderMemberId = me.memberId,
            reason = reason,
            epoch = epoch,
        )
        Log.d(
            TAG,
            "SEND chatKeyRequest room=$roomCode sender=${me.memberId} reason=$reason epoch=$epoch",
        )
        sendFrame(json.encodeToJsonElement(frame).jsonObject)
    }

    private fun storeEpochKeyLocked(epoch: Long, key: ByteArray) {
        epochKeys.remove(epoch)?.fill(0)
        epochKeys[epoch] = key
        while (epochKeys.size > MAX_RETAINED_EPOCHS) {
            val oldestKey = epochKeys.entries.firstOrNull()?.key ?: break
            epochKeys.remove(oldestKey)?.fill(0)
        }
    }

    private fun appendMessageLocked(message: ChatMessage, incrementUnread: Boolean) {
        _state.update { current ->
            val updated = (current.messages + message)
                .distinctBy { it.messageId }
                .sortedWith(compareBy<ChatMessage>({ it.sentAtMs }, { it.senderSeq }, { it.messageId }))
                .let { list ->
                    if (list.size > MAX_MESSAGES_IN_MEMORY) list.takeLast(MAX_MESSAGES_IN_MEMORY) else list
                }
            current.copy(
                messages = updated,
                unreadCount = if (incrementUnread) current.unreadCount + 1 else current.unreadCount,
            )
        }
    }

    private fun refreshStatusLocked() {
        val code = roomCode
        val status = when {
            code == null -> ChatConnectionStatus.DISCONNECTED
            !connectionLive -> ChatConnectionStatus.CONNECTING
            handshakeTimedOut -> ChatConnectionStatus.KEY_ERROR
            awaitingRotationFromRemovedMember || currentEpoch == 0L || !epochKeys.containsKey(currentEpoch) ->
                ChatConnectionStatus.SECURING
            else -> ChatConnectionStatus.ENCRYPTED
        }
        val fingerprint = if (code != null && currentEpoch > 0L) {
            ListenTogetherChatCrypto.computeSafetyFingerprint(
                roomCode = code,
                epoch = currentEpoch,
                memberKeys = verifiedPeers.mapValues { it.value.identityPub },
            )
        } else null

        if (status != lastLoggedStatus) {
            Log.i(
                TAG,
                "Chat status $lastLoggedStatus -> $status room=$code member=${localMember?.memberId} " +
                    "host=${localMember?.isHost == true} epoch=$currentEpoch " +
                    "members=${membersById.size} verified=${verifiedPeers.size}",
            )
            lastLoggedStatus = status
        }

        _state.update { current ->
            current.copy(
                status = status,
                currentEpoch = currentEpoch,
                verifiedMemberIds = verifiedPeers.keys.toSet(),
                keyWarningMemberIds = keyWarningMemberIds.toSet(),
                safetyFingerprint = fingerprint,
            )
        }
    }

    private fun isSeqSeenLocked(senderMemberId: String, epoch: Long, seq: Long): Boolean {
        val key = "$senderMemberId:$epoch"
        return seenSeqsBySenderEpoch[key]?.contains(seq) == true
    }

    private fun markSeqSeenLocked(senderMemberId: String, epoch: Long, seq: Long) {
        val key = "$senderMemberId:$epoch"
        val set = seenSeqsBySenderEpoch.getOrPut(key) { LinkedHashSet() }
        set.add(seq)
        if (set.size > MAX_SEEN_SEQS_PER_SENDER_EPOCH) {
            val first = set.firstOrNull()
            if (first != null) set.remove(first)
        }
    }

    companion object {
        private const val TAG = "ListenTogetherChat"
        private const val MAX_MESSAGES_IN_MEMORY = 250
        private const val MAX_SEEN_MESSAGE_IDS = 2000
        private const val MAX_SEEN_SEQS_PER_SENDER_EPOCH = 1000
        private const val MAX_PENDING_MESSAGES = 64
        private const val MAX_PENDING_ANNOUNCES = 32
        private const val MAX_RETAINED_EPOCHS = 4
        private const val PENDING_MESSAGE_TTL_MS = 15_000L
        internal const val HANDSHAKE_RETRY_INTERVAL_MS = 2_500L
        internal const val HANDSHAKE_TIMEOUT_MS = 12_000L
        internal const val MAX_HANDSHAKE_RETRIES = 3
    }
}
