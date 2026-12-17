package com.mixify.music.data.nearbyjam

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.mixify.music.data.DebugLog as Log
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.settings.AppSettings
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel coordinating Nearby Jam discovery, pairing, and Listen Together handoff.
 */
class NearbyJamViewModel @JvmOverloads constructor(
    application: Application,
    val manager: NearbyJamManager = try {
        NearbyJamService.init(application)
        NearbyJamService.manager
    } catch (_: Throwable) {
        NearbyJamManager(application)
    },
) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "NearbyJamViewModel"

        /**
         * Required runtime permissions for Nearby Connections based on Android OS version:
         * - Android 13+ (API 33+): BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, NEARBY_WIFI_DEVICES
         * - Android 12/12L (API 31-32): BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION
         * - Android 11 and below (API <= 30): ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION
         */
        fun requiredPermissions(): Array<String> {
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.NEARBY_WIFI_DEVICES,
                )
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
                else -> arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            }
        }
    }

    val uiState: StateFlow<NearbyJamUiState> = manager.uiState
    private var hostFlowJob: Job? = null

    init {
        updateHardwareAndPermissionState()
    }

    fun updateHardwareAndPermissionState() {
        val context = getApplication<Application>()
        val missing = missingPermissions(context)
        val hasPermissions = missing.isEmpty()
        val isBluetoothOn = isBluetoothEnabled(context)
        val isWifiOn = isWifiEnabled(context)
        val isLocationOn = isLocationEnabled(context)
        val isGmsAvailable = isGooglePlayServicesAvailable()
        Log.d(
            TAG,
            "State check: sdk=${Build.VERSION.SDK_INT}, hasPerms=$hasPermissions, missing=$missing, " +
                "bt=$isBluetoothOn, wifi=$isWifiOn, loc=$isLocationOn, gms=$isGmsAvailable",
        )
        manager.setHardwareAndPermissionState(
            hasPermissions = hasPermissions,
            isBluetoothOn = isBluetoothOn,
            isGmsAvailable = isGmsAvailable,
            isWifiOn = isWifiOn,
            isLocationOn = isLocationOn,
            missingPermissions = missing,
        )
    }

    private fun missingPermissions(context: Context): List<String> {
        return requiredPermissions().filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasAllRequiredPermissions(context: Context): Boolean =
        missingPermissions(context).isEmpty()

    private fun isBluetoothEnabled(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val hasBtConnect = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasBtConnect) return false
            }
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun isWifiEnabled(context: Context): Boolean {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.isWifiEnabled == true
        } catch (_: Throwable) {
            true
        }
    }

    fun isLocationRequired(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2

    private fun isLocationEnabled(context: Context): Boolean {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            LocationManagerCompat.isLocationEnabled(lm)
        } catch (_: Throwable) {
            false
        }
    }

    fun isGooglePlayServicesAvailable(): Boolean {
        return try {
            val context = getApplication<Application>()
            val availability = GoogleApiAvailability.getInstance()
            val result = availability.isGooglePlayServicesAvailable(context)
            result == ConnectionResult.SUCCESS
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveDisplayName(customNickname: String?, fallbackRole: String): String {
        val custom = customNickname?.trim()?.ifBlank { null }
        if (custom != null) return custom
        val saved = ListenTogether.nickname().trim().ifBlank { null }
        if (saved != null) return saved
        val partyName = ListenTogether.state.value.you?.displayName?.trim()?.ifBlank { null }
        if (partyName != null) return partyName
        val model = Build.MODEL?.trim()?.ifBlank { null }
        return if (model != null) "Mixify ($model)" else fallbackRole
    }

    private fun validatePrerequisites(context: Context, actionLabel: String): Boolean {
        updateHardwareAndPermissionState()
        if (!isGooglePlayServicesAvailable()) {
            manager.setError("Google Play services is required to $actionLabel.")
            return false
        }
        if (!hasAllRequiredPermissions(context)) {
            val missing = missingPermissions(context)
            Log.w(TAG, "Cannot $actionLabel: missing permissions=$missing")
            manager.setError("Required permissions are missing. Please grant Nearby & Bluetooth permissions.")
            return false
        }
        if (!isBluetoothEnabled(context)) {
            manager.setError("Bluetooth is turned off. Please enable Bluetooth to $actionLabel.")
            return false
        }
        if (isLocationRequired() && !isLocationEnabled(context)) {
            manager.setError("Location services must be enabled on this Android version to $actionLabel.")
            return false
        }
        return true
    }

    // ------------------------------------------------------------ Host Flow --

    /**
     * Starts Host flow: creates/reuses a Listen Together room, then enables Nearby visibility.
     */
    fun startHostFlow(customNickname: String? = null) {
        val context = getApplication<Application>()
        if (!validatePrerequisites(context, "start Nearby Jam")) return
        if (hostFlowJob?.isActive == true) return

        val name = resolveDisplayName(customNickname, "Mixify Host")

        hostFlowJob = viewModelScope.launch {
            manager.setCreatingRoom(true)
            val existingCode = ListenTogether.state.value.code
            val roomCode = if (!existingCode.isNullOrBlank()) {
                existingCode
            } else {
                val createResult = ListenTogether.createParty(nickname = name)
                if (createResult.isFailure) {
                    val errorMsg = createResult.exceptionOrNull()?.message
                        ?: "Failed to create Listen Together room. Check your internet connection."
                    Log.e(TAG, "Cannot start Nearby Jam: $errorMsg")
                    manager.setCreatingRoom(false)
                    manager.setError(errorMsg)
                    return@launch
                }
                createResult.getOrThrow()
            }

            manager.setCreatingRoom(false)
            val serverUrl = ListenTogether.activePartyServerBase()
                ?: ListenTogether.effectiveIdleServerBase()
            val avatarUrl = ListenTogether.myAvatarUrl()

            manager.startAdvertising(
                displayName = name,
                roomCode = roomCode,
                serverUrl = serverUrl,
                avatarUrl = avatarUrl,
            )
            NearbyJamService.enableGlobalDiscovery()
        }
    }

    fun stopHostNearbyVisibility() {
        hostFlowJob?.cancel()
        hostFlowJob = null
        if (manager.uiState.value.isCreatingRoom) {
            manager.setCreatingRoom(false)
        }
        manager.stopAdvertising()
        if (manager.uiState.value.step == JamStep.IDLE && !AppSettings.nearbyVisibility.value) {
            NearbyJamService.disableGlobalDiscovery()
        }
    }

    fun endHostJam() {
        hostFlowJob?.cancel()
        hostFlowJob = null
        if (manager.uiState.value.isCreatingRoom) {
            manager.setCreatingRoom(false)
        }
        viewModelScope.launch {
            ListenTogether.leaveParty()
            NearbyJamService.stopAll()
        }
    }

    // ------------------------------------------------------------ Guest Flow --

    /**
     * Starts Guest flow: starts scanning for nearby Mixify Jam hosts.
     */
    fun startGuestFlow(customNickname: String? = null) {
        val context = getApplication<Application>()
        if (!validatePrerequisites(context, "search for nearby Jams")) return

        val name = resolveDisplayName(customNickname, "Mixify Listener")
        manager.startDiscovery(name)
        NearbyJamService.enableGlobalDiscovery()
    }

    fun refreshDiscovery() {
        val context = getApplication<Application>()
        if (!validatePrerequisites(context, "refresh nearby scan")) return
        manager.refreshDiscovery()
    }

    fun selectHost(host: DiscoveredHost) {
        manager.requestConnection(host)
    }

    fun cancelConnection() {
        manager.cancelConnection()
    }

    fun acceptPairing() {
        val endpointId = uiState.value.pendingAuth?.endpointId ?: return
        manager.acceptPairing(endpointId)
    }

    fun rejectPairing() {
        val endpointId = uiState.value.pendingAuth?.endpointId ?: return
        manager.rejectPairing(endpointId)
    }

    fun acceptReceivedInvite(onSuccess: (roomCode: String) -> Unit = {}) {
        val invite = uiState.value.pendingInvite ?: return
        val endpointId = uiState.value.pendingInviteEndpointId
            ?: uiState.value.connectedPeers.firstOrNull()?.endpointId.orEmpty()
        val nickname = uiState.value.localDisplayName.ifBlank { ListenTogether.nickname() }

        viewModelScope.launch {
            manager.acceptInvite(invite, endpointId)

            val joinResult = if (invite.serverBaseUrl.isNotBlank() &&
                (invite.serverBaseUrl != ListenTogether.effectiveIdleServerBase() || ListenTogether.state.value.inParty)
            ) {
                if (invite.serverBaseUrl == ListenTogether.defaultServer && ListenTogether.state.value.inParty) {
                    ListenTogether.leaveParty()
                    ListenTogether.joinParty(invite.roomCode, nickname)
                } else {
                    when (
                        val res = ListenTogether.switchPartyWithRecovery(
                            targetCustomServer = invite.serverBaseUrl,
                            targetCode = invite.roomCode,
                            nickname = nickname,
                        )
                    ) {
                        is ListenTogether.SwitchPartyResult.Success -> Result.success(res.partyCode)
                        is ListenTogether.SwitchPartyResult.TargetFailedRecovered ->
                            Result.failure(Exception(res.targetError))
                        is ListenTogether.SwitchPartyResult.TargetFailedNoParty ->
                            Result.failure(Exception(res.targetError))
                    }
                }
            } else {
                ListenTogether.joinParty(invite.roomCode, nickname)
            }

            if (joinResult.isSuccess) {
                manager.notifyJoined(invite.roomCode)
                onSuccess(invite.roomCode)
            } else {
                val errorMsg = joinResult.exceptionOrNull()?.message ?: "Failed to join room"
                Log.e(TAG, "Failed to join room ${invite.roomCode}: $errorMsg")
                manager.notifyJoinFailed(errorMsg)
            }
        }
    }

    fun rejectReceivedInvite() {
        val invite = uiState.value.pendingInvite ?: return
        val endpointId = uiState.value.pendingInviteEndpointId
            ?: uiState.value.connectedPeers.firstOrNull()?.endpointId.orEmpty()
        manager.rejectInvite(invite, endpointId)
    }

    fun stopGuestScanning() {
        manager.stopDiscovery()
        if (!AppSettings.nearbyVisibility.value &&
            manager.uiState.value.step == JamStep.IDLE
        ) {
            NearbyJamService.disableGlobalDiscovery()
        }
    }

    fun setNearbyVisibility(enabled: Boolean) {
        AppSettings.setNearbyVisibility(enabled)
    }

    fun clearError() {
        manager.clearError()
    }

    override fun onCleared() {
        super.onCleared()
        val state = manager.uiState.value
        val keepAlive = NearbyJamService.globalDiscoveryEnabled.value ||
            state.isAdvertising ||
            state.isDiscovering ||
            state.connectedPeers.isNotEmpty() ||
            state.step == JamStep.JOINED ||
            state.isBusy
        if (!keepAlive) {
            manager.stopSession()
        }
    }
}
