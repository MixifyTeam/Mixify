package com.mixify.music.data.listentogether

import kotlinx.serialization.Serializable

/**
 * Models and wire envelopes for ephemeral end-to-end encrypted Listen Together group chat.
 *
 * All message content and display metadata inside [ChatPlaintextPayload] are encrypted
 * client-side before leaving the device. The relay server only sees routing metadata
 * (`senderMemberId`, `epoch`, `messageId`, `senderSeq`), AEAD parameters (`salt`, `iv`),
 * ciphertext, and the sender's Ed25519 signature.
 */

enum class ChatConnectionStatus {
    DISCONNECTED,
    CONNECTING,
    SECURING,
    ENCRYPTED,
    KEY_ERROR,
}

data class ChatMessage(
    val messageId: String,
    val epoch: Long,
    val senderMemberId: String,
    val senderName: String,
    val senderAvatarUrl: String? = null,
    val text: String,
    val sentAtMs: Long,
    val senderSeq: Long,
    val isOwn: Boolean,
    val verified: Boolean = true,
)

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val unreadCount: Int = 0,
    val status: ChatConnectionStatus = ChatConnectionStatus.DISCONNECTED,
    val currentEpoch: Long = 0L,
    val verifiedMemberIds: Set<String> = emptySet(),
    val keyWarningMemberIds: Set<String> = emptySet(),
    val safetyFingerprint: String? = null,
    val errorMessage: String? = null,
    val isPanelOpen: Boolean = false,
) {
    val canSend: Boolean
        get() = status == ChatConnectionStatus.ENCRYPTED && currentEpoch > 0L
}

/**
 * Ephemeral notification payload emitted locally ONLY after client-side decryption and
 * Ed25519 signature verification succeed for an incoming peer chat message while the chat UI
 * is not visibly open in the foreground.
 */
data class IncomingChatNotification(
    val roomCode: String,
    val message: ChatMessage,
    val unreadCount: Int,
)

@Serializable
internal data class ChatPlaintextPayload(
    val version: Int = 1,
    val type: String = "text",
    val text: String,
    val senderName: String,
    val sentAtMs: Long,
)

@Serializable
internal data class ChatKeyAnnounceFrame(
    val type: String = TYPE,
    val senderMemberId: String = "",
    val targetMemberId: String? = null,
    val identityPub: String,
    val dhPub: String,
    val keySeq: Long = 1L,
    val timestampMs: Long,
    val replyExpected: Boolean = false,
    val signature: String,
) {
    companion object {
        const val TYPE = "chatKeyAnnounce"
    }
}

@Serializable
internal data class WrappedGroupKey(
    val recipientMemberId: String,
    val salt: String,
    val iv: String,
    val ciphertext: String,
)

@Serializable
internal data class ChatKeyDistFrame(
    val type: String = TYPE,
    val senderMemberId: String = "",
    val targetMemberId: String? = null,
    val epoch: Long,
    val hostDhPub: String,
    val memberIds: List<String>,
    val envelopes: List<WrappedGroupKey>,
    val timestampMs: Long,
    val signature: String,
) {
    companion object {
        const val TYPE = "chatKeyDist"
    }
}

@Serializable
internal data class ChatKeyRequestFrame(
    val type: String = TYPE,
    val senderMemberId: String = "",
    val reason: String = "missing_key",
    val epoch: Long = 0L,
) {
    companion object {
        const val TYPE = "chatKeyRequest"
    }
}

@Serializable
internal data class ChatMessageWireFrame(
    val type: String = TYPE,
    val senderMemberId: String = "",
    val messageId: String,
    val epoch: Long,
    val senderSeq: Long,
    val salt: String,
    val iv: String,
    val ciphertext: String,
    val signature: String,
) {
    companion object {
        const val TYPE = "chatMessage"
    }
}
