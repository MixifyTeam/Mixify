package com.mixify.music.nearbyjam

import com.mixify.music.data.nearbyjam.NearbyJamProtocol
import com.mixify.music.data.nearbyjam.NearbyJamProtocol.NearbyMessage
import com.mixify.music.data.nearbyjam.NearbyJamProtocol.NearbyMessageType
import com.mixify.music.data.nearbyjam.NearbyJamProtocol.RoomInvitePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NearbyJamProtocolTest {

    @Before
    fun setUp() {
        NearbyJamProtocol.resetReplayCache()
    }

    @Test
    fun serializeAndDeserialize_helloMessage() {
        val message = NearbyMessage(
            type = NearbyMessageType.HELLO,
            senderName = "Alice",
        )
        val bytes = NearbyJamProtocol.serialize(message)
        val deserialized = NearbyJamProtocol.deserialize(bytes).getOrThrow()

        assertEquals(NearbyMessageType.HELLO, deserialized.type)
        assertEquals("Alice", deserialized.senderName)
        assertEquals(NearbyJamProtocol.CURRENT_PROTOCOL_VERSION, deserialized.protocolVersion)
    }

    @Test
    fun serializeAndDeserialize_roomInviteMessage() {
        val now = System.currentTimeMillis()
        val invite = RoomInvitePayload(
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Bob's Jam",
            hostAvatarUrl = "https://example.com/avatar.jpg",
            expiresAtMs = now + 60_000L,
        )
        val message = NearbyMessage(
            type = NearbyMessageType.ROOM_INVITE,
            senderName = "Bob",
            roomInvite = invite,
        )

        val bytes = NearbyJamProtocol.serialize(message)
        val deserialized = NearbyJamProtocol.deserialize(bytes).getOrThrow()

        assertEquals(NearbyMessageType.ROOM_INVITE, deserialized.type)
        assertNotNull(deserialized.roomInvite)
        assertEquals("ABC123", deserialized.roomInvite?.roomCode)
        assertEquals("https://listen.mixify.co.in", deserialized.roomInvite?.serverBaseUrl)
        assertEquals("Bob's Jam", deserialized.roomInvite?.hostDisplayName)
    }

    @Test
    fun validateInvite_validRoomCodes() {
        val now = 1_000_000L
        val invite = RoomInvitePayload(
            roomCode = "7K9XYZ",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 30_000L,
        )
        assertTrue(NearbyJamProtocol.validateInvite(invite, now).isSuccess)
    }

    @Test
    fun validateInvite_expiredInviteFails() {
        val now = 1_000_000L
        val expiredInvite = RoomInvitePayload(
            roomCode = "7K9XYZ",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now - 1L, // expired
        )
        val result = NearbyJamProtocol.validateInvite(expiredInvite, now)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun validateInvite_invalidRoomCodeLengthFails() {
        val now = 1_000_000L
        val shortCodeInvite = RoomInvitePayload(
            roomCode = "AB", // too short
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 30_000L,
        )
        assertTrue(NearbyJamProtocol.validateInvite(shortCodeInvite, now).isFailure)

        val longCodeInvite = RoomInvitePayload(
            roomCode = "ABC123456", // too long
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 30_000L,
        )
        assertTrue(NearbyJamProtocol.validateInvite(longCodeInvite, now).isFailure)
    }

    @Test
    fun validateInvite_specialCharsRoomCodeFails() {
        val now = 1_000_000L
        val specialCharInvite = RoomInvitePayload(
            roomCode = "AB-12$",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 30_000L,
        )
        assertTrue(NearbyJamProtocol.validateInvite(specialCharInvite, now).isFailure)
    }

    @Test
    fun deserialize_rejectsOversizedPayload() {
        val oversizedBytes = ByteArray(NearbyJamProtocol.MAX_PAYLOAD_BYTES + 1)
        val result = NearbyJamProtocol.deserialize(oversizedBytes)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun deserialize_rejectsMalformedJson() {
        val garbageBytes = "Not JSON".toByteArray(Charsets.UTF_8)
        val result = NearbyJamProtocol.deserialize(garbageBytes)
        assertTrue(result.isFailure)
    }

    @Test
    fun deserialize_preventsReplayAttacks() {
        val message = NearbyMessage(
            messageId = "fixed-message-id-12345",
            type = NearbyMessageType.HELLO,
            senderName = "Attacker",
        )
        val bytes = NearbyJamProtocol.serialize(message)

        // First receive is accepted
        val firstResult = NearbyJamProtocol.deserialize(bytes)
        assertTrue(firstResult.isSuccess)

        // Immediate replay of exact same message ID is rejected
        val secondResult = NearbyJamProtocol.deserialize(bytes)
        assertTrue(secondResult.isFailure)
        assertTrue(secondResult.exceptionOrNull() is IllegalStateException)
    }
}
