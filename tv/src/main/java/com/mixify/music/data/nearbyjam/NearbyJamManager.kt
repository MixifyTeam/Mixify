package com.mixify.music.data.nearbyjam

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The TV app's stand-in for the phone's Nearby Jam manager
 * (app/src/main/java/.../nearbyjam/NearbyJamManager.kt). A TV does not support
 * or participate in Nearby Jam (device-to-device discovery via Nearby Connections),
 * so this keeps Play services Nearby out of the TV build altogether.
 * Same signatures, no-op implementation.
 */
class NearbyJamManager(
    @Suppress("UNUSED_PARAMETER") context: Context,
) {
    companion object {
        const val SERVICE_ID = "com.mixify.music.nearbyjam"
    }

    private val _uiState = MutableStateFlow(NearbyJamUiState())
    val uiState: StateFlow<NearbyJamUiState> = _uiState.asStateFlow()

    @Suppress("UNUSED_PARAMETER")
    fun startAdvertising(
        displayName: String,
        roomCode: String,
        serverUrl: String,
        avatarUrl: String? = null,
    ) = Unit

    fun stopAdvertising() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun startDiscovery(guestDisplayName: String) = Unit

    fun refreshDiscovery() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun requestConnection(host: DiscoveredHost) = Unit

    fun cancelConnection() = Unit

    fun stopDiscovery() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun acceptPairing(endpointId: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun rejectPairing(endpointId: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun sendInvite(
        endpointId: String,
        roomCode: String,
        serverUrl: String,
        hostDisplayName: String,
        hostAvatarUrl: String?,
    ) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun acceptInvite(invite: NearbyJamProtocol.RoomInvitePayload, endpointId: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun rejectInvite(invite: NearbyJamProtocol.RoomInvitePayload, endpointId: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun notifyJoined(roomCode: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun notifyJoinFailed(errorMessage: String) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun setCreatingRoom(creating: Boolean) = Unit

    fun stopSession() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun setError(message: String) = Unit

    fun clearError() = Unit

    fun clearPendingInvite() = Unit

    fun clearPendingAuth() = Unit

    @Suppress("UNUSED_PARAMETER")
    fun setHardwareAndPermissionState(
        hasPermissions: Boolean,
        isBluetoothOn: Boolean,
        isGmsAvailable: Boolean = true,
        isWifiOn: Boolean = true,
        isLocationOn: Boolean = true,
        missingPermissions: List<String> = emptyList(),
    ) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun setPermissionsState(hasPermissions: Boolean, isBluetoothOn: Boolean) = Unit
}
