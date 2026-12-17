package com.mixify.music.data.nearbyjam

import java.util.Collections
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Protocol specification and secure message serialization for Nearby Jam.
 *
 * All device-to-device communication over Nearby Connections uses this versioned
 * payload format.
 */
object NearbyJamProtocol {

    const val CURRENT_PROTOCOL_VERSION = 1
    const val MAX_PAYLOAD_BYTES = 32 * 1024 // 32 KB safety threshold
    const val DEFAULT_INVITE_TTL_MS = 60_000L // 60 seconds

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    // Thread-safe bounded cache of seen message IDs to protect against replay attacks.
    private val processedMessageIds: MutableSet<String> = Collections.newSetFromMap(
        object : LinkedHashMap<String, Boolean>(128, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean {
                return size > 256
            }
        }
    )

    @Serializable
    enum class NearbyMessageType {
        HELLO,
        ROOM_INVITE,
        INVITE_ACCEPT,
        INVITE_REJECT,
        INVITE_EXPIRED,
        DISCONNECT,
    }

    @Serializable
    data class RoomInvitePayload(
        val inviteId: String = UUID.randomUUID().toString(),
        val roomCode: String,
        val serverBaseUrl: String,
        val hostDisplayName: String,
        val hostAvatarUrl: String? = null,
        val expiresAtMs: Long,
    )

    @Serializable
    data class NearbyMessage(
        val protocolVersion: Int = CURRENT_PROTOCOL_VERSION,
        val type: NearbyMessageType,
        val messageId: String = UUID.randomUUID().toString(),
        val senderName: String,
        val timestampMs: Long = System.currentTimeMillis(),
        val roomInvite: RoomInvitePayload? = null,
        val reason: String? = null,
    )

    /**
     * Serializes a [NearbyMessage] into a UTF-8 [ByteArray].
     */
    fun serialize(message: NearbyMessage): ByteArray {
        val jsonString = json.encodeToString(message)
        return jsonString.toByteArray(Charsets.UTF_8)
    }

    /**
     * Safely decodes a [ByteArray] into a [NearbyMessage] with size, version,
     * and replay checks.
     */
    fun deserialize(bytes: ByteArray, allowReplayForTests: Boolean = false): Result<NearbyMessage> = runCatching {
        if (bytes.size > MAX_PAYLOAD_BYTES) {
            throw IllegalArgumentException("Payload size (${bytes.size} bytes) exceeds maximum allowable limit of $MAX_PAYLOAD_BYTES bytes")
        }
        val text = bytes.toString(Charsets.UTF_8)
        val message = json.decodeFromString<NearbyMessage>(text)

        if (message.protocolVersion != CURRENT_PROTOCOL_VERSION) {
            throw IllegalArgumentException("Unsupported protocol version: ${message.protocolVersion} (expected $CURRENT_PROTOCOL_VERSION)")
        }

        if (!allowReplayForTests) {
            synchronized(processedMessageIds) {
                if (!processedMessageIds.add(message.messageId)) {
                    throw IllegalStateException("Duplicate or replayed message received with ID: ${message.messageId}")
                }
            }
        }

        message
    }

    /**
     * Validates that an incoming [RoomInvitePayload] is structurally sound
     * and has not expired.
     */
    fun validateInvite(invite: RoomInvitePayload, nowMs: Long = System.currentTimeMillis()): Result<Unit> = runCatching {
        val code = invite.roomCode.trim().uppercase()
        if (code.length != 6 || !code.all { it.isLetterOrDigit() }) {
            throw IllegalArgumentException("Invalid room code format: ${invite.roomCode}")
        }
        if (invite.serverBaseUrl.isBlank()) {
            throw IllegalArgumentException("Server base URL cannot be blank")
        }
        if (invite.expiresAtMs <= nowMs) {
            throw IllegalStateException("Room invitation has expired (expired at ${invite.expiresAtMs}, current time $nowMs)")
        }
    }

    /**
     * Resets the replay cache (useful between sessions or for testing).
     */
    fun resetReplayCache() {
        synchronized(processedMessageIds) {
            processedMessageIds.clear()
        }
    }
}
