package com.mixify.music.data.nearbyjam

import android.content.Context
import android.os.Build
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.mixify.music.data.DebugLog as Log
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Manages Google Play services Nearby Connections for Mixify Nearby Jam.
 *
 * Responsibilities:
 * - Advertising presence as Host using [Strategy.P2P_STAR]
 * - Discovering nearby Hosts as Guest with automatic failure recovery
 * - Authenticated connection lifecycle with PIN / authentication token verification
 * - Secure exchange of [NearbyJamProtocol] messages
 * - Clean teardown and resource release
 */
class NearbyJamManager(
    context: Context,
    connectionsClient: ConnectionsClient? = null,
) {
    private val connectionsClient: ConnectionsClient? = connectionsClient ?: try {
        Nearby.getConnectionsClient(context.applicationContext)
    } catch (e: Throwable) {
        Log.e(TAG, "Failed to initialize Nearby ConnectionsClient: ${e.message}", e)
        null
    }

    companion object {
        private const val TAG = "NearbyJamManager"
        const val SERVICE_ID = "com.mixify.music.nearbyjam"
        val STRATEGY: Strategy = Strategy.P2P_STAR

        private const val MAX_DISCOVERY_RETRIES = 3
        private const val MAX_ADVERTISING_RETRIES = 3
        private const val CONNECTION_TIMEOUT_MS = 25_000L
        private const val AUTH_TIMEOUT_MS = 35_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(NearbyJamUiState())
    val uiState: StateFlow<NearbyJamUiState> = _uiState.asStateFlow()

    // Host session parameters when advertising
    private var hostRoomCode: String? = null
    private var hostServerUrl: String? = null
    private var hostAvatarUrl: String? = null

    // Track endpoints and display names
    private val endpointNames = ConcurrentHashMap<String, String>()
    private val intentionallyDisconnecting = ConcurrentHashMap.newKeySet<String>()
    private var activeConnectingEndpointId: String? = null

    // Retry and timeout jobs
    private var discoveryRetryJob: Job? = null
    private var advertisingRetryJob: Job? = null
    private var connectionTimeoutJob: Job? = null
    private var authTimeoutJob: Job? = null
    private var discoveryGeneration = 0L
    private var advertisingGeneration = 0L

    // ------------------------------------------------------------ Callbacks --

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes()
            if (bytes == null) {
                Log.d(TAG, "Ignoring non-bytes payload type=${payload.type} from $endpointId")
                return
            }
            Log.d(TAG, "Payload received from $endpointId (${bytes.size} bytes)")
            handleIncomingBytes(endpointId, bytes)
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.FAILURE) {
                Log.w(TAG, "Payload transfer failed for $endpointId (payloadId=${update.payloadId})")
            }
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            connectionTimeoutJob?.cancel()
            activeConnectingEndpointId = endpointId
            endpointNames[endpointId] = info.endpointName

            val authDigits = info.authenticationDigits.ifBlank {
                info.authenticationToken.takeLast(4)
            }
            Log.i(
                TAG,
                "Connection initiated with $endpointId (${info.endpointName}), " +
                    "incoming=${info.isIncomingConnection}, authDigits=$authDigits",
            )

            startAuthTimeout(endpointId, info.endpointName)

            _uiState.update { current ->
                current.copy(
                    step = JamStep.AUTHENTICATING,
                    connectingEndpointName = info.endpointName,
                    pendingAuth = PendingAuth(
                        endpointId = endpointId,
                        endpointName = info.endpointName,
                        authDigits = authDigits,
                        isIncoming = info.isIncomingConnection,
                        acceptedLocally = false,
                    ),
                    errorMessage = null,
                    infoMessage = "Verify code $authDigits with ${info.endpointName}",
                )
            }
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            connectionTimeoutJob?.cancel()
            authTimeoutJob?.cancel()
            if (activeConnectingEndpointId == endpointId) {
                activeConnectingEndpointId = null
            }

            val name = endpointNames[endpointId] ?: _uiState.value.connectingEndpointName ?: "Nearby Device"
            val statusCode = result.status.statusCode
            val statusLabel = ConnectionsStatusCodes.getStatusCodeString(statusCode)

            if (result.status.isSuccess) {
                Log.i(TAG, "Connection succeeded with $endpointId ($name) [status=$statusLabel]")
                val newPeer = NearbyPeer(endpointId, name)
                _uiState.update { current ->
                    val updatedPeers = current.connectedPeers.filterNot { it.endpointId == endpointId } + newPeer
                    current.copy(
                        step = JamStep.CONNECTED,
                        connectedPeers = updatedPeers,
                        pendingAuth = null,
                        connectingEndpointName = null,
                        errorMessage = null,
                        infoMessage = "Connected to $name",
                    )
                }

                // If this device is the Host, automatically send the room invitation
                // now that the authenticated channel is open.
                if (_uiState.value.isHost) {
                    val code = hostRoomCode
                    val server = hostServerUrl
                    if (!code.isNullOrBlank() && !server.isNullOrBlank()) {
                        sendInvite(
                            endpointId = endpointId,
                            roomCode = code,
                            serverUrl = server,
                            hostDisplayName = _uiState.value.localDisplayName,
                            hostAvatarUrl = hostAvatarUrl,
                        )
                    } else {
                        Log.w(TAG, "Connected as host to $endpointId but roomCode/serverUrl is missing")
                    }
                }
            } else {
                Log.w(
                    TAG,
                    "Connection failed with $endpointId ($name): code=$statusCode ($statusLabel), " +
                        "msg=${result.status.statusMessage}",
                )
                endpointNames.remove(endpointId)
                val failureMsg = when (statusCode) {
                    ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED ->
                        "$name declined the connection."
                    ConnectionsStatusCodes.STATUS_ENDPOINT_IO_ERROR ->
                        "Lost connection with $name during pairing. Please try again."
                    ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN ->
                        "$name is no longer nearby."
                    else ->
                        "Could not connect to $name ($statusLabel). Please try again."
                }

                val shouldResumeGuestDiscovery = !_uiState.value.isHost && _uiState.value.mode == JamMode.GUEST
                _uiState.update { current ->
                    current.copy(
                        step = if (current.isHost) {
                            if (current.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING
                        } else if (shouldResumeGuestDiscovery) {
                            JamStep.DISCOVERING
                        } else {
                            JamStep.DISCONNECTED
                        },
                        pendingAuth = if (current.pendingAuth?.endpointId == endpointId) null else current.pendingAuth,
                        connectingEndpointName = null,
                        errorMessage = failureMsg,
                    )
                }

                if (shouldResumeGuestDiscovery) {
                    resumeDiscoveryAfterConnectionAttempt()
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            connectionTimeoutJob?.cancel()
            if (_uiState.value.pendingAuth?.endpointId == endpointId) {
                authTimeoutJob?.cancel()
            }
            if (activeConnectingEndpointId == endpointId) {
                activeConnectingEndpointId = null
            }

            val wasIntentional = intentionallyDisconnecting.remove(endpointId)
            val name = endpointNames.remove(endpointId) ?: "Device"
            Log.i(TAG, "Disconnected from $endpointId ($name), intentional=$wasIntentional")

            _uiState.update { current ->
                val remaining = current.connectedPeers.filterNot { it.endpointId == endpointId }
                val nextStep = when {
                    remaining.isNotEmpty() -> JamStep.CONNECTED
                    current.step == JamStep.JOINED -> JamStep.JOINED
                    current.isHost && current.isAdvertising -> JamStep.ADVERTISING
                    current.isHost -> JamStep.DISCONNECTED
                    current.isDiscovering -> JamStep.DISCOVERING
                    current.mode == JamMode.GUEST -> JamStep.DISCONNECTED
                    else -> JamStep.IDLE
                }
                val info = when {
                    current.step == JamStep.JOINED ->
                        "Nearby device link closed; Jam music sync remains active."
                    wasIntentional ->
                        "Disconnected from $name."
                    else ->
                        "Connection with $name was lost."
                }
                current.copy(
                    step = nextStep,
                    connectedPeers = remaining,
                    pendingAuth = if (current.pendingAuth?.endpointId == endpointId) null else current.pendingAuth,
                    pendingInvite = if (current.pendingInviteEndpointId == endpointId) null else current.pendingInvite,
                    pendingInviteEndpointId = if (current.pendingInviteEndpointId == endpointId) null else current.pendingInviteEndpointId,
                    connectingEndpointName = null,
                    infoMessage = info,
                )
            }
        }
    }

    private val endpointDiscoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId != SERVICE_ID) {
                Log.d(TAG, "Ignoring endpoint $endpointId with mismatched serviceId=${info.serviceId}")
                return
            }
            val cleanName = info.endpointName.trim().ifBlank { "Mixify Host" }
            val now = System.currentTimeMillis()
            Log.i(TAG, "Discovered endpoint: id=$endpointId, name='$cleanName', serviceId=${info.serviceId}")

            _uiState.update { current ->
                val existingIdx = current.discoveredHosts.indexOfFirst { it.endpointId == endpointId }
                val updated = if (existingIdx >= 0) {
                    current.discoveredHosts.toMutableList().apply {
                        this[existingIdx] = DiscoveredHost(endpointId, cleanName, now)
                    }
                } else {
                    current.discoveredHosts + DiscoveredHost(endpointId, cleanName, now)
                }
                current.copy(
                    discoveredHosts = updated,
                    infoMessage = "Found ${updated.size} nearby Mixify device(s).",
                )
            }
        }

        override fun onEndpointLost(endpointId: String) {
            Log.i(TAG, "Lost endpoint: id=$endpointId")
            _uiState.update { current ->
                val updated = current.discoveredHosts.filterNot { it.endpointId == endpointId }
                current.copy(
                    discoveredHosts = updated,
                    infoMessage = if (updated.isEmpty() && current.isDiscovering) {
                        "Searching for nearby Mixify devices..."
                    } else {
                        current.infoMessage
                    },
                )
            }
        }
    }

    // ------------------------------------------------------------ Host Operations --

    /**
     * Starts Nearby Connections advertising as a Jam Host.
     */
    fun startAdvertising(
        displayName: String,
        roomCode: String,
        serverUrl: String,
        avatarUrl: String? = null,
    ) {
        val safeName = displayName.trim().ifBlank { "Mixify Host" }
        advertisingRetryJob?.cancel()
        discoveryRetryJob?.cancel()
        connectionTimeoutJob?.cancel()

        // Always stop any lingering discovery before advertising under Strategy.P2P_STAR
        // to avoid radio contention or STATUS_ALREADY_HAVE_ACTIVE_STRATEGY.
        runCatching { connectionsClient?.stopDiscovery() }

        hostRoomCode = roomCode
        hostServerUrl = serverUrl
        hostAvatarUrl = avatarUrl

        val generation = ++advertisingGeneration
        _uiState.update {
            it.copy(
                isAdvertising = true,
                isDiscovering = false,
                isCreatingRoom = false,
                mode = JamMode.HOST,
                step = JamStep.ADVERTISING,
                localDisplayName = safeName,
                activeRoomCode = roomCode,
                discoveredHosts = emptyList(),
                errorMessage = null,
                infoMessage = "Starting nearby broadcast as $safeName...",
            )
        }

        Log.i(
            TAG,
            "startAdvertising(name='$safeName', roomCode='$roomCode', serviceId=$SERVICE_ID, " +
                "strategy=$STRATEGY, sdk=${Build.VERSION.SDK_INT})",
        )
        doStartAdvertising(safeName, generation, attempt = 0)
    }

    private fun doStartAdvertising(safeName: String, generation: Long, attempt: Int) {
        if (generation != advertisingGeneration) return
        val client = connectionsClient
        if (client == null) {
            _uiState.update {
                it.copy(
                    isAdvertising = false,
                    step = JamStep.ERROR,
                    errorMessage = "Google Play services Nearby Connections is unavailable on this device.",
                )
            }
            return
        }

        try {
            val options = AdvertisingOptions.Builder()
                .setStrategy(STRATEGY)
                .build()

            client.startAdvertising(
                safeName,
                SERVICE_ID,
                connectionLifecycleCallback,
                options,
            ).addOnSuccessListener {
                if (generation != advertisingGeneration) return@addOnSuccessListener
                Log.i(TAG, "Advertising started successfully as '$safeName' (attempt=${attempt + 1})")
                _uiState.update {
                    it.copy(
                        isAdvertising = true,
                        step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING,
                        errorMessage = null,
                        infoMessage = "Your Jam is discoverable by nearby devices.",
                    )
                }
            }.addOnFailureListener { error ->
                if (generation != advertisingGeneration) return@addOnFailureListener
                val statusCode = (error as? ApiException)?.statusCode
                val statusLabel = statusCode?.let { ConnectionsStatusCodes.getStatusCodeString(it) } ?: "UNKNOWN"
                Log.e(
                    TAG,
                    "startAdvertising failed (attempt=${attempt + 1}, code=$statusCode [$statusLabel]): ${error.message}",
                    error,
                )

                when {
                    statusCode == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING && attempt == 0 -> {
                        Log.w(TAG, "Already advertising; resetting and retrying")
                        runCatching { client.stopAdvertising() }
                        scheduleAdvertisingRetry(safeName, generation, attempt + 1, delayMs = 350L)
                    }
                    isTransientNearbyError(statusCode) && attempt < MAX_ADVERTISING_RETRIES -> {
                        runCatching { client.stopAdvertising() }
                        if (statusCode == ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY) {
                            runCatching { client.stopDiscovery() }
                            runCatching { client.stopAllEndpoints() }
                        }
                        val backoff = 1200L * (attempt + 1)
                        _uiState.update {
                            it.copy(
                                infoMessage = "Retrying nearby broadcast (${attempt + 1}/$MAX_ADVERTISING_RETRIES)...",
                            )
                        }
                        scheduleAdvertisingRetry(safeName, generation, attempt + 1, delayMs = backoff)
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isAdvertising = false,
                                step = JamStep.ERROR,
                                errorMessage = humanReadableNearbyError(statusCode, error, isAdvertising = true),
                            )
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting advertising: ${e.message}", e)
            _uiState.update {
                it.copy(
                    isAdvertising = false,
                    step = JamStep.ERROR,
                    errorMessage = "Missing required Bluetooth or Nearby permissions. Please grant permissions and retry.",
                )
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Unexpected error starting advertising: ${e.message}", e)
            _uiState.update {
                it.copy(
                    isAdvertising = false,
                    step = JamStep.ERROR,
                    errorMessage = "Could not start nearby broadcast: ${e.localizedMessage ?: "Unknown error"}",
                )
            }
        }
    }

    private fun scheduleAdvertisingRetry(
        safeName: String,
        generation: Long,
        nextAttempt: Int,
        delayMs: Long,
    ) {
        advertisingRetryJob?.cancel()
        advertisingRetryJob = scope.launch {
            delay(delayMs)
            if (generation == advertisingGeneration && _uiState.value.isAdvertising) {
                Log.i(TAG, "Retrying startAdvertising attempt=${nextAttempt + 1}")
                doStartAdvertising(safeName, generation, nextAttempt)
            }
        }
    }

    /**
     * Stops advertising without closing already connected peers.
     */
    fun stopAdvertising() {
        advertisingGeneration++
        advertisingRetryJob?.cancel()
        advertisingRetryJob = null
        try {
            connectionsClient?.stopAdvertising()
            Log.i(TAG, "Advertising stopped")
            _uiState.update { current ->
                val nextStep = when {
                    current.step == JamStep.JOINED -> JamStep.JOINED
                    current.connectedPeers.isNotEmpty() -> JamStep.CONNECTED
                    current.isDiscovering -> JamStep.DISCOVERING
                    else -> JamStep.IDLE
                }
                val nextMode = when {
                    current.isDiscovering -> JamMode.GUEST
                    current.connectedPeers.isNotEmpty() -> current.mode
                    else -> JamMode.NONE
                }
                val clearHostRoom = nextMode == JamMode.NONE && nextStep == JamStep.IDLE
                if (clearHostRoom) {
                    hostRoomCode = null
                    hostServerUrl = null
                    hostAvatarUrl = null
                }
                current.copy(
                    isAdvertising = false,
                    mode = nextMode,
                    step = nextStep,
                    activeRoomCode = if (clearHostRoom) null else current.activeRoomCode,
                    infoMessage = "Nearby visibility turned off.",
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping advertising: ${e.message}")
        }
    }

    // ------------------------------------------------------------ Guest Operations --

    /**
     * Starts Nearby Connections discovery as a Guest searching for nearby Jam Hosts.
     */
    fun startDiscovery(guestDisplayName: String) {
        val safeName = guestDisplayName.trim().ifBlank { "Mixify Listener" }
        discoveryRetryJob?.cancel()
        advertisingRetryJob?.cancel()
        connectionTimeoutJob?.cancel()

        // Always stop any lingering advertising before discovering under Strategy.P2P_STAR
        // to avoid radio contention or mode conflicts.
        runCatching { connectionsClient?.stopAdvertising() }

        val generation = ++discoveryGeneration
        _uiState.update {
            it.copy(
                isDiscovering = true,
                isAdvertising = false,
                mode = JamMode.GUEST,
                step = JamStep.DISCOVERING,
                localDisplayName = safeName,
                discoveredHosts = emptyList(),
                connectingEndpointName = null,
                errorMessage = null,
                infoMessage = "Searching for nearby Mixify devices...",
            )
        }

        Log.i(
            TAG,
            "startDiscovery(guest='$safeName', serviceId=$SERVICE_ID, strategy=$STRATEGY, sdk=${Build.VERSION.SDK_INT})",
        )
        doStartDiscovery(generation, attempt = 0)
    }

    /**
     * Cleanly restarts discovery to clear stale results and recover from radio hiccups.
     */
    fun refreshDiscovery() {
        val currentName = _uiState.value.localDisplayName.ifBlank { "Mixify Listener" }
        Log.i(TAG, "Refreshing nearby discovery for '$currentName'")
        runCatching { connectionsClient?.stopDiscovery() }
        discoveryRetryJob?.cancel()
        val generation = ++discoveryGeneration
        _uiState.update {
            it.copy(
                isDiscovering = true,
                mode = JamMode.GUEST,
                step = JamStep.DISCOVERING,
                discoveredHosts = emptyList(),
                errorMessage = null,
                infoMessage = "Refreshing nearby scan...",
            )
        }
        discoveryRetryJob = scope.launch {
            delay(250L)
            if (generation == discoveryGeneration) {
                doStartDiscovery(generation, attempt = 0)
            }
        }
    }

    private fun resumeDiscoveryAfterConnectionAttempt() {
        val generation = ++discoveryGeneration
        _uiState.update {
            it.copy(
                isDiscovering = true,
                mode = JamMode.GUEST,
                step = JamStep.DISCOVERING,
            )
        }
        discoveryRetryJob?.cancel()
        discoveryRetryJob = scope.launch {
            delay(300L)
            if (generation == discoveryGeneration) {
                doStartDiscovery(generation, attempt = 0)
            }
        }
    }

    private fun doStartDiscovery(generation: Long, attempt: Int) {
        if (generation != discoveryGeneration) return
        val client = connectionsClient
        if (client == null) {
            _uiState.update {
                it.copy(
                    isDiscovering = false,
                    step = JamStep.ERROR,
                    errorMessage = "Google Play services Nearby Connections is unavailable on this device.",
                )
            }
            return
        }

        try {
            val options = DiscoveryOptions.Builder()
                .setStrategy(STRATEGY)
                .build()

            client.startDiscovery(
                SERVICE_ID,
                endpointDiscoveryCallback,
                options,
            ).addOnSuccessListener {
                if (generation != discoveryGeneration) return@addOnSuccessListener
                Log.i(TAG, "Discovery started successfully (attempt=${attempt + 1})")
                _uiState.update {
                    it.copy(
                        isDiscovering = true,
                        step = if (it.step == JamStep.ERROR || it.step == JamStep.DISCONNECTED) {
                            JamStep.DISCOVERING
                        } else {
                            it.step
                        },
                        errorMessage = null,
                        infoMessage = if (it.discoveredHosts.isEmpty()) {
                            "Searching for nearby Mixify devices..."
                        } else {
                            "Found ${it.discoveredHosts.size} nearby Mixify device(s)."
                        },
                    )
                }
            }.addOnFailureListener { error ->
                if (generation != discoveryGeneration) return@addOnFailureListener
                val statusCode = (error as? ApiException)?.statusCode
                val statusLabel = statusCode?.let { ConnectionsStatusCodes.getStatusCodeString(it) } ?: "UNKNOWN"
                Log.e(
                    TAG,
                    "startDiscovery failed (attempt=${attempt + 1}, code=$statusCode [$statusLabel]): ${error.message}",
                    error,
                )

                when {
                    statusCode == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING && attempt == 0 -> {
                        Log.w(TAG, "Already discovering; stopping and restarting discovery")
                        runCatching { client.stopDiscovery() }
                        scheduleDiscoveryRetry(generation, attempt + 1, delayMs = 350L)
                    }
                    isTransientNearbyError(statusCode) && attempt < MAX_DISCOVERY_RETRIES -> {
                        runCatching { client.stopDiscovery() }
                        if (statusCode == ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY) {
                            runCatching { client.stopAdvertising() }
                            runCatching { client.stopAllEndpoints() }
                        }
                        val backoff = 1500L * (attempt + 1)
                        _uiState.update {
                            it.copy(
                                infoMessage = "Scan interrupted ($statusLabel), retrying (${attempt + 1}/$MAX_DISCOVERY_RETRIES)...",
                            )
                        }
                        scheduleDiscoveryRetry(generation, attempt + 1, delayMs = backoff)
                    }
                    else -> {
                        _uiState.update {
                            it.copy(
                                isDiscovering = false,
                                step = JamStep.ERROR,
                                errorMessage = humanReadableNearbyError(statusCode, error, isAdvertising = false),
                            )
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException starting discovery: ${e.message}", e)
            _uiState.update {
                it.copy(
                    isDiscovering = false,
                    step = JamStep.ERROR,
                    errorMessage = "Missing required Bluetooth, Nearby Wi-Fi, or Location permissions.",
                )
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Unexpected error starting discovery: ${e.message}", e)
            _uiState.update {
                it.copy(
                    isDiscovering = false,
                    step = JamStep.ERROR,
                    errorMessage = "Could not scan for nearby devices: ${e.localizedMessage ?: "Unknown error"}",
                )
            }
        }
    }

    private fun scheduleDiscoveryRetry(generation: Long, nextAttempt: Int, delayMs: Long) {
        discoveryRetryJob?.cancel()
        discoveryRetryJob = scope.launch {
            delay(delayMs)
            if (generation == discoveryGeneration && _uiState.value.isDiscovering) {
                Log.i(TAG, "Retrying startDiscovery attempt=${nextAttempt + 1}")
                doStartDiscovery(generation, nextAttempt)
            }
        }
    }

    /**
     * Sends a connection request to a discovered host.
     */
    fun requestConnection(host: DiscoveredHost) {
        val safeName = _uiState.value.localDisplayName.ifBlank { "Mixify Listener" }
        discoveryRetryJob?.cancel()
        discoveryGeneration++

        // Stopping discovery before requesting connection avoids radio contention on
        // Bluetooth/Wi-Fi Direct hardware during the Nearby Connections handshake.
        if (_uiState.value.isDiscovering) {
            Log.d(TAG, "Pausing discovery before requesting connection to ${host.endpointId}")
            runCatching { connectionsClient?.stopDiscovery() }
        }

        activeConnectingEndpointId = host.endpointId
        _uiState.update {
            it.copy(
                isDiscovering = false,
                step = JamStep.CONNECTING,
                connectingEndpointName = host.endpointName,
                errorMessage = null,
                infoMessage = "Connecting to ${host.endpointName}...",
            )
        }

        val client = connectionsClient
        if (client == null) {
            _uiState.update {
                it.copy(
                    step = JamStep.ERROR,
                    connectingEndpointName = null,
                    errorMessage = "Nearby Connections is unavailable.",
                )
            }
            return
        }

        startConnectionTimeout(host)

        try {
            Log.i(TAG, "Sending requestConnection(name='$safeName', endpointId=${host.endpointId}, host='${host.endpointName}')")
            client.requestConnection(
                safeName,
                host.endpointId,
                connectionLifecycleCallback,
            ).addOnSuccessListener {
                Log.i(TAG, "Connection request accepted by Nearby API for ${host.endpointId}")
            }.addOnFailureListener { error ->
                connectionTimeoutJob?.cancel()
                if (activeConnectingEndpointId == host.endpointId) {
                    activeConnectingEndpointId = null
                }
                val statusCode = (error as? ApiException)?.statusCode
                val statusLabel = statusCode?.let { ConnectionsStatusCodes.getStatusCodeString(it) } ?: "UNKNOWN"
                Log.e(
                    TAG,
                    "Failed to request connection to ${host.endpointId} (code=$statusCode [$statusLabel]): ${error.message}",
                    error,
                )
                val msg = when (statusCode) {
                    ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN ->
                        "${host.endpointName} is no longer discoverable. Refreshing scan..."
                    ConnectionsStatusCodes.STATUS_ALREADY_CONNECTED_TO_ENDPOINT ->
                        "Already connected to ${host.endpointName}."
                    else ->
                        "Failed to connect to ${host.endpointName} ($statusLabel). Please try again."
                }
                _uiState.update {
                    val updatedHosts = if (statusCode == ConnectionsStatusCodes.STATUS_ENDPOINT_UNKNOWN) {
                        it.discoveredHosts.filterNot { h -> h.endpointId == host.endpointId }
                    } else {
                        it.discoveredHosts
                    }
                    it.copy(
                        step = JamStep.DISCOVERING,
                        discoveredHosts = updatedHosts,
                        connectingEndpointName = null,
                        errorMessage = msg,
                    )
                }
                resumeDiscoveryAfterConnectionAttempt()
            }
        } catch (e: SecurityException) {
            connectionTimeoutJob?.cancel()
            activeConnectingEndpointId = null
            Log.e(TAG, "SecurityException requesting connection: ${e.message}", e)
            _uiState.update {
                it.copy(
                    step = JamStep.ERROR,
                    connectingEndpointName = null,
                    errorMessage = "Nearby permissions are required to connect.",
                )
            }
        } catch (e: Throwable) {
            connectionTimeoutJob?.cancel()
            activeConnectingEndpointId = null
            Log.e(TAG, "Error requesting connection to ${host.endpointId}: ${e.message}", e)
            _uiState.update {
                it.copy(
                    step = JamStep.DISCOVERING,
                    connectingEndpointName = null,
                    errorMessage = "Failed to connect to ${host.endpointName}: ${e.localizedMessage ?: "Unknown error"}",
                )
            }
            resumeDiscoveryAfterConnectionAttempt()
        }
    }

    /**
     * Cancels an in-progress connection attempt and resumes discovery.
     */
    fun cancelConnection() {
        connectionTimeoutJob?.cancel()
        authTimeoutJob?.cancel()
        val endpointId = activeConnectingEndpointId ?: _uiState.value.pendingAuth?.endpointId
        activeConnectingEndpointId = null
        if (endpointId != null) {
            intentionallyDisconnecting.add(endpointId)
            runCatching { connectionsClient?.disconnectFromEndpoint(endpointId) }
        }
        Log.i(TAG, "Cancelled connection attempt (endpointId=$endpointId)")
        _uiState.update {
            it.copy(
                pendingAuth = null,
                connectingEndpointName = null,
                infoMessage = "Connection cancelled.",
            )
        }
        if (!_uiState.value.isHost) {
            resumeDiscoveryAfterConnectionAttempt()
        } else {
            _uiState.update {
                it.copy(
                    step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING,
                )
            }
        }
    }

    private fun startConnectionTimeout(host: DiscoveredHost) {
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = scope.launch {
            delay(CONNECTION_TIMEOUT_MS)
            if (_uiState.value.step == JamStep.CONNECTING && activeConnectingEndpointId == host.endpointId) {
                Log.w(TAG, "Connection attempt to ${host.endpointId} (${host.endpointName}) timed out after ${CONNECTION_TIMEOUT_MS}ms")
                intentionallyDisconnecting.add(host.endpointId)
                runCatching { connectionsClient?.disconnectFromEndpoint(host.endpointId) }
                activeConnectingEndpointId = null
                _uiState.update {
                    it.copy(
                        step = JamStep.DISCOVERING,
                        connectingEndpointName = null,
                        errorMessage = "Connection to ${host.endpointName} timed out. Make sure both devices are close and Nearby Jam is open on the host.",
                    )
                }
                resumeDiscoveryAfterConnectionAttempt()
            }
        }
    }

    private fun startAuthTimeout(endpointId: String, endpointName: String) {
        authTimeoutJob?.cancel()
        authTimeoutJob = scope.launch {
            delay(AUTH_TIMEOUT_MS)
            val pending = _uiState.value.pendingAuth
            if (_uiState.value.step == JamStep.AUTHENTICATING && pending?.endpointId == endpointId) {
                Log.w(TAG, "Authentication verification timed out for $endpointId ($endpointName)")
                intentionallyDisconnecting.add(endpointId)
                runCatching { connectionsClient?.rejectConnection(endpointId) }
                runCatching { connectionsClient?.disconnectFromEndpoint(endpointId) }
                endpointNames.remove(endpointId)
                val resumeGuest = !_uiState.value.isHost && _uiState.value.mode == JamMode.GUEST
                _uiState.update {
                    it.copy(
                        step = if (it.isHost) {
                            if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING
                        } else {
                            JamStep.DISCOVERING
                        },
                        pendingAuth = null,
                        connectingEndpointName = null,
                        errorMessage = "Verification with $endpointName timed out. Please try connecting again.",
                    )
                }
                if (resumeGuest) {
                    resumeDiscoveryAfterConnectionAttempt()
                }
            }
        }
    }

    /**
     * Stops discovery without affecting advertising or active connections.
     */
    fun stopDiscovery() {
        discoveryGeneration++
        discoveryRetryJob?.cancel()
        discoveryRetryJob = null
        connectionTimeoutJob?.cancel()
        try {
            connectionsClient?.stopDiscovery()
            Log.i(TAG, "Discovery stopped")
            _uiState.update { current ->
                val nextStep = when {
                    current.step == JamStep.JOINED -> JamStep.JOINED
                    current.connectedPeers.isNotEmpty() -> JamStep.CONNECTED
                    current.isAdvertising -> JamStep.ADVERTISING
                    else -> JamStep.IDLE
                }
                val nextMode = when {
                    current.isAdvertising -> JamMode.HOST
                    current.connectedPeers.isNotEmpty() -> current.mode
                    else -> JamMode.NONE
                }
                current.copy(
                    isDiscovering = false,
                    mode = nextMode,
                    step = nextStep,
                    discoveredHosts = emptyList(),
                    connectingEndpointName = null,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping discovery: ${e.message}")
        }
    }

    // ------------------------------------------------------------ Pairing & Invites --

    /**
     * User accepts pairing after verifying authentication digits.
     */
    fun acceptPairing(endpointId: String) {
        val client = connectionsClient
        if (client == null) {
            _uiState.update {
                it.copy(
                    step = if (it.isHost) JamStep.ADVERTISING else JamStep.DISCOVERING,
                    pendingAuth = null,
                    errorMessage = "Nearby Connections is unavailable.",
                )
            }
            return
        }

        val peerName = _uiState.value.pendingAuth?.endpointName
            ?: endpointNames[endpointId]
            ?: "peer"

        // Mark locally accepted immediately so the verification popup closes and does
        // not re-appear while waiting for the remote device to tap Accept.
        _uiState.update { current ->
            current.copy(
                pendingAuth = current.pendingAuth?.takeIf { it.endpointId == endpointId }
                    ?.copy(acceptedLocally = true),
                infoMessage = "Code verified! Waiting for $peerName to confirm...",
            )
        }

        try {
            Log.i(TAG, "Accepting Nearby connection for $endpointId ($peerName)")
            client.acceptConnection(endpointId, payloadCallback)
                .addOnSuccessListener {
                    Log.i(TAG, "acceptConnection API call succeeded for $endpointId")
                }
                .addOnFailureListener { error ->
                    authTimeoutJob?.cancel()
                    Log.e(TAG, "Failed to accept connection for $endpointId: ${error.message}", error)
                    val resumeGuest = !_uiState.value.isHost && _uiState.value.mode == JamMode.GUEST
                    _uiState.update {
                        it.copy(
                            step = if (it.isHost) JamStep.ADVERTISING else JamStep.DISCOVERING,
                            pendingAuth = null,
                            connectingEndpointName = null,
                            errorMessage = "Pairing acceptance failed: ${error.localizedMessage ?: "Unknown error"}",
                        )
                    }
                    if (resumeGuest) resumeDiscoveryAfterConnectionAttempt()
                }
        } catch (e: Throwable) {
            authTimeoutJob?.cancel()
            Log.e(TAG, "Error accepting connection for $endpointId: ${e.message}", e)
            val resumeGuest = !_uiState.value.isHost && _uiState.value.mode == JamMode.GUEST
            _uiState.update {
                it.copy(
                    step = if (it.isHost) JamStep.ADVERTISING else JamStep.DISCOVERING,
                    pendingAuth = null,
                    connectingEndpointName = null,
                    errorMessage = "Pairing acceptance failed: ${e.localizedMessage ?: "Unknown error"}",
                )
            }
            if (resumeGuest) resumeDiscoveryAfterConnectionAttempt()
        }
    }

    /**
     * User rejects pairing.
     */
    fun rejectPairing(endpointId: String) {
        authTimeoutJob?.cancel()
        connectionTimeoutJob?.cancel()
        intentionallyDisconnecting.add(endpointId)
        Log.i(TAG, "Rejecting Nearby connection for $endpointId")
        try {
            connectionsClient?.rejectConnection(endpointId)
        } catch (e: Throwable) {
            Log.w(TAG, "Error rejecting connection for $endpointId: ${e.message}")
        }
        val resumeGuest = !_uiState.value.isHost && _uiState.value.mode == JamMode.GUEST
        _uiState.update {
            it.copy(
                step = if (it.isHost) {
                    if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING
                } else {
                    JamStep.DISCOVERING
                },
                pendingAuth = null,
                connectingEndpointName = null,
                infoMessage = "Pairing was declined.",
            )
        }
        if (resumeGuest) {
            resumeDiscoveryAfterConnectionAttempt()
        }
    }

    /**
     * Host sends a room invitation payload to a connected peer.
     */
    fun sendInvite(
        endpointId: String,
        roomCode: String,
        serverUrl: String,
        hostDisplayName: String,
        hostAvatarUrl: String?,
    ) {
        val now = System.currentTimeMillis()
        val invite = NearbyJamProtocol.RoomInvitePayload(
            roomCode = roomCode,
            serverBaseUrl = serverUrl,
            hostDisplayName = hostDisplayName,
            hostAvatarUrl = hostAvatarUrl,
            expiresAtMs = now + NearbyJamProtocol.DEFAULT_INVITE_TTL_MS,
        )

        val message = NearbyJamProtocol.NearbyMessage(
            type = NearbyJamProtocol.NearbyMessageType.ROOM_INVITE,
            senderName = hostDisplayName,
            roomInvite = invite,
        )

        Log.i(TAG, "Sending ROOM_INVITE(roomCode=$roomCode, inviteId=${invite.inviteId}) to $endpointId")
        sendMessage(endpointId, message)
        _uiState.update {
            it.copy(
                step = JamStep.INVITING,
                infoMessage = "Sent invitation for room $roomCode",
            )
        }
    }

    /**
     * Guest confirms acceptance of a received room invitation.
     */
    fun acceptInvite(invite: NearbyJamProtocol.RoomInvitePayload, endpointId: String) {
        Log.i(TAG, "Accepting ROOM_INVITE(roomCode=${invite.roomCode}, inviteId=${invite.inviteId}) from $endpointId")
        val message = NearbyJamProtocol.NearbyMessage(
            type = NearbyJamProtocol.NearbyMessageType.INVITE_ACCEPT,
            senderName = _uiState.value.localDisplayName,
            roomInvite = invite,
        )
        if (endpointId.isNotBlank()) {
            sendMessage(endpointId, message)
        }
        _uiState.update {
            it.copy(
                step = JamStep.JOINING,
                pendingInvite = null,
                pendingInviteEndpointId = null,
                errorMessage = null,
                infoMessage = "Joining Listen Together room ${invite.roomCode}...",
            )
        }
    }

    /**
     * Guest declines an invitation.
     */
    fun rejectInvite(invite: NearbyJamProtocol.RoomInvitePayload, endpointId: String) {
        Log.i(TAG, "Declining ROOM_INVITE(roomCode=${invite.roomCode}, inviteId=${invite.inviteId}) from $endpointId")
        val message = NearbyJamProtocol.NearbyMessage(
            type = NearbyJamProtocol.NearbyMessageType.INVITE_REJECT,
            senderName = _uiState.value.localDisplayName,
            roomInvite = invite,
        )
        if (endpointId.isNotBlank()) {
            sendMessage(endpointId, message)
        }
        _uiState.update {
            it.copy(
                step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.DISCOVERING,
                pendingInvite = null,
                pendingInviteEndpointId = null,
                infoMessage = "Invitation declined.",
            )
        }
    }

    /**
     * Mark that Listen Together successfully joined the party.
     */
    fun notifyJoined(roomCode: String) {
        Log.i(TAG, "Successfully joined Listen Together room $roomCode via Nearby Jam")
        _uiState.update {
            it.copy(
                step = JamStep.JOINED,
                joinedRoomCode = roomCode,
                errorMessage = null,
                infoMessage = "Successfully joined Nearby Jam!",
            )
        }
        // Discovery is no longer needed once joined
        stopDiscovery()
    }

    /**
     * Recovers UI state when joining the Listen Together room fails after accepting an invite.
     */
    fun notifyJoinFailed(errorMessage: String) {
        Log.w(TAG, "Failed to join Listen Together room after invite accept: $errorMessage")
        _uiState.update { current ->
            current.copy(
                step = when {
                    current.connectedPeers.isNotEmpty() -> JamStep.CONNECTED
                    current.isHost -> JamStep.ADVERTISING
                    else -> JamStep.DISCONNECTED
                },
                errorMessage = errorMessage,
            )
        }
    }

    fun setCreatingRoom(creating: Boolean) {
        _uiState.update {
            it.copy(
                isCreatingRoom = creating,
                errorMessage = if (creating) null else it.errorMessage,
                infoMessage = if (creating) "Creating Listen Together room..." else it.infoMessage,
            )
        }
    }

    private fun sendMessage(endpointId: String, message: NearbyJamProtocol.NearbyMessage) {
        val client = connectionsClient ?: return
        try {
            val bytes = NearbyJamProtocol.serialize(message)
            val payload = Payload.fromBytes(bytes)
            client.sendPayload(endpointId, payload)
                .addOnSuccessListener {
                    Log.d(TAG, "Sent ${message.type} to $endpointId (${bytes.size} bytes)")
                }
                .addOnFailureListener { error ->
                    Log.w(TAG, "Failed to send ${message.type} to $endpointId: ${error.message}")
                }
        } catch (e: Exception) {
            Log.e(TAG, "Error serializing or sending message: ${e.message}", e)
        }
    }

    private fun handleIncomingBytes(endpointId: String, bytes: ByteArray) {
        val result = NearbyJamProtocol.deserialize(bytes)
        if (result.isFailure) {
            Log.w(TAG, "Rejected malformed payload from $endpointId: ${result.exceptionOrNull()?.message}")
            return
        }

        val message = result.getOrThrow()
        Log.i(TAG, "Received message ${message.type} from $endpointId (${message.senderName})")

        when (message.type) {
            NearbyJamProtocol.NearbyMessageType.HELLO -> {
                // Keep-alive or initial greeting
            }

            NearbyJamProtocol.NearbyMessageType.ROOM_INVITE -> {
                val invite = message.roomInvite
                if (invite == null) {
                    Log.w(TAG, "ROOM_INVITE message missing invite payload")
                    return
                }

                val validation = NearbyJamProtocol.validateInvite(invite)
                if (validation.isFailure) {
                    Log.w(TAG, "Received invalid room invite: ${validation.exceptionOrNull()?.message}")
                    val expiredMsg = NearbyJamProtocol.NearbyMessage(
                        type = NearbyJamProtocol.NearbyMessageType.INVITE_EXPIRED,
                        senderName = _uiState.value.localDisplayName,
                        reason = validation.exceptionOrNull()?.message,
                    )
                    sendMessage(endpointId, expiredMsg)
                    return
                }

                _uiState.update {
                    it.copy(
                        step = JamStep.INVITING,
                        pendingInvite = invite,
                        pendingInviteEndpointId = endpointId,
                        errorMessage = null,
                        infoMessage = "Received invitation to join ${invite.hostDisplayName}'s room (${invite.roomCode})",
                    )
                }
            }

            NearbyJamProtocol.NearbyMessageType.INVITE_ACCEPT -> {
                _uiState.update {
                    it.copy(
                        step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING,
                        infoMessage = "${message.senderName} accepted the Jam invitation.",
                    )
                }
            }

            NearbyJamProtocol.NearbyMessageType.INVITE_REJECT -> {
                _uiState.update {
                    it.copy(
                        step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING,
                        infoMessage = "${message.senderName} declined the Jam invitation.",
                    )
                }
            }

            NearbyJamProtocol.NearbyMessageType.INVITE_EXPIRED -> {
                _uiState.update {
                    it.copy(
                        step = if (it.connectedPeers.isNotEmpty()) JamStep.CONNECTED else JamStep.ADVERTISING,
                        errorMessage = "The invitation has expired.",
                    )
                }
            }

            NearbyJamProtocol.NearbyMessageType.DISCONNECT -> {
                intentionallyDisconnecting.add(endpointId)
                try {
                    connectionsClient?.disconnectFromEndpoint(endpointId)
                } catch (e: Throwable) {
                    Log.w(TAG, "Error disconnecting from endpoint $endpointId: ${e.message}")
                }
            }
        }
    }

    // ------------------------------------------------------------ Lifecycle & Cleanup --

    /**
     * Completely resets the Nearby Jam session, stopping advertising, discovery,
     * and disconnecting all local endpoints without terminating the active
     * Listen Together online room.
     */
    fun stopSession() {
        discoveryGeneration++
        advertisingGeneration++
        discoveryRetryJob?.cancel()
        discoveryRetryJob = null
        advertisingRetryJob?.cancel()
        advertisingRetryJob = null
        connectionTimeoutJob?.cancel()
        connectionTimeoutJob = null
        authTimeoutJob?.cancel()
        authTimeoutJob = null
        activeConnectingEndpointId = null
        intentionallyDisconnecting.clear()

        try {
            connectionsClient?.stopAdvertising()
            connectionsClient?.stopDiscovery()
            connectionsClient?.stopAllEndpoints()
            NearbyJamProtocol.resetReplayCache()
            Log.i(TAG, "Nearby Jam session stopped")
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping Nearby session: ${e.message}")
        } finally {
            endpointNames.clear()
            hostRoomCode = null
            hostServerUrl = null
            hostAvatarUrl = null
            _uiState.update {
                NearbyJamUiState(
                    localDisplayName = it.localDisplayName,
                    hasRequiredPermissions = it.hasRequiredPermissions,
                    missingPermissions = it.missingPermissions,
                    isBluetoothEnabled = it.isBluetoothEnabled,
                    isWifiEnabled = it.isWifiEnabled,
                    isLocationEnabled = it.isLocationEnabled,
                    isGooglePlayServicesAvailable = it.isGooglePlayServicesAvailable,
                )
            }
        }
    }

    fun setError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /**
     * Clears a pending invite from the UI state (e.g. when it has expired).
     */
    fun clearPendingInvite() {
        _uiState.update { it.copy(pendingInvite = null, pendingInviteEndpointId = null) }
    }

    /**
     * Clears a pending auth pairing from the UI state.
     */
    fun clearPendingAuth() {
        _uiState.update { it.copy(pendingAuth = null) }
    }

    fun setHardwareAndPermissionState(
        hasPermissions: Boolean,
        isBluetoothOn: Boolean,
        isGmsAvailable: Boolean = true,
        isWifiOn: Boolean = true,
        isLocationOn: Boolean = true,
        missingPermissions: List<String> = emptyList(),
    ) {
        _uiState.update {
            it.copy(
                hasRequiredPermissions = hasPermissions,
                isBluetoothEnabled = isBluetoothOn,
                isGooglePlayServicesAvailable = isGmsAvailable,
                isWifiEnabled = isWifiOn,
                isLocationEnabled = isLocationOn,
                missingPermissions = missingPermissions,
            )
        }
    }

    fun setPermissionsState(hasPermissions: Boolean, isBluetoothOn: Boolean) {
        setHardwareAndPermissionState(hasPermissions, isBluetoothOn, isGmsAvailable = true)
    }

    // ------------------------------------------------------------ Diagnostics Helpers --

    private fun isTransientNearbyError(statusCode: Int?): Boolean = when (statusCode) {
        ConnectionsStatusCodes.STATUS_RADIO_ERROR,
        ConnectionsStatusCodes.STATUS_OUT_OF_ORDER_API_CALL,
        ConnectionsStatusCodes.STATUS_ALREADY_HAVE_ACTIVE_STRATEGY,
        ConnectionsStatusCodes.API_CONNECTION_FAILED_ALREADY_IN_USE,
        ConnectionsStatusCodes.STATUS_ERROR,
        CommonStatusCodes.INTERNAL_ERROR,
        CommonStatusCodes.TIMEOUT -> true
        else -> false
    }

    @Suppress("DEPRECATION")
    private fun humanReadableNearbyError(
        statusCode: Int?,
        error: Throwable,
        isAdvertising: Boolean,
    ): String {
        val action = if (isAdvertising) "start nearby broadcast" else "scan for nearby devices"
        return when (statusCode) {
            ConnectionsStatusCodes.MISSING_SETTING_LOCATION_MUST_BE_ON ->
                "Location services must be enabled in device settings to $action."
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_FINE_LOCATION,
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_COARSE_LOCATION ->
                "Precise Location permission is required on this Android version to $action."
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_SCAN,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADVERTISE,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_CONNECT,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH,
            ConnectionsStatusCodes.MISSING_PERMISSION_BLUETOOTH_ADMIN ->
                "Bluetooth Nearby Devices permission is required to $action."
            ConnectionsStatusCodes.MISSING_PERMISSION_NEARBY_WIFI_DEVICES,
            ConnectionsStatusCodes.MISSING_PERMISSION_ACCESS_WIFI_STATE,
            ConnectionsStatusCodes.MISSING_PERMISSION_CHANGE_WIFI_STATE ->
                "Nearby Wi-Fi Devices permission is required to $action."
            ConnectionsStatusCodes.STATUS_RADIO_ERROR ->
                "Bluetooth or Wi-Fi radio error. Toggle Bluetooth and Wi-Fi off and on, then retry."
            ConnectionsStatusCodes.API_CONNECTION_FAILED_ALREADY_IN_USE ->
                "Nearby Connections is currently busy with another session. Wait a moment and retry."
            CommonStatusCodes.API_NOT_CONNECTED,
            CommonStatusCodes.DEVELOPER_ERROR ->
                "Google Play services Nearby Connections could not initialize. Ensure Google Play services is up to date."
            else -> {
                val label = statusCode?.let { ConnectionsStatusCodes.getStatusCodeString(it) }
                val detail = error.localizedMessage?.takeIf { it.isNotBlank() } ?: label ?: "Unknown error"
                "Could not $action: $detail"
            }
        }
    }
}
