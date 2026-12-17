package com.mixify.music.data.nearbyjam

/**
 * Operating mode for Nearby Jam.
 */
enum class JamMode {
    NONE,
    HOST,
    GUEST,
}

/**
 * Deterministic state machine stages for Nearby Jam.
 *
 * Sequence:
 * IDLE → ADVERTISING / DISCOVERING → CONNECTING → AUTHENTICATING → CONNECTED → INVITING → JOINING → JOINED
 */
enum class JamStep {
    IDLE,
    ADVERTISING,
    DISCOVERING,
    CONNECTING,
    AUTHENTICATING,
    CONNECTED,
    INVITING,
    JOINING,
    JOINED,
    DISCONNECTED,
    ERROR,
}

/**
 * Represents a nearby host discovered over BLE / Wi-Fi by a guest.
 */
data class DiscoveredHost(
    val endpointId: String,
    val endpointName: String,
    val discoveredAtMs: Long = System.currentTimeMillis(),
)

/**
 * A successfully paired and authenticated nearby device.
 */
data class NearbyPeer(
    val endpointId: String,
    val displayName: String,
    val connectedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Pending authentication pairing information requiring explicit user verification.
 *
 * Both host and guest devices display [authDigits] to ensure the connection is authentic
 * and avoid man-in-the-middle attacks.
 */
data class PendingAuth(
    val endpointId: String,
    val endpointName: String,
    val authDigits: String,
    val isIncoming: Boolean,
    val acceptedLocally: Boolean = false,
)

/**
 * Observable UI state consumed by [NearbyJamScreen].
 */
data class NearbyJamUiState(
    val mode: JamMode = JamMode.NONE,
    val step: JamStep = JamStep.IDLE,
    val localDisplayName: String = "",
    val activeRoomCode: String? = null,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val connectedPeers: List<NearbyPeer> = emptyList(),
    val pendingAuth: PendingAuth? = null,
    val pendingInvite: NearbyJamProtocol.RoomInvitePayload? = null,
    val pendingInviteEndpointId: String? = null,
    val joinedRoomCode: String? = null,
    val errorMessage: String? = null,
    val infoMessage: String? = null,
    val isAdvertising: Boolean = false,
    val isDiscovering: Boolean = false,
    val isCreatingRoom: Boolean = false,
    val connectingEndpointName: String? = null,
    val isBluetoothEnabled: Boolean = true,
    val isWifiEnabled: Boolean = true,
    val isLocationEnabled: Boolean = true,
    val hasRequiredPermissions: Boolean = false,
    val missingPermissions: List<String> = emptyList(),
    val isGooglePlayServicesAvailable: Boolean = true,
) {
    val isHost: Boolean get() = mode == JamMode.HOST
    val isGuest: Boolean get() = mode == JamMode.GUEST
    val isBusy: Boolean get() = step in setOf(
        JamStep.CONNECTING,
        JamStep.AUTHENTICATING,
        JamStep.INVITING,
        JamStep.JOINING,
    )
}

/**
 * Pure Nearby Jam UI-mode predicates that depend solely on Nearby Jam state,
 * never on whether an online Listen Together party is currently active.
 */
internal fun isNearbyJamGuestActive(uiState: NearbyJamUiState): Boolean =
    uiState.mode == JamMode.GUEST ||
        uiState.isDiscovering ||
        (
            uiState.step in setOf(
                JamStep.DISCOVERING,
                JamStep.CONNECTING,
                JamStep.AUTHENTICATING,
                JamStep.CONNECTED,
                JamStep.INVITING,
                JamStep.JOINING,
                JamStep.DISCONNECTED,
            ) && !uiState.isHost
            )

internal fun isNearbyJamHostActive(uiState: NearbyJamUiState): Boolean =
    !isNearbyJamGuestActive(uiState) && (uiState.mode == JamMode.HOST || uiState.isAdvertising)

