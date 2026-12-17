package com.mixify.music.data.listentogether

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Ed25519KeyPairGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.X25519KeyPairGenerator
import org.bouncycastle.crypto.params.Ed25519KeyGenerationParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519KeyGenerationParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Audited cryptographic primitives for Listen Together E2EE group chat.
 *
 * Uses BouncyCastle (`bcprov-jdk18on`) for X25519 (RFC 7748), Ed25519 (RFC 8032),
 * and HKDF-SHA256 (RFC 5869), plus JCA `AES/GCM/NoPadding` (256-bit keys,
 * 96-bit random IVs, 128-bit authentication tags) for authenticated encryption.
 *
 * Security model notes:
 * - Provides confidentiality against the relay server and non-members, sender
 *   authenticity via per-message Ed25519 signatures, integrity via AES-GCM + AAD,
 *   replay resistance via monotonic `(senderMemberId, epoch, senderSeq)` + `messageId`
 *   deduplication, and epoch key rotation on membership changes.
 * - Uses session-ephemeral TOFU key exchange (with optional safety fingerprint
 *   comparison and mid-session key-change alerts). It does NOT claim full Signal-grade
 *   per-message Double Ratchet forward secrecy or PKI-verified identity certificates.
 */
internal object ListenTogetherChatCrypto {

    const val KEY_BYTES = 32
    const val SALT_BYTES = 16
    const val GCM_IV_BYTES = 12
    const val GCM_TAG_BITS = 128
    const val ED25519_SIG_BYTES = 64
    const val MAX_MESSAGE_CHARS = 1000
    const val MAX_MESSAGE_UTF8_BYTES = 4096
    const val MAX_CIPHERTEXT_BYTES = 6144

    private val secureRandom = SecureRandom()
    private val b64Encoder = Base64.getEncoder()
    private val b64Decoder = Base64.getDecoder()

    class SessionKeys(
        val signPrivate: Ed25519PrivateKeyParameters,
        val signPublicBytes: ByteArray,
        val dhPrivate: X25519PrivateKeyParameters,
        val dhPublicBytes: ByteArray,
    ) {
        val signPublicB64: String = encodeB64(signPublicBytes)
        val dhPublicB64: String = encodeB64(dhPublicBytes)

        fun wipe() {
            runCatching { signPrivate.encoded.fill(0) }
            runCatching { dhPrivate.encoded.fill(0) }
            signPublicBytes.fill(0)
            dhPublicBytes.fill(0)
        }
    }

    fun generateSessionKeys(): SessionKeys {
        val edGen = Ed25519KeyPairGenerator().apply {
            init(Ed25519KeyGenerationParameters(secureRandom))
        }
        val edPair = edGen.generateKeyPair()
        val signPriv = edPair.private as Ed25519PrivateKeyParameters
        val signPub = edPair.public as Ed25519PublicKeyParameters

        val xGen = X25519KeyPairGenerator().apply {
            init(X25519KeyGenerationParameters(secureRandom))
        }
        val xPair = xGen.generateKeyPair()
        val dhPriv = xPair.private as X25519PrivateKeyParameters
        val dhPub = xPair.public as X25519PublicKeyParameters

        return SessionKeys(
            signPrivate = signPriv,
            signPublicBytes = signPub.encoded,
            dhPrivate = dhPriv,
            dhPublicBytes = dhPub.encoded,
        )
    }

    fun generateGroupKey(): ByteArray = ByteArray(KEY_BYTES).also { secureRandom.nextBytes(it) }

    fun encodeB64(bytes: ByteArray): String = b64Encoder.encodeToString(bytes)

    fun decodeB64(text: String, expectedLen: Int? = null): ByteArray {
        val decoded = b64Decoder.decode(text)
        if (expectedLen != null && decoded.size != expectedLen) {
            throw SecurityException("Unexpected decoded byte length: ${decoded.size} != $expectedLen")
        }
        return decoded
    }

    fun signKeyAnnounce(
        signPriv: Ed25519PrivateKeyParameters,
        roomCode: String,
        memberId: String,
        identityPub: ByteArray,
        dhPub: ByteArray,
        keySeq: Long,
        timestampMs: Long,
    ): ByteArray {
        val data = keyAnnounceCanonical(roomCode, memberId, identityPub, dhPub, keySeq, timestampMs)
        return ed25519Sign(signPriv, data)
    }

    fun verifyKeyAnnounce(
        roomCode: String,
        memberId: String,
        identityPub: ByteArray,
        dhPub: ByteArray,
        keySeq: Long,
        timestampMs: Long,
        signature: ByteArray,
    ): Boolean {
        if (identityPub.size != KEY_BYTES || dhPub.size != KEY_BYTES || signature.size != ED25519_SIG_BYTES) {
            return false
        }
        val data = keyAnnounceCanonical(roomCode, memberId, identityPub, dhPub, keySeq, timestampMs)
        return ed25519Verify(identityPub, data, signature)
    }

    fun wrapGroupKeyForRecipient(
        hostDhPriv: X25519PrivateKeyParameters,
        hostDhPubBytes: ByteArray,
        recipientDhPubBytes: ByteArray,
        roomKey: ByteArray,
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        recipientMemberId: String,
    ): WrappedGroupKey {
        require(roomKey.size == KEY_BYTES) { "Invalid room key length" }
        val sharedSecret = x25519Agree(hostDhPriv, recipientDhPubBytes)
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val kek = hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = canonical(
                "mixify-lt-key-wrap-v1".toByteArray(),
                roomCode.toByteArray(),
                longBytes(epoch),
                hostMemberId.toByteArray(),
                recipientMemberId.toByteArray(),
            ),
            length = KEY_BYTES,
        )
        sharedSecret.fill(0)
        try {
            val aad = wrapAad(roomCode, epoch, hostMemberId, recipientMemberId, hostDhPubBytes, recipientDhPubBytes)
            val ct = aesGcmEncrypt(kek, iv, roomKey, aad)
            return WrappedGroupKey(
                recipientMemberId = recipientMemberId,
                salt = encodeB64(salt),
                iv = encodeB64(iv),
                ciphertext = encodeB64(ct),
            )
        } finally {
            kek.fill(0)
        }
    }

    fun unwrapGroupKey(
        recipientDhPriv: X25519PrivateKeyParameters,
        recipientDhPubBytes: ByteArray,
        hostDhPubBytes: ByteArray,
        wrapped: WrappedGroupKey,
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        recipientMemberId: String,
    ): ByteArray {
        val salt = decodeB64(wrapped.salt, SALT_BYTES)
        val iv = decodeB64(wrapped.iv, GCM_IV_BYTES)
        val ct = decodeB64(wrapped.ciphertext)
        if (ct.size < KEY_BYTES + 16) {
            throw SecurityException("Invalid wrapped key ciphertext size")
        }
        val sharedSecret = x25519Agree(recipientDhPriv, hostDhPubBytes)
        val kek = hkdfSha256(
            ikm = sharedSecret,
            salt = salt,
            info = canonical(
                "mixify-lt-key-wrap-v1".toByteArray(),
                roomCode.toByteArray(),
                longBytes(epoch),
                hostMemberId.toByteArray(),
                recipientMemberId.toByteArray(),
            ),
            length = KEY_BYTES,
        )
        sharedSecret.fill(0)
        try {
            val aad = wrapAad(roomCode, epoch, hostMemberId, recipientMemberId, hostDhPubBytes, recipientDhPubBytes)
            val key = aesGcmDecrypt(kek, iv, ct, aad)
            if (key.size != KEY_BYTES) {
                key.fill(0)
                throw SecurityException("Unwrapped group key has wrong length")
            }
            return key
        } finally {
            kek.fill(0)
        }
    }

    fun signKeyDistribution(
        hostSignPriv: Ed25519PrivateKeyParameters,
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        hostDhPub: ByteArray,
        memberIds: List<String>,
        envelopes: List<WrappedGroupKey>,
        timestampMs: Long,
    ): ByteArray {
        val data = keyDistCanonical(roomCode, epoch, hostMemberId, hostDhPub, memberIds, envelopes, timestampMs)
        return ed25519Sign(hostSignPriv, data)
    }

    fun verifyKeyDistribution(
        hostSignPub: ByteArray,
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        hostDhPub: ByteArray,
        memberIds: List<String>,
        envelopes: List<WrappedGroupKey>,
        timestampMs: Long,
        signature: ByteArray,
    ): Boolean {
        if (hostSignPub.size != KEY_BYTES || hostDhPub.size != KEY_BYTES || signature.size != ED25519_SIG_BYTES) {
            return false
        }
        val data = keyDistCanonical(roomCode, epoch, hostMemberId, hostDhPub, memberIds, envelopes, timestampMs)
        return ed25519Verify(hostSignPub, data, signature)
    }

    data class EncryptedMessageParts(
        val saltB64: String,
        val ivB64: String,
        val ciphertextB64: String,
        val signatureB64: String,
    )

    fun encryptMessage(
        roomKey: ByteArray,
        senderSignPriv: Ed25519PrivateKeyParameters,
        roomCode: String,
        epoch: Long,
        senderMemberId: String,
        messageId: String,
        senderSeq: Long,
        plaintextPayloadBytes: ByteArray,
    ): EncryptedMessageParts {
        require(roomKey.size == KEY_BYTES) { "Invalid room key" }
        require(plaintextPayloadBytes.size <= MAX_MESSAGE_UTF8_BYTES + 512) { "Message payload exceeds limit" }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
        val msgKey = deriveMessageKey(roomKey, salt, roomCode, epoch, senderMemberId, messageId)
        try {
            val aad = messageAad(roomCode, epoch, senderMemberId, messageId, senderSeq)
            val ct = aesGcmEncrypt(msgKey, iv, plaintextPayloadBytes, aad)
            val sigInput = messageSigCanonical(roomCode, epoch, senderMemberId, messageId, senderSeq, salt, iv, ct)
            val sig = ed25519Sign(senderSignPriv, sigInput)
            return EncryptedMessageParts(
                saltB64 = encodeB64(salt),
                ivB64 = encodeB64(iv),
                ciphertextB64 = encodeB64(ct),
                signatureB64 = encodeB64(sig),
            )
        } finally {
            msgKey.fill(0)
        }
    }

    fun verifyAndDecryptMessage(
        roomKey: ByteArray,
        senderSignPub: ByteArray,
        roomCode: String,
        epoch: Long,
        senderMemberId: String,
        messageId: String,
        senderSeq: Long,
        saltB64: String,
        ivB64: String,
        ciphertextB64: String,
        signatureB64: String,
    ): ByteArray {
        if (roomKey.size != KEY_BYTES || senderSignPub.size != KEY_BYTES) {
            throw SecurityException("Invalid key material")
        }
        val salt = decodeB64(saltB64, SALT_BYTES)
        val iv = decodeB64(ivB64, GCM_IV_BYTES)
        val ct = decodeB64(ciphertextB64)
        if (ct.size < 16 || ct.size > MAX_CIPHERTEXT_BYTES) {
            throw SecurityException("Invalid ciphertext size")
        }
        val sig = decodeB64(signatureB64, ED25519_SIG_BYTES)

        val sigInput = messageSigCanonical(roomCode, epoch, senderMemberId, messageId, senderSeq, salt, iv, ct)
        if (!ed25519Verify(senderSignPub, sigInput, sig)) {
            throw SecurityException("Invalid sender signature")
        }

        val msgKey = deriveMessageKey(roomKey, salt, roomCode, epoch, senderMemberId, messageId)
        try {
            val aad = messageAad(roomCode, epoch, senderMemberId, messageId, senderSeq)
            return aesGcmDecrypt(msgKey, iv, ct, aad)
        } finally {
            msgKey.fill(0)
        }
    }

    /**
     * Derives a short human-readable verification code over the current room epoch
     * and sorted verified member public keys so participants can optionally compare
     * safety codes out of band.
     */
    fun computeSafetyFingerprint(
        roomCode: String,
        epoch: Long,
        memberKeys: Map<String, ByteArray>,
    ): String? {
        if (epoch <= 0L || memberKeys.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("mixify-lt-fingerprint-v1".toByteArray())
        digest.update(roomCode.toByteArray())
        digest.update(longBytes(epoch))
        memberKeys.toSortedMap().forEach { (memberId, pub) ->
            digest.update(memberId.toByteArray())
            digest.update(pub)
        }
        val hash = digest.digest()
        // 4 groups of 4 hex characters (64-bit display fingerprint)
        val hex = hash.take(8).joinToString("") { "%02X".format(it) }
        return hex.chunked(4).joinToString(" ")
    }

    private fun deriveMessageKey(
        roomKey: ByteArray,
        salt: ByteArray,
        roomCode: String,
        epoch: Long,
        senderMemberId: String,
        messageId: String,
    ): ByteArray = hkdfSha256(
        ikm = roomKey,
        salt = salt,
        info = canonical(
            "mixify-lt-msg-v1".toByteArray(),
            roomCode.toByteArray(),
            longBytes(epoch),
            senderMemberId.toByteArray(),
            messageId.toByteArray(),
        ),
        length = KEY_BYTES,
    )

    private fun x25519Agree(priv: X25519PrivateKeyParameters, pubBytes: ByteArray): ByteArray {
        if (pubBytes.size != KEY_BYTES) {
            throw SecurityException("Invalid X25519 public key length")
        }
        val pub = X25519PublicKeyParameters(pubBytes, 0)
        val agreement = X25519Agreement()
        agreement.init(priv)
        val out = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(pub, out, 0)
        if (out.all { it == 0.toByte() }) {
            throw SecurityException("Rejected low-order X25519 shared secret")
        }
        return out
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        hkdf.generateBytes(out, 0, length)
        return out
    }

    private fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    private fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private fun ed25519Sign(priv: Ed25519PrivateKeyParameters, data: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, priv)
        signer.update(data, 0, data.size)
        return signer.generateSignature()
    }

    private fun ed25519Verify(pubBytes: ByteArray, data: ByteArray, signature: ByteArray): Boolean {
        val pub = runCatching { Ed25519PublicKeyParameters(pubBytes, 0) }.getOrNull() ?: return false
        val verifier = Ed25519Signer()
        verifier.init(false, pub)
        verifier.update(data, 0, data.size)
        return runCatching { verifier.verifySignature(signature) }.getOrDefault(false)
    }

    private fun keyAnnounceCanonical(
        roomCode: String,
        memberId: String,
        identityPub: ByteArray,
        dhPub: ByteArray,
        keySeq: Long,
        timestampMs: Long,
    ): ByteArray = canonical(
        "mixify-lt-key-announce-v1".toByteArray(),
        roomCode.toByteArray(),
        memberId.toByteArray(),
        identityPub,
        dhPub,
        longBytes(keySeq),
        longBytes(timestampMs),
    )

    private fun wrapAad(
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        recipientMemberId: String,
        hostDhPub: ByteArray,
        recipientDhPub: ByteArray,
    ): ByteArray = canonical(
        "mixify-lt-wrap-aad-v1".toByteArray(),
        roomCode.toByteArray(),
        longBytes(epoch),
        hostMemberId.toByteArray(),
        recipientMemberId.toByteArray(),
        hostDhPub,
        recipientDhPub,
    )

    private fun keyDistCanonical(
        roomCode: String,
        epoch: Long,
        hostMemberId: String,
        hostDhPub: ByteArray,
        memberIds: List<String>,
        envelopes: List<WrappedGroupKey>,
        timestampMs: Long,
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        fun writePart(bytes: ByteArray) {
            baos.write(intBytes(bytes.size))
            baos.write(bytes)
        }
        writePart("mixify-lt-key-dist-v1".toByteArray())
        writePart(roomCode.toByteArray())
        writePart(longBytes(epoch))
        writePart(hostMemberId.toByteArray())
        writePart(hostDhPub)
        writePart(intBytes(memberIds.size))
        memberIds.sorted().forEach { writePart(it.toByteArray()) }
        writePart(intBytes(envelopes.size))
        envelopes.sortedBy { it.recipientMemberId }.forEach { env ->
            writePart(env.recipientMemberId.toByteArray())
            writePart(env.salt.toByteArray())
            writePart(env.iv.toByteArray())
            writePart(env.ciphertext.toByteArray())
        }
        writePart(longBytes(timestampMs))
        return baos.toByteArray()
    }

    private fun messageAad(
        roomCode: String,
        epoch: Long,
        senderMemberId: String,
        messageId: String,
        senderSeq: Long,
    ): ByteArray = canonical(
        "mixify-lt-msg-aad-v1".toByteArray(),
        roomCode.toByteArray(),
        longBytes(epoch),
        senderMemberId.toByteArray(),
        messageId.toByteArray(),
        longBytes(senderSeq),
    )

    private fun messageSigCanonical(
        roomCode: String,
        epoch: Long,
        senderMemberId: String,
        messageId: String,
        senderSeq: Long,
        salt: ByteArray,
        iv: ByteArray,
        ciphertext: ByteArray,
    ): ByteArray = canonical(
        "mixify-lt-msg-sig-v1".toByteArray(),
        roomCode.toByteArray(),
        longBytes(epoch),
        senderMemberId.toByteArray(),
        messageId.toByteArray(),
        longBytes(senderSeq),
        salt,
        iv,
        ciphertext,
    )

    private fun canonical(vararg parts: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        for (part in parts) {
            baos.write(intBytes(part.size))
            baos.write(part)
        }
        return baos.toByteArray()
    }

    private fun longBytes(value: Long): ByteArray =
        ByteBuffer.allocate(8).putLong(value).array()

    private fun intBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).putInt(value).array()
}
