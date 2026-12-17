package com.mixify.music.listentogether

import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.listentogether.ListenTogetherChatCrypto
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Verifies that Listen Together chat frames never alter playback state, queue state,
 * sequence numbers, or party playhead calculations.
 */
class ListenTogetherChatSyncIsolationTest {

    @Before
    fun setUp() {
        ListenTogether.resetForTest()
    }

    @After
    fun tearDown() {
        ListenTogether.resetForTest()
    }

    @Test
    fun `chat frames do not mutate playback queue or playhead state`() {
        val welcome = buildJsonObject {
            put("type", "welcome")
            put("you", buildJsonObject {
                put("memberId", "guest-1")
                put("displayName", "Guest")
                put("isHost", false)
                put("connected", true)
            })
            put("party", buildJsonObject {
                put("code", "SYNC99")
                put("maxMembers", 5)
                put("hostOnlyControl", true)
                put("members", buildJsonArray {
                    add(buildJsonObject {
                        put("memberId", "host-1")
                        put("displayName", "Host")
                        put("isHost", true)
                        put("connected", true)
                    })
                    add(buildJsonObject {
                        put("memberId", "guest-1")
                        put("displayName", "Guest")
                        put("isHost", false)
                        put("connected", true)
                    })
                })
                put("playback", buildJsonObject {
                    put("seq", 14L)
                    put("positionMs", 42_500L)
                    put("anchorMs", 1_000_000L)
                    put("isPlaying", false)
                    put("queueSeq", 9L)
                    put("queueIndex", 0)
                    put("track", buildJsonObject {
                        put("videoId", "vid-abc")
                        put("title", "Night Drive")
                        put("artist", "Synth")
                        put("durationMs", 180_000L)
                    })
                })
                put("queue", buildJsonObject {
                    put("seq", 9L)
                    put("index", 0)
                    put("items", buildJsonArray {
                        add(buildJsonObject {
                            put("videoId", "vid-abc")
                            put("title", "Night Drive")
                            put("artist", "Synth")
                            put("durationMs", 180_000L)
                        })
                    })
                })
            })
        }

        ListenTogether.processFrame(welcome.toString(), received = 5_000L)
        val initialPartyState = ListenTogether.state.value
        val initialPosition = ListenTogether.partyPositionMs()
        val initialWait = ListenTogether.msUntilStart()

        assertEquals(14L, initialPartyState.playback.seq)
        assertEquals(9L, initialPartyState.queue.seq)
        assertEquals(42_500L, initialPosition)
        assertEquals(0L, initialWait)

        // Feed peer key announce, key request, and encrypted chat message frames
        val hostKeys = ListenTogetherChatCrypto.generateSessionKeys()
        val ts = 1_700_000_000_000L
        val sig = ListenTogetherChatCrypto.signKeyAnnounce(
            signPriv = hostKeys.signPrivate,
            roomCode = "SYNC99",
            memberId = "host-1",
            identityPub = hostKeys.signPublicBytes,
            dhPub = hostKeys.dhPublicBytes,
            keySeq = 1L,
            timestampMs = ts,
        )
        val announceFrame = buildJsonObject {
            put("type", "chatKeyAnnounce")
            put("senderMemberId", "host-1")
            put("identityPub", hostKeys.signPublicB64)
            put("dhPub", hostKeys.dhPublicB64)
            put("keySeq", 1L)
            put("timestampMs", ts)
            put("replyExpected", false)
            put("signature", ListenTogetherChatCrypto.encodeB64(sig))
        }
        ListenTogether.processFrame(announceFrame.toString(), received = 5_100L)

        // Feed chatMessage frame (even before key dist arrives)
        val dummyMsgFrame = buildJsonObject {
            put("type", "chatMessage")
            put("senderMemberId", "host-1")
            put("messageId", "m-sync-1")
            put("epoch", 1L)
            put("senderSeq", 1L)
            put("salt", "AAAAAAAAAAAAAAAAAAAAAA==")
            put("iv", "AAAAAAAAAAAAAAAA")
            put("ciphertext", "AAAAAAAAAAAAAAAAAAAAAA==")
            put("signature", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA==")
        }
        ListenTogether.processFrame(dummyMsgFrame.toString(), received = 5_200L)

        // Host verified peer registered in chat state, while playback & queue remained identical
        assertTrue(ListenTogether.chatState.value.verifiedMemberIds.contains("host-1"))
        assertEquals(initialPartyState.playback, ListenTogether.state.value.playback)
        assertEquals(initialPartyState.queue, ListenTogether.state.value.queue)
        assertEquals(initialPosition, ListenTogether.partyPositionMs())
        assertEquals(initialWait, ListenTogether.msUntilStart())
        assertEquals(14L, ListenTogether.state.value.playback.seq)
        assertEquals(9L, ListenTogether.state.value.queue.seq)

        ListenTogether.resetForTest()
        assertEquals(0, ListenTogether.chatState.value.messages.size)
        assertEquals(null, ListenTogether.state.value.code)
    }
}
