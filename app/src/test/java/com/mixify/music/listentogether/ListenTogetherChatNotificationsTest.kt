package com.mixify.music.listentogether

import com.mixify.music.data.listentogether.ChatMessage
import com.mixify.music.data.listentogether.ChatNotificationDelivery
import com.mixify.music.data.listentogether.ChatNotificationPolicyInput
import com.mixify.music.data.listentogether.IncomingChatNotification
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.listentogether.ListenTogetherChatNotifications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ListenTogetherChatNotificationsTest {

    private fun peerMessage(
        id: String = "msg-1",
        text: String = "Secret encore track!",
        sender: String = "Alex",
        isOwn: Boolean = false,
    ) = ChatMessage(
        messageId = id,
        epoch = 1L,
        senderMemberId = if (isOwn) "me" else "peer-1",
        senderName = sender,
        senderAvatarUrl = null,
        text = text,
        sentAtMs = 1_700_000_000_000L,
        senderSeq = 1L,
        isOwn = isOwn,
        verified = true,
    )

    @Before
    fun setUp() {
        ListenTogetherChatNotifications.onPartyEnded()
        ListenTogetherChatNotifications.setAppForeground(true)
    }

    @After
    fun tearDown() {
        ListenTogetherChatNotifications.onPartyEnded()
        ListenTogetherChatNotifications.setAppForeground(true)
    }

    @Test
    fun `delivery policy suppresses when disabled, not in party, wrong room, own message, open chat, or duplicate`() {
        val base = ChatNotificationPolicyInput(
            enabled = true,
            inParty = true,
            activeRoomCode = "ABC123",
            eventRoomCode = "ABC123",
            isOwnMessage = false,
            isChatVisiblyOpen = false,
            isAppForeground = true,
            alreadyNotified = false,
        )

        assertEquals(ChatNotificationDelivery.IN_APP_BANNER, ListenTogetherChatNotifications.evaluateDelivery(base))
        assertEquals(
            ChatNotificationDelivery.SYSTEM_NOTIFICATION,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(isAppForeground = false)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(enabled = false)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(inParty = false)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(activeRoomCode = null)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(eventRoomCode = "OTHER9")),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(isOwnMessage = true)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(isChatVisiblyOpen = true)),
        )
        assertEquals(
            ChatNotificationDelivery.SUPPRESS,
            ListenTogetherChatNotifications.evaluateDelivery(base.copy(alreadyNotified = true)),
        )
    }

    @Test
    fun `preview privacy and lock screen public content never leak plaintext or keys`() {
        val secretBody = "Meet backstage at 9pm secret123"
        val msg = peerMessage(text = secretBody, sender = "Maya")

        // Previews ON: unlocked body shows plaintext, lock-screen public content stays generic
        val previewsOn = ListenTogetherChatNotifications.formatDisplayContent(
            message = msg,
            unreadCount = 2,
            showPreviews = true,
        )
        assertFalse(previewsOn.isPreviewHidden)
        assertEquals("Maya · Party chat", previewsOn.title)
        assertEquals(secretBody, previewsOn.body)
        assertEquals("Listen Together", previewsOn.publicTitle)
        assertFalse(previewsOn.publicBody.contains(secretBody))
        assertFalse(previewsOn.publicBody.contains("Maya"))

        // Previews OFF: neither unlocked nor public version reveals message body or sender
        val previewsOff = ListenTogetherChatNotifications.formatDisplayContent(
            message = msg,
            unreadCount = 3,
            showPreviews = false,
        )
        assertTrue(previewsOff.isPreviewHidden)
        assertEquals("Party chat", previewsOff.title)
        assertFalse(previewsOff.body.contains(secretBody))
        assertFalse(previewsOff.body.contains("Maya"))
        assertFalse(previewsOff.publicBody.contains(secretBody))

        val hiddenBanner = ListenTogetherChatNotifications.formatBanner(
            IncomingChatNotification(roomCode = "ROOM1", message = msg, unreadCount = 1),
            showPreviews = false,
        )
        assertTrue(hiddenBanner.isPreviewHidden)
        assertFalse(hiddenBanner.previewText.contains(secretBody))
    }

    @Test
    fun `coordinator shows foreground banner, ignores duplicates and own messages, and clears on open or leave`() {
        val activeParty = ListenTogether.State(code = "PARTY7")
        val msg1 = peerMessage(id = "m1", text = "Play track 2!", sender = "Sam")

        // 1) Foreground away from chat -> banner shown
        ListenTogetherChatNotifications.setAppForeground(true)
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("PARTY7", msg1, unreadCount = 1),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        val banner = ListenTogetherChatNotifications.activeBanner.value
        assertNotNull(banner)
        assertEquals("m1", banner?.messageId)
        assertEquals("Sam", banner?.senderName)
        assertEquals("Play track 2!", banner?.previewText)

        // 2) Duplicate messageId does not re-trigger after dismissal
        ListenTogetherChatNotifications.dismissBanner()
        assertNull(ListenTogetherChatNotifications.activeBanner.value)
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("PARTY7", msg1, unreadCount = 1),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        assertNull(ListenTogetherChatNotifications.activeBanner.value)

        // 3) Own message never produces a banner
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("PARTY7", peerMessage(id = "m2", isOwn = true), unreadCount = 1),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        assertNull(ListenTogetherChatNotifications.activeBanner.value)

        // 4) Wrong party room code never produces a banner
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("OTHER1", peerMessage(id = "m3"), unreadCount = 1),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        assertNull(ListenTogetherChatNotifications.activeBanner.value)

        // 5) Opening chat visibly clears active banner
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("PARTY7", peerMessage(id = "m4", text = "Hello"), unreadCount = 2),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        assertNotNull(ListenTogetherChatNotifications.activeBanner.value)
        ListenTogetherChatNotifications.onChatVisibilityChanged(true)
        assertNull(ListenTogetherChatNotifications.activeBanner.value)

        // 6) Leaving party clears active banner
        ListenTogetherChatNotifications.onIncomingMessage(
            event = IncomingChatNotification("PARTY7", peerMessage(id = "m5", text = "Bye"), unreadCount = 3),
            partyState = activeParty,
            isChatVisiblyOpen = false,
        )
        assertNotNull(ListenTogetherChatNotifications.activeBanner.value)
        ListenTogetherChatNotifications.onPartyEnded()
        assertNull(ListenTogetherChatNotifications.activeBanner.value)
    }
}
