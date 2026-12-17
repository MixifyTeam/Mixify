package com.mixify.music.listentogether

import com.mixify.music.data.listentogether.ListenTogetherChatCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ListenTogetherChatCryptoTest {

    @Test
    fun `key announce signature verifies and rejects tampering`() {
        val keys = ListenTogetherChatCrypto.generateSessionKeys()
        val sig = ListenTogetherChatCrypto.signKeyAnnounce(
            signPriv = keys.signPrivate,
            roomCode = "MIX123",
            memberId = "m1",
            identityPub = keys.signPublicBytes,
            dhPub = keys.dhPublicBytes,
            keySeq = 1L,
            timestampMs = 1_700_000_000_000L,
        )

        assertTrue(
            ListenTogetherChatCrypto.verifyKeyAnnounce(
                roomCode = "MIX123",
                memberId = "m1",
                identityPub = keys.signPublicBytes,
                dhPub = keys.dhPublicBytes,
                keySeq = 1L,
                timestampMs = 1_700_000_000_000L,
                signature = sig,
            ),
        )
        assertFalse(
            ListenTogetherChatCrypto.verifyKeyAnnounce(
                roomCode = "OTHER1",
                memberId = "m1",
                identityPub = keys.signPublicBytes,
                dhPub = keys.dhPublicBytes,
                keySeq = 1L,
                timestampMs = 1_700_000_000_000L,
                signature = sig,
            ),
        )
        assertFalse(
            ListenTogetherChatCrypto.verifyKeyAnnounce(
                roomCode = "MIX123",
                memberId = "m2",
                identityPub = keys.signPublicBytes,
                dhPub = keys.dhPublicBytes,
                keySeq = 1L,
                timestampMs = 1_700_000_000_000L,
                signature = sig,
            ),
        )
    }

    @Test
    fun `group key wrap and unwrap succeeds for intended recipient and fails for others`() {
        val host = ListenTogetherChatCrypto.generateSessionKeys()
        val alice = ListenTogetherChatCrypto.generateSessionKeys()
        val eve = ListenTogetherChatCrypto.generateSessionKeys()
        val roomKey = ListenTogetherChatCrypto.generateGroupKey()

        val wrapped = ListenTogetherChatCrypto.wrapGroupKeyForRecipient(
            hostDhPriv = host.dhPrivate,
            hostDhPubBytes = host.dhPublicBytes,
            recipientDhPubBytes = alice.dhPublicBytes,
            roomKey = roomKey,
            roomCode = "ROOM42",
            epoch = 3L,
            hostMemberId = "host-1",
            recipientMemberId = "alice-1",
        )

        val unwrapped = ListenTogetherChatCrypto.unwrapGroupKey(
            recipientDhPriv = alice.dhPrivate,
            recipientDhPubBytes = alice.dhPublicBytes,
            hostDhPubBytes = host.dhPublicBytes,
            wrapped = wrapped,
            roomCode = "ROOM42",
            epoch = 3L,
            hostMemberId = "host-1",
            recipientMemberId = "alice-1",
        )
        assertArrayEquals(roomKey, unwrapped)

        // Wrong recipient key
        val eveAttempt = runCatching {
            ListenTogetherChatCrypto.unwrapGroupKey(
                recipientDhPriv = eve.dhPrivate,
                recipientDhPubBytes = eve.dhPublicBytes,
                hostDhPubBytes = host.dhPublicBytes,
                wrapped = wrapped,
                roomCode = "ROOM42",
                epoch = 3L,
                hostMemberId = "host-1",
                recipientMemberId = "alice-1",
            )
        }
        assertTrue(eveAttempt.isFailure)

        // Wrong AAD (epoch mismatch)
        val epochMismatch = runCatching {
            ListenTogetherChatCrypto.unwrapGroupKey(
                recipientDhPriv = alice.dhPrivate,
                recipientDhPubBytes = alice.dhPublicBytes,
                hostDhPubBytes = host.dhPublicBytes,
                wrapped = wrapped,
                roomCode = "ROOM42",
                epoch = 4L,
                hostMemberId = "host-1",
                recipientMemberId = "alice-1",
            )
        }
        assertTrue(epochMismatch.isFailure)
    }

    @Test
    fun `low order all zero X25519 public key is rejected`() {
        val host = ListenTogetherChatCrypto.generateSessionKeys()
        val roomKey = ListenTogetherChatCrypto.generateGroupKey()
        val allZeroPub = ByteArray(ListenTogetherChatCrypto.KEY_BYTES)

        val result = runCatching {
            ListenTogetherChatCrypto.wrapGroupKeyForRecipient(
                hostDhPriv = host.dhPrivate,
                hostDhPubBytes = host.dhPublicBytes,
                recipientDhPubBytes = allZeroPub,
                roomKey = roomKey,
                roomCode = "ROOM42",
                epoch = 1L,
                hostMemberId = "host-1",
                recipientMemberId = "bad-1",
            )
        }
        assertTrue(result.isFailure)
    }

    @Test
    fun `message encrypts and verifies round trip including emoji and rejects wrong keys or tampering`() {
        val sender = ListenTogetherChatCrypto.generateSessionKeys()
        val attacker = ListenTogetherChatCrypto.generateSessionKeys()
        val roomKey = ListenTogetherChatCrypto.generateGroupKey()
        val wrongKey = ListenTogetherChatCrypto.generateGroupKey()
        val plaintext = "Track slaps 🔥🎵✨ let's queue another!".toByteArray(Charsets.UTF_8)

        val encrypted = ListenTogetherChatCrypto.encryptMessage(
            roomKey = roomKey,
            senderSignPriv = sender.signPrivate,
            roomCode = "PARTY9",
            epoch = 2L,
            senderMemberId = "alice",
            messageId = "msg-1",
            senderSeq = 7L,
            plaintextPayloadBytes = plaintext,
        )

        val decrypted = ListenTogetherChatCrypto.verifyAndDecryptMessage(
            roomKey = roomKey,
            senderSignPub = sender.signPublicBytes,
            roomCode = "PARTY9",
            epoch = 2L,
            senderMemberId = "alice",
            messageId = "msg-1",
            senderSeq = 7L,
            saltB64 = encrypted.saltB64,
            ivB64 = encrypted.ivB64,
            ciphertextB64 = encrypted.ciphertextB64,
            signatureB64 = encrypted.signatureB64,
        )
        assertArrayEquals(plaintext, decrypted)

        // Wrong group key fails decryption
        assertTrue(
            runCatching {
                ListenTogetherChatCrypto.verifyAndDecryptMessage(
                    roomKey = wrongKey,
                    senderSignPub = sender.signPublicBytes,
                    roomCode = "PARTY9",
                    epoch = 2L,
                    senderMemberId = "alice",
                    messageId = "msg-1",
                    senderSeq = 7L,
                    saltB64 = encrypted.saltB64,
                    ivB64 = encrypted.ivB64,
                    ciphertextB64 = encrypted.ciphertextB64,
                    signatureB64 = encrypted.signatureB64,
                )
            }.isFailure,
        )

        // Wrong sender public key (spoofing) fails signature verification
        assertTrue(
            runCatching {
                ListenTogetherChatCrypto.verifyAndDecryptMessage(
                    roomKey = roomKey,
                    senderSignPub = attacker.signPublicBytes,
                    roomCode = "PARTY9",
                    epoch = 2L,
                    senderMemberId = "alice",
                    messageId = "msg-1",
                    senderSeq = 7L,
                    saltB64 = encrypted.saltB64,
                    ivB64 = encrypted.ivB64,
                    ciphertextB64 = encrypted.ciphertextB64,
                    signatureB64 = encrypted.signatureB64,
                )
            }.isFailure,
        )

        // Tampered ciphertext fails verification
        val ctBytes = Base64.getDecoder().decode(encrypted.ciphertextB64)
        ctBytes[0] = (ctBytes[0].toInt() xor 0xFF).toByte()
        val tamperedCt = Base64.getEncoder().encodeToString(ctBytes)
        assertTrue(
            runCatching {
                ListenTogetherChatCrypto.verifyAndDecryptMessage(
                    roomKey = roomKey,
                    senderSignPub = sender.signPublicBytes,
                    roomCode = "PARTY9",
                    epoch = 2L,
                    senderMemberId = "alice",
                    messageId = "msg-1",
                    senderSeq = 7L,
                    saltB64 = encrypted.saltB64,
                    ivB64 = encrypted.ivB64,
                    ciphertextB64 = tamperedCt,
                    signatureB64 = encrypted.signatureB64,
                )
            }.isFailure,
        )

        // Metadata AAD tampering (senderSeq altered)
        assertTrue(
            runCatching {
                ListenTogetherChatCrypto.verifyAndDecryptMessage(
                    roomKey = roomKey,
                    senderSignPub = sender.signPublicBytes,
                    roomCode = "PARTY9",
                    epoch = 2L,
                    senderMemberId = "alice",
                    messageId = "msg-1",
                    senderSeq = 8L,
                    saltB64 = encrypted.saltB64,
                    ivB64 = encrypted.ivB64,
                    ciphertextB64 = encrypted.ciphertextB64,
                    signatureB64 = encrypted.signatureB64,
                )
            }.isFailure,
        )
    }

    @Test
    fun `safety fingerprint is deterministic regardless of map insertion order`() {
        val k1 = ListenTogetherChatCrypto.generateSessionKeys()
        val k2 = ListenTogetherChatCrypto.generateSessionKeys()

        val fp1 = ListenTogetherChatCrypto.computeSafetyFingerprint(
            roomCode = "ABC123",
            epoch = 2L,
            memberKeys = linkedMapOf("a" to k1.signPublicBytes, "b" to k2.signPublicBytes),
        )
        val fp2 = ListenTogetherChatCrypto.computeSafetyFingerprint(
            roomCode = "ABC123",
            epoch = 2L,
            memberKeys = linkedMapOf("b" to k2.signPublicBytes, "a" to k1.signPublicBytes),
        )
        val fpNextEpoch = ListenTogetherChatCrypto.computeSafetyFingerprint(
            roomCode = "ABC123",
            epoch = 3L,
            memberKeys = linkedMapOf("a" to k1.signPublicBytes, "b" to k2.signPublicBytes),
        )

        assertNotNull(fp1)
        assertEquals(fp1, fp2)
        assertNotEquals(fp1, fpNextEpoch)
    }
}
