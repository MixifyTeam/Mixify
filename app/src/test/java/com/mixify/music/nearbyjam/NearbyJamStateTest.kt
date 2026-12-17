package com.mixify.music.nearbyjam

import com.mixify.music.data.nearbyjam.DiscoveredHost
import com.mixify.music.data.nearbyjam.JamMode
import com.mixify.music.data.nearbyjam.JamStep
import com.mixify.music.data.nearbyjam.NearbyJamProtocol.RoomInvitePayload
import com.mixify.music.data.nearbyjam.NearbyJamUiState
import com.mixify.music.data.nearbyjam.NearbyPeer
import com.mixify.music.data.nearbyjam.PendingAuth
import com.mixify.music.data.nearbyjam.isNearbyJamGuestActive
import com.mixify.music.data.nearbyjam.isNearbyJamHostActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyJamStateTest {

    @Test
    fun defaultState_isIdle() {
        val state = NearbyJamUiState()
        assertEquals(JamMode.NONE, state.mode)
        assertEquals(JamStep.IDLE, state.step)
        assertFalse(state.isHost)
        assertFalse(state.isGuest)
        assertFalse(state.isBusy)
        assertFalse(isNearbyJamHostActive(state))
        assertFalse(isNearbyJamGuestActive(state))
        assertTrue(state.discoveredHosts.isEmpty())
        assertTrue(state.connectedPeers.isEmpty())
        assertNull(state.pendingAuth)
        assertNull(state.pendingInvite)
    }

    @Test
    fun screenModePredicates_onlyActivateForExplicitNearbyJamState() {
        // Idle state must keep landing UI active regardless of external Listen Together parties
        assertFalse(isNearbyJamHostActive(NearbyJamUiState()))
        assertFalse(isNearbyJamGuestActive(NearbyJamUiState()))

        val hostState = NearbyJamUiState(
            mode = JamMode.HOST,
            step = JamStep.ADVERTISING,
            isAdvertising = true,
            activeRoomCode = "ABC123",
        )
        assertTrue(isNearbyJamHostActive(hostState))
        assertFalse(isNearbyJamGuestActive(hostState))

        val guestState = NearbyJamUiState(
            mode = JamMode.GUEST,
            step = JamStep.DISCOVERING,
            isDiscovering = true,
        )
        assertFalse(isNearbyJamHostActive(guestState))
        assertTrue(isNearbyJamGuestActive(guestState))
    }

    @Test
    fun hostState_transitions() {
        val hostState = NearbyJamUiState(
            mode = JamMode.HOST,
            step = JamStep.ADVERTISING,
            localDisplayName = "Host Phone",
            activeRoomCode = "XYZ789",
        )
        assertTrue(hostState.isHost)
        assertFalse(hostState.isGuest)
        assertFalse(hostState.isBusy)

        val connectingState = hostState.copy(
            step = JamStep.AUTHENTICATING,
            pendingAuth = PendingAuth("ep1", "Guest Phone", "543210", isIncoming = true),
        )
        assertTrue(connectingState.isBusy)
        assertEquals("543210", connectingState.pendingAuth?.authDigits)

        val connectedState = connectingState.copy(
            step = JamStep.CONNECTED,
            pendingAuth = null,
            connectedPeers = listOf(NearbyPeer("ep1", "Guest Phone")),
        )
        assertFalse(connectedState.isBusy)
        assertEquals(1, connectedState.connectedPeers.size)
        assertEquals("Guest Phone", connectedState.connectedPeers.first().displayName)
    }

    @Test
    fun guestState_transitions() {
        val guestState = NearbyJamUiState(
            mode = JamMode.GUEST,
            step = JamStep.DISCOVERING,
            localDisplayName = "Guest Phone",
            discoveredHosts = listOf(DiscoveredHost("h1", "Host Phone")),
        )
        assertTrue(guestState.isGuest)
        assertEquals(1, guestState.discoveredHosts.size)

        val invite = RoomInvitePayload(
            roomCode = "XYZ789",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Host Phone",
            expiresAtMs = System.currentTimeMillis() + 60_000L,
        )

        val invitingState = guestState.copy(
            step = JamStep.INVITING,
            pendingInvite = invite,
        )
        assertTrue(invitingState.isBusy)
        assertEquals("XYZ789", invitingState.pendingInvite?.roomCode)

        val joinedState = invitingState.copy(
            step = JamStep.JOINED,
            joinedRoomCode = "XYZ789",
            pendingInvite = null,
        )
        assertFalse(joinedState.isBusy)
        assertEquals("XYZ789", joinedState.joinedRoomCode)
    }

    @Test
    fun disconnectedState_andAuthAcceptedLocally() {
        val disconnected = NearbyJamUiState(
            mode = JamMode.GUEST,
            step = JamStep.DISCONNECTED,
            errorMessage = "Host disconnected",
        )
        assertFalse(disconnected.isBusy)
        assertEquals(JamStep.DISCONNECTED, disconnected.step)

        val auth = PendingAuth("ep2", "Host", "1234", isIncoming = false)
        assertFalse(auth.acceptedLocally)
        val acceptedAuth = auth.copy(acceptedLocally = true)
        assertTrue(acceptedAuth.acceptedLocally)
    }

    @Test
    fun creatingRoomAndHardwareFlags_defaultAndCopy() {
        val state = NearbyJamUiState(
            isCreatingRoom = true,
            connectingEndpointName = "Pixel",
            isWifiEnabled = false,
            isLocationEnabled = false,
            missingPermissions = listOf("android.permission.BLUETOOTH_SCAN"),
        )
        assertTrue(state.isCreatingRoom)
        assertEquals("Pixel", state.connectingEndpointName)
        assertFalse(state.isWifiEnabled)
        assertFalse(state.isLocationEnabled)
        assertEquals(1, state.missingPermissions.size)
    }
}
