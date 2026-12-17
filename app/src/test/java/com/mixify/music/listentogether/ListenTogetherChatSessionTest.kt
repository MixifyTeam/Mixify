package com.mixify.music.listentogether

import com.mixify.music.data.listentogether.ChatConnectionStatus
import com.mixify.music.data.listentogether.ChatKeyDistFrame
import com.mixify.music.data.listentogether.ChatMessageWireFrame
import com.mixify.music.data.listentogether.IncomingChatNotification
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.listentogether.ListenTogetherChatCrypto
import com.mixify.music.data.listentogether.ListenTogetherChatSession
import com.mixify.music.data.listentogether.PartyMember
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ListenTogetherChatSessionTest {

    private class FakeRelay(private val roomCode: String = "PARTY1") {
        private var timeMs = 1_700_000_000_000L
        val sessions = linkedMapOf<String, ListenTogetherChatSession>()
        val members = linkedMapOf<String, PartyMember>()
        val capturedWireFrames = mutableListOf<JsonObject>()
        private val outbox = ArrayDeque<Pair<String, JsonObject>>()

        fun addSession(memberId: String, name: String, isHost: Boolean): ListenTogetherChatSession {
            val member = PartyMember(memberId = memberId, displayName = name, isHost = isHost)
            members[memberId] = member
            lateinit var session: ListenTogetherChatSession
            session = ListenTogetherChatSession(
                sendFrame = { frame ->
                    outbox.addLast(memberId to frame)
                },
                nowMs = { ++timeMs },
            )
            sessions[memberId] = session
            return session
        }

        fun broadcastWelcomeAll() {
            val snapshot = members.values.toList()
            sessions.forEach { (id, session) ->
                session.onWelcome(roomCode, members[id], snapshot, ListenTogether.Connection.LIVE)
            }
            drain()
        }

        fun joinMember(memberId: String, name: String): ListenTogetherChatSession {
            val newMember = PartyMember(memberId = memberId, displayName = name, isHost = false)
            members[memberId] = newMember
            val snapshot = members.values.toList()
            // Existing members get updated member list first
            sessions.forEach { (id, session) ->
                session.onMembersChanged(snapshot, members[id])
            }
            val joined = addSession(memberId, name, isHost = false)
            joined.onWelcome(roomCode, newMember, snapshot, ListenTogether.Connection.LIVE)
            drain()
            return joined
        }

        fun removeMember(memberId: String, promoteId: String? = null) {
            members.remove(memberId)
            sessions.remove(memberId)
            if (promoteId != null) {
                val old = members[promoteId]
                if (old != null) {
                    members[promoteId] = old.copy(isHost = true)
                }
            }
            val snapshot = members.values.toList()
            sessions.forEach { (id, session) ->
                session.onMembersChanged(snapshot, members[id])
            }
            drain()
        }

        fun drain() {
            while (outbox.isNotEmpty()) {
                val (senderId, raw) = outbox.removeFirst()
                val stamped = buildJsonObject {
                    raw.forEach { (k, v) -> put(k, v) }
                    // Server stamps authoritative senderMemberId
                    put("senderMemberId", JsonPrimitive(senderId))
                }
                capturedWireFrames.add(stamped)
                val type = stamped["type"]?.jsonPrimitive?.content ?: continue
                if (type == ChatKeyDistFrame.TYPE && members[senderId]?.isHost != true) {
                    continue
                }
                val targetId = stamped["targetMemberId"]?.jsonPrimitive?.content
                if (!targetId.isNullOrBlank()) {
                    sessions[targetId]?.onFrame(type, stamped)
                } else {
                    sessions.forEach { (id, session) ->
                        if (id != senderId) {
                            session.onFrame(type, stamped)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `host and guest establish E2EE session and exchange text and emoji without exposing plaintext`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        relay.broadcastWelcomeAll()

        assertEquals(ChatConnectionStatus.ENCRYPTED, host.state.value.status)
        assertEquals(ChatConnectionStatus.ENCRYPTED, alice.state.value.status)
        assertEquals(host.state.value.safetyFingerprint, alice.state.value.safetyFingerprint)

        val secretText = "Meet at the encore 🔥🎵"
        assertTrue(host.sendMessage(secretText).isSuccess)
        relay.drain()

        assertEquals(1, alice.state.value.messages.size)
        val received = alice.state.value.messages.single()
        assertEquals(secretText, received.text)
        assertEquals("Host", received.senderName)
        assertFalse(received.isOwn)

        // Relay never sees plaintext message text in wire frames
        val messageWire = relay.capturedWireFrames.last {
            it["type"]?.jsonPrimitive?.content == ChatMessageWireFrame.TYPE
        }
        assertFalse(messageWire.toString().contains("Meet at the encore"))

        // Guest reply back
        assertTrue(alice.sendMessage("On my way 🙌").isSuccess)
        relay.drain()
        assertEquals(2, host.state.value.messages.size)
        assertEquals("On my way 🙌", host.state.value.messages.last().text)
    }

    @Test
    fun `new member triggers key rotation and cannot decrypt earlier epoch history`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        relay.broadcastWelcomeAll()

        val epochBeforeJoin = host.state.value.currentEpoch
        assertTrue(host.sendMessage("Secret before Bob arrived").isSuccess)
        relay.drain()

        val epoch1Wire = relay.capturedWireFrames.last {
            it["type"]?.jsonPrimitive?.content == ChatMessageWireFrame.TYPE
        }

        // Bob joins -> key rotates
        val bob = relay.joinMember("bob", "Bob")
        assertTrue(bob.state.value.currentEpoch > epochBeforeJoin)
        assertEquals(host.state.value.currentEpoch, bob.state.value.currentEpoch)
        assertTrue(bob.state.value.messages.isEmpty())

        // Even if Bob receives a replayed earlier-epoch wire frame, he cannot decrypt it
        bob.onFrame(ChatMessageWireFrame.TYPE, epoch1Wire)
        assertTrue(bob.state.value.messages.isEmpty())

        // Bob CAN exchange messages in the new epoch
        assertTrue(host.sendMessage("Welcome Bob!").isSuccess)
        relay.drain()
        assertEquals(listOf("Welcome Bob!"), bob.state.value.messages.map { it.text })
    }

    @Test
    fun `joining member whose key announcement arrives after a message still triggers rotation`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        relay.broadcastWelcomeAll()

        // Host hears Bob joined in member list before Bob's chatKeyAnnounce arrives
        val bobMember = PartyMember("bob", "Bob", isHost = false)
        val updatedMembers = listOf(
            PartyMember("host", "Host", isHost = true),
            PartyMember("alice", "Alice", isHost = false),
            bobMember,
        )
        host.onMembersChanged(updatedMembers, updatedMembers[0])
        alice.onMembersChanged(updatedMembers, updatedMembers[1])
        relay.drain()

        val epochBeforeMsg = host.state.value.currentEpoch
        // Host sends a message on epochBeforeMsg before Bob announces his keys
        assertTrue(host.sendMessage("Pre-key message").isSuccess)
        relay.drain()

        // Now Bob comes online and sends chatKeyAnnounce
        val bob = relay.addSession("bob", "Bob", isHost = false)
        relay.members.clear()
        updatedMembers.forEach { relay.members[it.memberId] = it }
        bob.onWelcome("PARTY1", bobMember, updatedMembers, ListenTogether.Connection.LIVE)
        relay.drain()

        // Alice got the pre-key message, while Host rotated again so Bob never receives epochBeforeMsg!
        assertEquals(listOf("Pre-key message"), alice.state.value.messages.map { it.text })
        assertTrue(bob.state.value.currentEpoch > epochBeforeMsg)
        assertTrue(bob.state.value.messages.isEmpty())
    }

    @Test
    fun `removed member triggers key rotation cannot decrypt future messages and frames from removed member are dropped`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        val bob = relay.addSession("bob", "Bob", isHost = false)
        relay.broadcastWelcomeAll()

        val epochWithBob = host.state.value.currentEpoch
        assertTrue(bob.sendMessage("Hi everyone").isSuccess)
        relay.drain()

        // Kick/remove Bob
        relay.removeMember("bob")
        val epochAfterKick = host.state.value.currentEpoch
        assertTrue(epochAfterKick > epochWithBob)
        assertEquals(epochAfterKick, alice.state.value.currentEpoch)

        // Host sends post-kick message -> Alice gets it
        assertTrue(host.sendMessage("After Bob left").isSuccess)
        relay.drain()
        assertEquals("After Bob left", alice.state.value.messages.last().text)

        val postKickWire = relay.capturedWireFrames.last {
            it["type"]?.jsonPrimitive?.content == ChatMessageWireFrame.TYPE
        }

        // Bob cannot decrypt post-kick wire message
        bob.onFrame(ChatMessageWireFrame.TYPE, postKickWire)
        assertFalse(bob.state.value.messages.any { it.text == "After Bob left" })

        // Unauthorized frame pretending to come from kicked Bob is dropped by Host and Alice
        val bobAttempt = bob.sendMessage("Sneak in")
        assertTrue(bobAttempt.isSuccess)
        relay.drain()
        assertFalse(host.state.value.messages.any { it.text == "Sneak in" })
        assertFalse(alice.state.value.messages.any { it.text == "Sneak in" })
    }

    @Test
    fun `host promotion rotates group key cleanly`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        val carol = relay.addSession("carol", "Carol", isHost = false)
        relay.broadcastWelcomeAll()

        val initialEpoch = alice.state.value.currentEpoch
        assertTrue(host.sendMessage("Old host message").isSuccess)
        relay.drain()

        // Host leaves and Alice is promoted to host
        relay.removeMember("host", promoteId = "alice")
        assertTrue(alice.state.value.currentEpoch > initialEpoch)
        assertEquals(alice.state.value.currentEpoch, carol.state.value.currentEpoch)

        assertTrue(alice.sendMessage("New host taking over").isSuccess)
        relay.drain()
        assertEquals("New host taking over", carol.state.value.messages.last().text)
    }

    @Test
    fun `tampered messages and replay duplicates are rejected`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        relay.broadcastWelcomeAll()

        assertTrue(host.sendMessage("Authentic note").isSuccess)
        relay.drain()
        assertEquals(1, alice.state.value.messages.size)

        val wire = relay.capturedWireFrames.last {
            it["type"]?.jsonPrimitive?.content == ChatMessageWireFrame.TYPE
        }

        // Exact replay suppressed
        alice.onFrame(ChatMessageWireFrame.TYPE, wire)
        assertEquals(1, alice.state.value.messages.size)

        // Replay with new messageId but reused senderSeq suppressed
        val reusedSeqWire = buildJsonObject {
            wire.forEach { (k, v) -> put(k, v) }
            put("messageId", JsonPrimitive("forged-new-id"))
        }
        alice.onFrame(ChatMessageWireFrame.TYPE, reusedSeqWire)
        assertEquals(1, alice.state.value.messages.size)

        // Tampered ciphertext rejected
        val origCt = Base64.getDecoder().decode(wire["ciphertext"]!!.jsonPrimitive.content)
        origCt[0] = (origCt[0].toInt() xor 0x55).toByte()
        val tamperedWire = buildJsonObject {
            wire.forEach { (k, v) -> put(k, v) }
            put("messageId", JsonPrimitive("tampered-id"))
            put("senderSeq", JsonPrimitive(99L))
            put("ciphertext", JsonPrimitive(Base64.getEncoder().encodeToString(origCt)))
        }
        alice.onFrame(ChatMessageWireFrame.TYPE, tamperedWire)
        assertEquals(1, alice.state.value.messages.size)
    }

    @Test
    fun `out of order encrypted message before key announce is buffered and decrypted after keys arrive`() {
        val hostMember = PartyMember("host", "Host", isHost = true)
        val aliceMember = PartyMember("alice", "Alice", isHost = false)
        val members = listOf(hostMember, aliceMember)

        val hostFrames = mutableListOf<JsonObject>()
        val aliceFrames = mutableListOf<JsonObject>()
        val host = ListenTogetherChatSession(sendFrame = { hostFrames.add(it) })
        val alice = ListenTogetherChatSession(sendFrame = { aliceFrames.add(it) })

        // Establish host + alice keys first
        host.onWelcome("ROOM9", hostMember, members, ListenTogether.Connection.LIVE)
        alice.onWelcome("ROOM9", aliceMember, members, ListenTogether.Connection.LIVE)

        // Hold Alice's key announce temporarily, deliver host's announce to Alice later
        val hostAnnounce = hostFrames.first()
        val aliceAnnounce = aliceFrames.first()

        // Host gets Alice's announce and sends keyDist + message before Alice got hostAnnounce
        host.onFrame("chatKeyAnnounce", buildJsonObject {
            aliceAnnounce.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("alice"))
        })
        assertTrue(host.sendMessage("Early message").isSuccess)

        val keyDist = hostFrames.last { it["type"]?.jsonPrimitive?.content == "chatKeyDist" }
        val msgWire = hostFrames.last { it["type"]?.jsonPrimitive?.content == "chatMessage" }

        // Deliver msgWire and keyDist to Alice BEFORE hostAnnounce
        alice.onFrame("chatMessage", buildJsonObject {
            msgWire.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })
        alice.onFrame("chatKeyDist", buildJsonObject {
            keyDist.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })
        assertTrue(alice.state.value.messages.isEmpty())

        // Now deliver hostAnnounce -> pending keyDist & pending msgWire flush!
        alice.onFrame("chatKeyAnnounce", buildJsonObject {
            hostAnnounce.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })
        assertEquals(listOf("Early message"), alice.state.value.messages.map { it.text })
    }

    @Test
    fun `reconnection preserves history and recovers unread and offline send boundaries`() {
        val relay = FakeRelay()
        val host = relay.addSession("host", "Host", isHost = true)
        val alice = relay.addSession("alice", "Alice", isHost = false)
        relay.broadcastWelcomeAll()

        // Alice panel is closed -> unread increments
        alice.setPanelOpen(false)
        assertTrue(host.sendMessage("Msg 1").isSuccess)
        relay.drain()
        assertEquals(1, alice.state.value.unreadCount)

        // Alice disconnects -> sending is refused cleanly
        alice.onConnectionStateChanged(ListenTogether.Connection.CONNECTING)
        assertEquals(ChatConnectionStatus.CONNECTING, alice.state.value.status)
        assertTrue(alice.sendMessage("While offline").isFailure)

        // Alice reconnects -> status returns to ENCRYPTED, history preserved
        alice.onConnectionStateChanged(ListenTogether.Connection.LIVE)
        relay.drain()
        assertEquals(ChatConnectionStatus.ENCRYPTED, alice.state.value.status)
        assertEquals(1, alice.state.value.messages.size)

        // Opening panel clears unread
        alice.setPanelOpen(true)
        assertEquals(0, alice.state.value.unreadCount)

        // Oversized message rejected
        val tooLong = "a".repeat(ListenTogetherChatCrypto.MAX_MESSAGE_CHARS + 1)
        assertTrue(host.sendMessage(tooLong).isFailure)
        assertTrue(host.sendMessage("   ").isFailure)

        // Leaving party wipes ephemeral keys and history
        val prevFingerprint = alice.state.value.safetyFingerprint
        alice.reset()
        assertEquals(ChatConnectionStatus.DISCONNECTED, alice.state.value.status)
        assertTrue(alice.state.value.messages.isEmpty())
        assertEquals(0, alice.state.value.unreadCount)
        assertNotEquals(prevFingerprint, alice.state.value.safetyFingerprint)
    }

    @Test
    fun `deferred chatKeyAnnounce arriving before members frame completes handshake once members arrives`() {
        val hostMember = PartyMember("host", "Host", isHost = true)
        val aliceMember = PartyMember("alice", "Alice", isHost = false)

        val hostFrames = mutableListOf<JsonObject>()
        val aliceFrames = mutableListOf<JsonObject>()
        val host = ListenTogetherChatSession(sendFrame = { hostFrames.add(it) })
        val alice = ListenTogetherChatSession(sendFrame = { aliceFrames.add(it) })

        // Host starts alone; Alice joins and gets full member list first.
        host.onWelcome("ROOM1", hostMember, listOf(hostMember), ListenTogether.Connection.LIVE)
        alice.onWelcome("ROOM1", aliceMember, listOf(hostMember, aliceMember), ListenTogether.Connection.LIVE)

        val aliceAnnounce = aliceFrames.first { it["type"]?.jsonPrimitive?.content == "chatKeyAnnounce" }
        // Deliver Alice's key announce to Host BEFORE Host receives the updated members frame.
        host.onFrame("chatKeyAnnounce", buildJsonObject {
            aliceAnnounce.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("alice"))
        })
        // Host hasn't distributed to Alice yet because Alice isn't in membersById yet.
        assertFalse(hostFrames.any { it["type"]?.jsonPrimitive?.content == "chatKeyDist" })

        // Now Host receives members frame including Alice -> deferred announce flushes and Host sends keyDist!
        host.onMembersChanged(listOf(hostMember, aliceMember), hostMember)

        val hostAnnounce = hostFrames.last { it["type"]?.jsonPrimitive?.content == "chatKeyAnnounce" }
        val keyDist = hostFrames.last { it["type"]?.jsonPrimitive?.content == "chatKeyDist" }

        alice.onFrame("chatKeyAnnounce", buildJsonObject {
            hostAnnounce.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })
        alice.onFrame("chatKeyDist", buildJsonObject {
            keyDist.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })

        assertEquals(ChatConnectionStatus.ENCRYPTED, host.state.value.status)
        assertEquals(ChatConnectionStatus.ENCRYPTED, alice.state.value.status)
        assertEquals(host.state.value.safetyFingerprint, alice.state.value.safetyFingerprint)

        assertTrue(host.sendMessage("Deferred announce works!").isSuccess)
        val msgWire = hostFrames.last { it["type"]?.jsonPrimitive?.content == "chatMessage" }
        alice.onFrame("chatMessage", buildJsonObject {
            msgWire.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("host"))
        })
        assertEquals(listOf("Deferred announce works!"), alice.state.value.messages.map { it.text })
    }

    @Test
    fun `chatKeyRequest arriving before chatKeyAnnounce triggers host re-announce and recovers`() {
        val hostMember = PartyMember("host", "Host", isHost = true)
        val aliceMember = PartyMember("alice", "Alice", isHost = false)
        val members = listOf(hostMember, aliceMember)

        val hostOutbox = ArrayDeque<JsonObject>()
        val aliceOutbox = ArrayDeque<JsonObject>()
        val host = ListenTogetherChatSession(sendFrame = { hostOutbox.addLast(it) })
        val alice = ListenTogetherChatSession(sendFrame = { aliceOutbox.addLast(it) })

        host.onWelcome("ROOM2", hostMember, members, ListenTogether.Connection.LIVE)
        alice.onWelcome("ROOM2", aliceMember, members, ListenTogether.Connection.LIVE)

        // Drop Alice's initial chatKeyAnnounce and Host's initial chatKeyAnnounce; deliver ONLY Alice's chatKeyRequest.
        hostOutbox.clear()
        val aliceReq = aliceOutbox.first { it["type"]?.jsonPrimitive?.content == "chatKeyRequest" }
        aliceOutbox.clear()

        host.onFrame("chatKeyRequest", buildJsonObject {
            aliceReq.forEach { (k, v) -> put(k, v) }
            put("senderMemberId", JsonPrimitive("alice"))
        })

        // Host must reply with chatKeyAnnounce(replyExpected=true) to prompt Alice's announce.
        assertTrue(hostOutbox.any { it["type"]?.jsonPrimitive?.content == "chatKeyAnnounce" })

        while (hostOutbox.isNotEmpty() || aliceOutbox.isNotEmpty()) {
            while (hostOutbox.isNotEmpty()) {
                val f = hostOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("host"))
                }
                alice.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
            while (aliceOutbox.isNotEmpty()) {
                val f = aliceOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("alice"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
        }

        assertEquals(ChatConnectionStatus.ENCRYPTED, host.state.value.status)
        assertEquals(ChatConnectionStatus.ENCRYPTED, alice.state.value.status)
    }

    @Test
    fun `bounded handshake retries time out to KEY_ERROR without fallback and manual retry recovers`() {
        var clockMs = 1_700_000_000_000L
        val hostMember = PartyMember("host", "Host", isHost = true)
        val aliceMember = PartyMember("alice", "Alice", isHost = false)
        val members = listOf(hostMember, aliceMember)

        val hostOutbox = ArrayDeque<JsonObject>()
        val aliceOutbox = ArrayDeque<JsonObject>()
        val host = ListenTogetherChatSession(sendFrame = { hostOutbox.addLast(it) }, nowMs = { clockMs })
        val alice = ListenTogetherChatSession(sendFrame = { aliceOutbox.addLast(it) }, nowMs = { clockMs })

        host.onWelcome("ROOM3", hostMember, members, ListenTogether.Connection.LIVE)
        alice.onWelcome("ROOM3", aliceMember, members, ListenTogether.Connection.LIVE)

        // Simulate a server dropping all chat frames so Alice stays without keys.
        hostOutbox.clear()
        aliceOutbox.clear()
        assertEquals(ChatConnectionStatus.SECURING, alice.state.value.status)
        assertTrue(alice.needsHandshakeTick())

        // 3 retry intervals + timeout window
        repeat(3) {
            clockMs += ListenTogetherChatSession.HANDSHAKE_RETRY_INTERVAL_MS + 100L
            alice.onHandshakeTick()
        }
        assertTrue(aliceOutbox.count { it["type"]?.jsonPrimitive?.content == "chatKeyRequest" } >= 3)

        clockMs += ListenTogetherChatSession.HANDSHAKE_TIMEOUT_MS
        alice.onHandshakeTick()

        assertEquals(ChatConnectionStatus.KEY_ERROR, alice.state.value.status)
        assertFalse(alice.state.value.canSend)
        assertFalse(alice.needsHandshakeTick())
        assertTrue(alice.sendMessage("Should never send unencrypted").isFailure)
        assertTrue(alice.state.value.errorMessage?.isNotBlank() == true)

        // Now server supports chat frames and user taps Retry Encryption.
        aliceOutbox.clear()
        alice.retryEncryption()
        assertEquals(ChatConnectionStatus.SECURING, alice.state.value.status)

        while (aliceOutbox.isNotEmpty() || hostOutbox.isNotEmpty()) {
            while (aliceOutbox.isNotEmpty()) {
                val f = aliceOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("alice"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
            while (hostOutbox.isNotEmpty()) {
                val f = hostOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("host"))
                }
                alice.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
        }

        assertEquals(ChatConnectionStatus.ENCRYPTED, alice.state.value.status)
        assertTrue(alice.state.value.canSend)
        assertEquals(null, alice.state.value.errorMessage)
    }

    @Test
    fun `incoming notification events fire only for newly decrypted peer messages when chat is not visibly open`() {
        var clockMs = 1_700_000_000_000L
        val hostMember = PartyMember("host", "Host", isHost = true)
        val bobMember = PartyMember("bob", "Bob", isHost = false)
        val members = listOf(hostMember, bobMember)

        val hostEvents = mutableListOf<IncomingChatNotification>()
        val bobEvents = mutableListOf<IncomingChatNotification>()
        val hostOutbox = ArrayDeque<JsonObject>()
        val bobOutbox = ArrayDeque<JsonObject>()

        val host = ListenTogetherChatSession(
            sendFrame = { hostOutbox.addLast(it) },
            nowMs = { ++clockMs },
            onIncomingNotification = { hostEvents.add(it) },
        )
        val bob = ListenTogetherChatSession(
            sendFrame = { bobOutbox.addLast(it) },
            nowMs = { ++clockMs },
            onIncomingNotification = { bobEvents.add(it) },
        )

        host.onWelcome("NOTIF1", hostMember, members, ListenTogether.Connection.LIVE)
        bob.onWelcome("NOTIF1", bobMember, members, ListenTogether.Connection.LIVE)

        fun drainAll() {
            while (hostOutbox.isNotEmpty() || bobOutbox.isNotEmpty()) {
                while (hostOutbox.isNotEmpty()) {
                    val f = hostOutbox.removeFirst()
                    val stamped = buildJsonObject {
                        f.forEach { (k, v) -> put(k, v) }
                        put("senderMemberId", JsonPrimitive("host"))
                    }
                    bob.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                }
                while (bobOutbox.isNotEmpty()) {
                    val f = bobOutbox.removeFirst()
                    val stamped = buildJsonObject {
                        f.forEach { (k, v) -> put(k, v) }
                        put("senderMemberId", JsonPrimitive("bob"))
                    }
                    host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                }
            }
        }

        drainAll()
        assertEquals(ChatConnectionStatus.ENCRYPTED, host.state.value.status)
        assertEquals(ChatConnectionStatus.ENCRYPTED, bob.state.value.status)

        // 1) Chat panel open & visible in foreground -> no notification, unread stays 0
        bob.setPanelOpen(true)
        bob.setAppForeground(true)
        bob.setChatObscured(false)
        assertTrue(bob.isChatVisiblyOpen())
        assertTrue(host.sendMessage("While chat is visible").isSuccess)
        drainAll()
        assertTrue(bobEvents.isEmpty())
        assertEquals(0, bob.state.value.unreadCount)

        // 2) Panel closed (e.g. Home / Explore / Library) -> fires notification & increments unread
        bob.setPanelOpen(false)
        assertFalse(bob.isChatVisiblyOpen())
        assertTrue(host.sendMessage("Away on Home").isSuccess)
        val firstHostWireFrame = hostOutbox.last()
        drainAll()
        assertEquals(1, bobEvents.size)
        assertEquals("NOTIF1", bobEvents[0].roomCode)
        assertEquals("Away on Home", bobEvents[0].message.text)
        assertEquals(1, bobEvents[0].unreadCount)
        assertEquals(1, bob.state.value.unreadCount)
        // Sender (Host) never gets notification for own message
        assertTrue(hostEvents.isEmpty())

        // 3) Replay of already seen wire frame does not fire duplicate notification
        bob.onFrame(
            ChatMessageWireFrame.TYPE,
            buildJsonObject {
                firstHostWireFrame.forEach { (k, v) -> put(k, v) }
                put("senderMemberId", JsonPrimitive("host"))
            },
        )
        assertEquals(1, bobEvents.size)
        assertEquals(1, bob.state.value.unreadCount)

        // 4) Panel open but obscured by Now Playing / overlay -> fires notification & increments unread
        bob.setPanelOpen(true)
        assertEquals(0, bob.state.value.unreadCount)
        bob.setChatObscured(true)
        assertFalse(bob.isChatVisiblyOpen())
        assertTrue(host.sendMessage("While player is raised").isSuccess)
        drainAll()
        assertEquals(2, bobEvents.size)
        assertEquals("While player is raised", bobEvents[1].message.text)
        assertEquals(1, bobEvents[1].unreadCount)
        assertEquals(1, bob.state.value.unreadCount)

        // 5) App backgrounded even while panel is open -> fires notification & increments unread
        bob.setChatObscured(false)
        assertEquals(0, bob.state.value.unreadCount)
        bob.setAppForeground(false)
        assertFalse(bob.isChatVisiblyOpen())
        assertTrue(host.sendMessage("While app backgrounded").isSuccess)
        drainAll()
        assertEquals(3, bobEvents.size)
        assertEquals("While app backgrounded", bobEvents[2].message.text)
        assertEquals(1, bobEvents[2].unreadCount)
        assertEquals(1, bob.state.value.unreadCount)

        // 6) Buffered out-of-order message emits notification when flushed after key arrival
        val carolMember = PartyMember("carol", "Carol", isHost = false)
        val membersWithCarol = members + carolMember
        val carolEvents = mutableListOf<IncomingChatNotification>()
        val carolOutbox = ArrayDeque<JsonObject>()
        val carol = ListenTogetherChatSession(
            sendFrame = { carolOutbox.addLast(it) },
            nowMs = { ++clockMs },
            onIncomingNotification = { carolEvents.add(it) },
        )
        carol.setPanelOpen(false)
        carol.onWelcome("NOTIF1", carolMember, membersWithCarol, ListenTogether.Connection.LIVE)
        host.onMembersChanged(membersWithCarol, hostMember)
        bob.onMembersChanged(membersWithCarol, bobMember)

        // Drain handshake between host, bob, and carol
        while (hostOutbox.isNotEmpty() || bobOutbox.isNotEmpty() || carolOutbox.isNotEmpty()) {
            while (hostOutbox.isNotEmpty()) {
                val f = hostOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("host"))
                }
                bob.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                carol.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
            while (bobOutbox.isNotEmpty()) {
                val f = bobOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("bob"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                carol.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
            while (carolOutbox.isNotEmpty()) {
                val f = carolOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("carol"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                bob.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
        }

        // Bob sends a message, and we deliver it to a fresh Dave BEFORE Dave receives epoch key,
        // then deliver key dist so Dave flushes pending message and emits notification.
        val daveMember = PartyMember("dave", "Dave", isHost = false)
        val membersWithDave = membersWithCarol + daveMember
        val daveEvents = mutableListOf<IncomingChatNotification>()
        val daveOutbox = ArrayDeque<JsonObject>()
        val dave = ListenTogetherChatSession(
            sendFrame = { daveOutbox.addLast(it) },
            nowMs = { ++clockMs },
            onIncomingNotification = { daveEvents.add(it) },
        )
        dave.setPanelOpen(false)
        dave.onWelcome("NOTIF1", daveMember, membersWithDave, ListenTogether.Connection.LIVE)
        host.onMembersChanged(membersWithDave, hostMember)
        bob.onMembersChanged(membersWithDave, bobMember)
        carol.onMembersChanged(membersWithDave, carolMember)

        // Exchange key announces first, holding back host's chatKeyDist for Dave
        val heldHostKeyDistForDave = mutableListOf<JsonObject>()
        var exchangeRounds = 0
        while ((hostOutbox.isNotEmpty() || daveOutbox.isNotEmpty() || bobOutbox.isNotEmpty()) && exchangeRounds < 20) {
            exchangeRounds++
            while (daveOutbox.isNotEmpty()) {
                val f = daveOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("dave"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                bob.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
            while (hostOutbox.isNotEmpty()) {
                val f = hostOutbox.removeFirst()
                val type = f["type"]!!.jsonPrimitive.content
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("host"))
                }
                bob.onFrame(type, stamped)
                if (type == ChatKeyDistFrame.TYPE) {
                    heldHostKeyDistForDave.add(stamped)
                } else {
                    dave.onFrame(type, stamped)
                }
            }
            while (bobOutbox.isNotEmpty()) {
                val f = bobOutbox.removeFirst()
                val stamped = buildJsonObject {
                    f.forEach { (k, v) -> put(k, v) }
                    put("senderMemberId", JsonPrimitive("bob"))
                }
                host.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
                dave.onFrame(stamped["type"]!!.jsonPrimitive.content, stamped)
            }
        }

        // Bob sends encrypted message under rotated epoch before Dave installs the key
        assertTrue(bob.sendMessage("Buffered hello for Dave").isSuccess)
        val bufferedFrame = bobOutbox.removeFirst()
        dave.onFrame(
            ChatMessageWireFrame.TYPE,
            buildJsonObject {
                bufferedFrame.forEach { (k, v) -> put(k, v) }
                put("senderMemberId", JsonPrimitive("bob"))
            },
        )
        assertTrue(daveEvents.isEmpty())

        // Now deliver the held key distribution -> flushPendingMessagesLocked decrypts & emits notification
        heldHostKeyDistForDave.forEach { dave.onFrame(ChatKeyDistFrame.TYPE, it) }
        assertEquals(1, daveEvents.size)
        assertEquals("Buffered hello for Dave", daveEvents[0].message.text)
        assertEquals(1, daveEvents[0].unreadCount)
    }
}
