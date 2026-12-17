package com.mixify.music.data.nearbyjam

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.mixify.music.R
import com.mixify.music.data.DebugLog as Log
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.settings.AppSettings
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * App-scoped singleton that manages Nearby Jam discovery and invitation
 * listening across all screens.
 *
 * Key responsibilities:
 * - Keeps the user discoverable (advertising/discovery) globally when enabled
 * - Listens for incoming Jam invitations even when not on the Nearby Jam screen
 * - Emits [GlobalJamInvite] events that the UI overlay observes
 * - Sends notifications for invitations received while backgrounded
 * - Manages heartbeat and stale-user cleanup
 * - Handles lifecycle (foreground/background) transitions
 *
 * Reuses [NearbyJamManager] for all Nearby Connections operations.
 */
object NearbyJamService : DefaultLifecycleObserver {

    private const val TAG = "NearbyJamService"
    private const val NOTIFICATION_CHANNEL_ID = "nearby_jam_invites"
    private const val NOTIFICATION_ID = 9001
    private const val HEARTBEAT_INTERVAL_MS = 30_000L
    private const val STALE_USER_THRESHOLD_MS = 90_000L
    private const val INVITE_EXPIRY_CHECK_INTERVAL_MS = 10_000L

    private lateinit var app: Application
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val initialized = AtomicBoolean(false)

    // ---- Public state ----

    /**
     * The global [NearbyJamManager] instance. Created once during [init] and
     * reused across the entire app lifecycle.
     */
    lateinit var manager: NearbyJamManager
        private set

    /** Whether global discovery/advertising is currently enabled by the user. */
    private val _globalDiscoveryEnabled = MutableStateFlow(false)
    val globalDiscoveryEnabled: StateFlow<Boolean> = _globalDiscoveryEnabled.asStateFlow()

    /**
     * Incoming invitation that should be displayed as a popup over any screen.
     * The UI clears this after the user acts on it.
     */
    private val _pendingGlobalInvite = MutableStateFlow<GlobalJamInvite?>(null)
    val pendingGlobalInvite: StateFlow<GlobalJamInvite?> = _pendingGlobalInvite.asStateFlow()

    /**
     * Incoming connection pairing authentication that requires PIN verification.
     * Propagated globally so pairing popups appear over any screen.
     */
    private val _pendingGlobalAuth = MutableStateFlow<PendingAuth?>(null)
    val pendingGlobalAuth: StateFlow<PendingAuth?> = _pendingGlobalAuth.asStateFlow()

    /** Whether the app is currently in the foreground. */
    private val _isAppForeground = MutableStateFlow(true)
    val isAppForeground: StateFlow<Boolean> = _isAppForeground.asStateFlow()

    // ---- Internal tracking ----

    private var heartbeatJob: Job? = null
    private var inviteExpiryJob: Job? = null
    private var inviteListenerJob: Job? = null
    private var visibilityJob: Job? = null
    private val handledInviteIds = linkedSetOf<String>()
    private const val MAX_HANDLED_INVITE_IDS = 128

    // ---- Initialization ----

    fun init(application: Application) {
        if (!initialized.compareAndSet(false, true)) return
        app = application
        manager = NearbyJamManager(application)
        createNotificationChannel()
        try {
            ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        } catch (_: Throwable) {
            // ProcessLifecycleOwner might not be available in unit tests
        }
        startInviteListener()
        startVisibilityObserver()
        updateHardwareAndPermissionState()
        Log.i(TAG, "NearbyJamService initialized (sdk=${Build.VERSION.SDK_INT})")
    }

    /** Test-only initialization with a specific [NearbyJamManager]. */
    fun initWithManagerForTests(
        application: Application,
        testManager: NearbyJamManager,
        observeVisibility: Boolean = true,
    ) {
        app = application
        manager = testManager
        initialized.set(true)
        startInviteListener()
        if (observeVisibility) {
            startVisibilityObserver()
        }
    }

    /** Test-only reset of all state. */
    fun resetForTests() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        inviteExpiryJob?.cancel()
        inviteExpiryJob = null
        inviteListenerJob?.cancel()
        inviteListenerJob = null
        visibilityJob?.cancel()
        visibilityJob = null
        _globalDiscoveryEnabled.value = false
        _pendingGlobalInvite.value = null
        _pendingGlobalAuth.value = null
        _isAppForeground.value = true
        synchronized(handledInviteIds) {
            handledInviteIds.clear()
        }
        initialized.set(false)
    }

    private fun startVisibilityObserver() {
        visibilityJob?.cancel()
        visibilityJob = scope.launch {
            AppSettings.nearbyVisibility.collect { visible ->
                if (visible) {
                    // Passive cross-screen discoverability only: never auto-start
                    // Host advertising or bind to Listen Together room state.
                    enableGlobalDiscovery()
                    Log.d(TAG, "Nearby passive visibility enabled (global session persistence active)")
                } else {
                    val state = manager.uiState.value
                    val hasExplicitSession = state.isAdvertising ||
                        state.isDiscovering ||
                        state.connectedPeers.isNotEmpty() ||
                        state.isBusy ||
                        state.step == JamStep.JOINED
                    if (!hasExplicitSession) {
                        disableGlobalDiscovery()
                    }
                    Log.d(TAG, "Nearby passive visibility disabled (explicitSessionActive=$hasExplicitSession)")
                }
            }
        }
    }

    // ---- Lifecycle (ProcessLifecycleOwner) ----

    override fun onStart(owner: LifecycleOwner) {
        _isAppForeground.value = true
        Log.d(TAG, "App entered foreground")
        dismissNotification()
        if (initialized.get()) {
            updateHardwareAndPermissionState()
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        _isAppForeground.value = false
        Log.d(TAG, "App entered background")
    }

    // ---- Global Discovery Control ----

    /**
     * Enables global discovery/advertising. Called when the user starts
     * host or guest mode from the Nearby Jam screen. The session persists
     * across screen transitions.
     */
    fun enableGlobalDiscovery() {
        _globalDiscoveryEnabled.value = true
        startHeartbeat()
        startInviteExpiryChecker()
        Log.i(TAG, "Global discovery enabled")
    }

    /**
     * Disables global discovery and stops all Nearby Connections activity.
     * Called when the user explicitly ends the Jam session.
     */
    fun disableGlobalDiscovery() {
        _globalDiscoveryEnabled.value = false
        stopHeartbeat()
        stopInviteExpiryChecker()
        Log.i(TAG, "Global discovery disabled")
    }

    /**
     * Fully stops the session and resets state. Called when the user
     * ends the Jam, or the app is destroyed.
     */
    fun stopAll() {
        disableGlobalDiscovery()
        manager.stopSession()
        _pendingGlobalInvite.value = null
        _pendingGlobalAuth.value = null
        dismissNotification()
        Log.i(TAG, "All Nearby Jam activity stopped")
    }

    // ---- Invitation Handling ----

    /**
     * Starts collecting invite and pairing events from the manager's uiState.
     * This runs for the entire app lifetime.
     */
    private fun startInviteListener() {
        inviteListenerJob?.cancel()
        inviteListenerJob = scope.launch {
            manager.uiState.collect { state ->
                // Propagate pairing approval globally only while awaiting local user action
                val auth = state.pendingAuth
                _pendingGlobalAuth.value = auth?.takeIf { !it.acceptedLocally }

                val invite = state.pendingInvite
                if (invite != null) {
                    onInviteReceived(invite, state)
                }
            }
        }
    }

    private fun onInviteReceived(
        invite: NearbyJamProtocol.RoomInvitePayload,
        state: NearbyJamUiState,
    ) {
        if (invite.inviteId in handledInviteIds) return
        trackInviteId(invite.inviteId)

        val validation = NearbyJamProtocol.validateInvite(invite)
        if (validation.isFailure) {
            Log.w(TAG, "Received expired/invalid invite: ${validation.exceptionOrNull()?.message}")
            return
        }

        val senderEndpointId = state.pendingInviteEndpointId
            ?: state.connectedPeers.firstOrNull()?.endpointId.orEmpty()

        val globalInvite = GlobalJamInvite(
            invite = invite,
            senderEndpointId = senderEndpointId,
            receivedAtMs = System.currentTimeMillis(),
        )

        if (_isAppForeground.value) {
            _pendingGlobalInvite.value = globalInvite
            Log.i(TAG, "Showing in-app invite popup from ${invite.hostDisplayName} (room=${invite.roomCode})")
        } else {
            showInviteNotification(globalInvite)
            _pendingGlobalInvite.value = globalInvite
            Log.i(TAG, "Showing notification for invite from ${invite.hostDisplayName} (room=${invite.roomCode})")
        }
    }

    private fun trackInviteId(id: String) {
        synchronized(handledInviteIds) {
            handledInviteIds.add(id)
            while (handledInviteIds.size > MAX_HANDLED_INVITE_IDS) {
                handledInviteIds.iterator().let { it.next(); it.remove() }
            }
        }
    }

    /**
     * User accepted the global invite. Joins the ListenTogether room
     * and only navigates to the Jam session after successfully joining.
     */
    fun acceptGlobalInvite(onSuccess: (roomCode: String) -> Unit = {}): GlobalJamInvite? {
        val globalInvite = _pendingGlobalInvite.value ?: return null
        _pendingGlobalInvite.value = null
        dismissNotification()

        val invite = globalInvite.invite
        val endpointId = globalInvite.senderEndpointId
        val nickname = manager.uiState.value.localDisplayName.ifBlank {
            ListenTogether.nickname()
        }

        manager.acceptInvite(invite, endpointId)

        scope.launch {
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
                Log.i(TAG, "Successfully joined room ${invite.roomCode} from global invite")
                onSuccess(invite.roomCode)
            } else {
                val errorMsg = joinResult.exceptionOrNull()?.message ?: "Failed to join room"
                Log.e(TAG, "Failed to join room ${invite.roomCode}: $errorMsg")
                manager.notifyJoinFailed("Failed to join room: $errorMsg")
            }
        }

        return globalInvite
    }

    /**
     * User accepts pairing after verifying authentication digits globally.
     */
    fun acceptGlobalAuth() {
        val auth = _pendingGlobalAuth.value ?: manager.uiState.value.pendingAuth ?: return
        _pendingGlobalAuth.value = null
        Log.i(TAG, "User accepted global auth verification for ${auth.endpointId} (${auth.endpointName})")
        manager.acceptPairing(auth.endpointId)
    }

    /**
     * User rejects pairing authentication globally.
     */
    fun declineGlobalAuth() {
        val auth = _pendingGlobalAuth.value ?: manager.uiState.value.pendingAuth ?: return
        _pendingGlobalAuth.value = null
        Log.i(TAG, "User declined global auth verification for ${auth.endpointId} (${auth.endpointName})")
        manager.rejectPairing(auth.endpointId)
    }

    /**
     * User declined the global invite.
     */
    fun declineGlobalInvite() {
        val globalInvite = _pendingGlobalInvite.value ?: return
        _pendingGlobalInvite.value = null
        dismissNotification()

        manager.rejectInvite(globalInvite.invite, globalInvite.senderEndpointId)
        Log.i(TAG, "Declined global invite from ${globalInvite.invite.hostDisplayName}")
    }

    /**
     * Dismiss the pending invite without sending a protocol message
     * (e.g. invite expired on its own).
     */
    fun dismissGlobalInvite() {
        _pendingGlobalInvite.value = null
        dismissNotification()
    }

    // ---- Heartbeat & Stale Cleanup ----

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                val state = manager.uiState.value
                if (!state.isAdvertising && !state.isDiscovering && state.connectedPeers.isEmpty()) {
                    continue
                }
                cleanupStaleHosts()
            }
        }
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    private fun cleanupStaleHosts() {
        val now = System.currentTimeMillis()
        val state = manager.uiState.value
        val staleHosts = state.discoveredHosts.filter {
            now - it.discoveredAtMs > STALE_USER_THRESHOLD_MS
        }
        if (staleHosts.isNotEmpty()) {
            Log.d(TAG, "Detected ${staleHosts.size} long-lived discovered host(s)")
        }
    }

    private fun startInviteExpiryChecker() {
        inviteExpiryJob?.cancel()
        inviteExpiryJob = scope.launch {
            while (isActive) {
                delay(INVITE_EXPIRY_CHECK_INTERVAL_MS)
                val pending = _pendingGlobalInvite.value ?: continue
                val now = System.currentTimeMillis()
                if (pending.invite.expiresAtMs <= now) {
                    Log.i(TAG, "Pending invite expired, dismissing")
                    _pendingGlobalInvite.value = null
                    dismissNotification()
                    manager.uiState.value.pendingInvite?.let {
                        if (it.inviteId == pending.invite.inviteId) {
                            manager.clearPendingInvite()
                        }
                    }
                }
            }
        }
    }

    private fun stopInviteExpiryChecker() {
        inviteExpiryJob?.cancel()
        inviteExpiryJob = null
    }

    // ---- Notifications ----

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            "Nearby Jam Invitations",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Notifications for incoming Nearby Jam invitations"
            enableVibration(true)
        }
        val nm = app.getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(channel)
    }

    private fun showInviteNotification(globalInvite: GlobalJamInvite) {
        val invite = globalInvite.invite

        val launchIntent = app.packageManager.getLaunchIntentForPackage(app.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingLaunchIntent = PendingIntent.getActivity(
            app, 0, launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(app, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle("Nearby Jam Invitation")
            .setContentText("${invite.hostDisplayName} invited you to listen together")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("${invite.hostDisplayName} invited you to join their Jam session. Tap to open and respond.")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(pendingLaunchIntent)
            .setTimeoutAfter(NearbyJamProtocol.DEFAULT_INVITE_TTL_MS)
            .build()

        try {
            if (hasNotificationPermission()) {
                NotificationManagerCompat.from(app).notify(NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot show notification: ${e.message}")
        }
    }

    private fun dismissNotification() {
        try {
            NotificationManagerCompat.from(app).cancel(NOTIFICATION_ID)
        } catch (_: Exception) {}
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                app, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    // ---- Permission & Hardware Helpers ----

    fun getMissingPermissions(): List<String> {
        return NearbyJamViewModel.requiredPermissions().filter { permission ->
            ContextCompat.checkSelfPermission(app, permission) != PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasAllRequiredPermissions(): Boolean = getMissingPermissions().isEmpty()

    fun isBluetoothEnabled(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val hasBtConnect = ContextCompat.checkSelfPermission(
                    app, Manifest.permission.BLUETOOTH_CONNECT,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasBtConnect) return false
            }
            val bm = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bm?.adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    fun isWifiEnabled(): Boolean {
        return try {
            val wm = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.isWifiEnabled == true
        } catch (_: Throwable) {
            true
        }
    }

    fun isLocationRequired(): Boolean = Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2

    fun isLocationEnabled(): Boolean {
        return try {
            val lm = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
            LocationManagerCompat.isLocationEnabled(lm)
        } catch (_: Throwable) {
            false
        }
    }

    fun isGooglePlayServicesAvailable(): Boolean {
        return try {
            val availability = GoogleApiAvailability.getInstance()
            availability.isGooglePlayServicesAvailable(app) == ConnectionResult.SUCCESS
        } catch (_: Throwable) {
            false
        }
    }

    fun updateHardwareAndPermissionState() {
        val missing = getMissingPermissions()
        val hasPerms = missing.isEmpty()
        val btOn = isBluetoothEnabled()
        val wifiOn = isWifiEnabled()
        val locOn = isLocationEnabled()
        val gmsOk = isGooglePlayServicesAvailable()
        Log.d(
            TAG,
            "Hardware/permission check (sdk=${Build.VERSION.SDK_INT}): " +
                "hasPerms=$hasPerms, missing=$missing, bt=$btOn, wifi=$wifiOn, " +
                "location=$locOn (required=${isLocationRequired()}), gms=$gmsOk",
        )
        manager.setHardwareAndPermissionState(
            hasPermissions = hasPerms,
            isBluetoothOn = btOn,
            isGmsAvailable = gmsOk,
            isWifiOn = wifiOn,
            isLocationOn = locOn,
            missingPermissions = missing,
        )
    }
}

/**
 * Represents an incoming Jam invitation received globally (not just on the
 * Nearby Jam screen).
 */
data class GlobalJamInvite(
    val invite: NearbyJamProtocol.RoomInvitePayload,
    val senderEndpointId: String,
    val receivedAtMs: Long,
) {
    val isExpired: Boolean
        get() = System.currentTimeMillis() > invite.expiresAtMs
}
