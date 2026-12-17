package com.mixify.music.nearbyjam

import android.app.Activity
import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.LifecycleOwner
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import java.util.concurrent.Executor
import com.mixify.music.data.listentogether.JamInviteLink
import com.mixify.music.data.listentogether.ListenTogether
import com.mixify.music.data.listentogether.PartyMember
import com.mixify.music.data.nearbyjam.GlobalJamInvite
import com.mixify.music.data.nearbyjam.JamMode
import com.mixify.music.data.nearbyjam.JamStep
import com.mixify.music.data.nearbyjam.NearbyJamManager
import com.mixify.music.data.nearbyjam.NearbyJamProtocol.RoomInvitePayload
import com.mixify.music.data.nearbyjam.NearbyJamService
import com.mixify.music.data.nearbyjam.NearbyJamUiState
import com.mixify.music.data.nearbyjam.NearbyPeer
import com.mixify.music.data.settings.AppSettings
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NearbyJamServiceTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testApplication = Application()
    private lateinit var fakePrefs: InMemorySharedPreferences
    private var previousPrefs: Any? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakePrefs = InMemorySharedPreferences()
        previousPrefs = swapAppSettingsPrefs(fakePrefs)
        AppSettings.nearbyVisibility.value = false
        setListenTogetherState(ListenTogether.State())
        NearbyJamService.resetForTests()
    }

    @After
    fun tearDown() {
        NearbyJamService.resetForTests()
        setListenTogetherState(ListenTogether.State())
        AppSettings.nearbyVisibility.value = false
        restoreAppSettingsPrefs(previousPrefs)
        Dispatchers.resetMain()
    }

    @Test
    fun globalDiscovery_toggleState() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)

        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)

        NearbyJamService.enableGlobalDiscovery()
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)

        NearbyJamService.disableGlobalDiscovery()
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun stopAll_clearsEverything() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        NearbyJamService.enableGlobalDiscovery()

        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)

        NearbyJamService.stopAll()

        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
        assertNull(NearbyJamService.pendingGlobalInvite.value)
    }

    @Test
    fun globalJamInvite_expirationCheck() {
        val now = System.currentTimeMillis()
        val validInvite = RoomInvitePayload(
            inviteId = "invite-valid-1",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 60_000L,
        )
        val globalInvite = GlobalJamInvite(
            invite = validInvite,
            senderEndpointId = "ep-1",
            receivedAtMs = now,
        )
        assertFalse(globalInvite.isExpired)

        val expiredInvite = RoomInvitePayload(
            inviteId = "invite-exp-1",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now - 1000L,
        )
        val expiredGlobalInvite = GlobalJamInvite(
            invite = expiredInvite,
            senderEndpointId = "ep-1",
            receivedAtMs = now,
        )
        assertTrue(expiredGlobalInvite.isExpired)
    }

    @Test
    fun declineGlobalInvite_clearsPending() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)

        val now = System.currentTimeMillis()
        val invite = RoomInvitePayload(
            inviteId = "invite-decline-1",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 60_000L,
        )

        val field = NearbyJamService::class.java.getDeclaredField("_pendingGlobalInvite")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = field.get(NearbyJamService) as MutableStateFlow<GlobalJamInvite?>
        stateFlow.value = GlobalJamInvite(invite, "ep-1", now)

        assertNotNull(NearbyJamService.pendingGlobalInvite.value)

        NearbyJamService.declineGlobalInvite()

        assertNull(NearbyJamService.pendingGlobalInvite.value)
    }

    @Test
    fun dismissGlobalInvite_clearsPendingWithoutSendingMessage() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)

        val now = System.currentTimeMillis()
        val invite = RoomInvitePayload(
            inviteId = "invite-dismiss-1",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 60_000L,
        )

        val field = NearbyJamService::class.java.getDeclaredField("_pendingGlobalInvite")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val stateFlow = field.get(NearbyJamService) as MutableStateFlow<GlobalJamInvite?>
        stateFlow.value = GlobalJamInvite(invite, "ep-1", now)

        NearbyJamService.dismissGlobalInvite()

        assertNull(NearbyJamService.pendingGlobalInvite.value)
    }

    @Test
    fun deduplication_preventsDuplicateInvites() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)

        val now = System.currentTimeMillis()
        val invite = RoomInvitePayload(
            inviteId = "duplicate-check-id",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = now + 60_000L,
        )

        val onInviteMethod = NearbyJamService::class.java.getDeclaredMethod(
            "onInviteReceived",
            RoomInvitePayload::class.java,
            NearbyJamUiState::class.java,
        )
        onInviteMethod.isAccessible = true

        val dummyState = NearbyJamUiState(
            connectedPeers = listOf(NearbyPeer("ep-1", "Alice")),
        )

        // First call should set pendingGlobalInvite
        onInviteMethod.invoke(NearbyJamService, invite, dummyState)
        assertNotNull(NearbyJamService.pendingGlobalInvite.value)
        assertEquals("duplicate-check-id", NearbyJamService.pendingGlobalInvite.value?.invite?.inviteId)

        // Clear the pending invite to simulate user dismiss or action
        NearbyJamService.dismissGlobalInvite()
        assertNull(NearbyJamService.pendingGlobalInvite.value)

        // Second call with same inviteId should be ignored due to deduplication
        onInviteMethod.invoke(NearbyJamService, invite, dummyState)
        assertNull(NearbyJamService.pendingGlobalInvite.value)
    }

    @Test
    fun pendingGlobalAuth_hidesOnceAcceptedLocally() {
        val manager = NearbyJamManager(testApplication)
        NearbyJamService.initWithManagerForTests(testApplication, manager)

        val uiStateField = NearbyJamManager::class.java.getDeclaredField("_uiState")
        uiStateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val uiStateFlow = uiStateField.get(manager) as MutableStateFlow<NearbyJamUiState>

        val auth = com.mixify.music.data.nearbyjam.PendingAuth(
            endpointId = "ep-auth",
            endpointName = "Peer Phone",
            authDigits = "4321",
            isIncoming = true,
        )
        uiStateFlow.value = NearbyJamUiState(
            step = JamStep.AUTHENTICATING,
            pendingAuth = auth,
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertNotNull(NearbyJamService.pendingGlobalAuth.value)
        assertEquals("4321", NearbyJamService.pendingGlobalAuth.value?.authDigits)

        // Marking acceptedLocally = true must suppress the global auth popup
        uiStateFlow.value = uiStateFlow.value.copy(
            pendingAuth = auth.copy(acceptedLocally = true),
        )
        testDispatcher.scheduler.advanceUntilIdle()
        assertNull(NearbyJamService.pendingGlobalAuth.value)
    }

    @Test
    fun notifyJoinFailed_recoversFromJoiningStep() {
        val manager = NearbyJamManager(testApplication)
        val invite = RoomInvitePayload(
            inviteId = "invite-fail-1",
            roomCode = "ABC123",
            serverBaseUrl = "https://listen.mixify.co.in",
            hostDisplayName = "Alice",
            expiresAtMs = System.currentTimeMillis() + 60_000L,
        )
        manager.acceptInvite(invite, "")
        assertEquals(JamStep.JOINING, manager.uiState.value.step)

        manager.notifyJoinFailed("Room expired")
        assertEquals(JamStep.DISCONNECTED, manager.uiState.value.step)
        assertEquals("Room expired", manager.uiState.value.errorMessage)
    }

    // ---- Regression Tests for Unintended Nearby Jam Auto-Start ----

    @Test
    fun creatingOnlineParty_neverStartsNearbyJamOrEnablesVisibility() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        testDispatcher.scheduler.runCurrent()

        assertFalse(AppSettings.nearbyVisibility.value)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)

        // Simulate creating an online Listen Together party as Host
        setListenTogetherState(
            ListenTogether.State(
                code = "PRT123",
                you = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true),
                members = listOf(PartyMember(memberId = "host-1", displayName = "Alice", isHost = true)),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        testDispatcher.scheduler.runCurrent()

        assertFalse(manager.uiState.value.isAdvertising)
        assertFalse(manager.uiState.value.isDiscovering)
        assertEquals(JamMode.NONE, manager.uiState.value.mode)
        assertEquals(JamStep.IDLE, manager.uiState.value.step)
        assertNull(manager.uiState.value.activeRoomCode)
        assertFalse(AppSettings.nearbyVisibility.value)
        assertFalse(fakePrefs.getBoolean("nearby_jam_visibility", false))
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun creatingOnlineParty_evenWithSavedVisibilityTrue_neverAutoBroadcasts() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        AppSettings.setNearbyVisibility(true)
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        testDispatcher.scheduler.runCurrent()

        // Passive discoverability is active, but no Jam broadcast should be started
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
        assertFalse(manager.uiState.value.isAdvertising)

        // Simulate creating an online Listen Together party as Host
        setListenTogetherState(
            ListenTogether.State(
                code = "HOST99",
                you = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true),
                members = listOf(PartyMember(memberId = "host-1", displayName = "Alice", isHost = true)),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        testDispatcher.scheduler.runCurrent()

        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
        assertFalse(manager.uiState.value.isAdvertising)
        assertEquals(JamMode.NONE, manager.uiState.value.mode)
        assertEquals(JamStep.IDLE, manager.uiState.value.step)
        assertNull(manager.uiState.value.activeRoomCode)
    }

    @Test
    fun joiningOnlineParty_neverStartsNearbyJam() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        testDispatcher.scheduler.runCurrent()

        val host = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true)
        val guest = PartyMember(memberId = "guest-1", displayName = "Bob", isHost = false)
        setListenTogetherState(
            ListenTogether.State(
                code = "JOIN22",
                you = guest,
                members = listOf(host, guest),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        testDispatcher.scheduler.runCurrent()

        assertFalse(manager.uiState.value.isAdvertising)
        assertFalse(manager.uiState.value.isDiscovering)
        assertEquals(JamMode.NONE, manager.uiState.value.mode)
        assertEquals(JamStep.IDLE, manager.uiState.value.step)
        assertNull(manager.uiState.value.activeRoomCode)
        assertFalse(AppSettings.nearbyVisibility.value)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun sharingOnlinePartyLink_neverEnablesNearbyJamOrVisibility() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        testDispatcher.scheduler.runCurrent()

        setListenTogetherState(
            ListenTogether.State(
                code = "SHARE1",
                you = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true),
                members = listOf(PartyMember(memberId = "host-1", displayName = "Alice", isHost = true)),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        val inviteUrl = JamInviteLink.url("SHARE1", ListenTogether.defaultServer)
        testDispatcher.scheduler.runCurrent()

        assertTrue(inviteUrl.contains("SHARE1"))
        assertFalse(manager.uiState.value.isAdvertising)
        assertEquals(JamMode.NONE, manager.uiState.value.mode)
        assertEquals(JamStep.IDLE, manager.uiState.value.step)
        assertFalse(AppSettings.nearbyVisibility.value)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun onlinePartyStateChange_neverStopsIndependentlyStartedNearbyJam() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        testDispatcher.scheduler.runCurrent()

        // User explicitly starts Nearby Jam Host
        manager.startAdvertising("Host Phone", "JAM123", "https://listen.mixify.co.in")
        NearbyJamService.enableGlobalDiscovery()
        assertTrue(manager.uiState.value.isAdvertising)
        assertEquals(JamMode.HOST, manager.uiState.value.mode)
        assertEquals("JAM123", manager.uiState.value.activeRoomCode)

        // Online party starts, changes, and later ends
        setListenTogetherState(
            ListenTogether.State(
                code = "JAM123",
                you = PartyMember(memberId = "host-1", displayName = "Host", isHost = true),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        testDispatcher.scheduler.runCurrent()

        setListenTogetherState(ListenTogether.State())
        testDispatcher.scheduler.runCurrent()

        // Independently started Nearby Jam must remain active
        assertTrue(manager.uiState.value.isAdvertising)
        assertEquals(JamMode.HOST, manager.uiState.value.mode)
        assertEquals(JamStep.ADVERTISING, manager.uiState.value.step)
        assertEquals("JAM123", manager.uiState.value.activeRoomCode)
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun returningFromBackground_neverAutoBroadcastsOnlineParty_andPreservesExplicitSession() {
        val manager = NearbyJamManager(testApplication, fakeConnectionsClient())
        AppSettings.setNearbyVisibility(true)
        NearbyJamService.initWithManagerForTests(testApplication, manager)
        setListenTogetherState(
            ListenTogether.State(
                code = "BGRM11",
                you = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true),
                connection = ListenTogether.Connection.LIVE,
            ),
        )
        testDispatcher.scheduler.runCurrent()

        val owner = dummyLifecycleOwner()
        NearbyJamService.onStop(owner)
        assertFalse(NearbyJamService.isAppForeground.value)

        NearbyJamService.onStart(owner)
        testDispatcher.scheduler.runCurrent()
        assertTrue(NearbyJamService.isAppForeground.value)

        // Active online party + saved visibility ON must still NOT auto-start advertising
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
        assertFalse(manager.uiState.value.isAdvertising)
        assertEquals(JamStep.IDLE, manager.uiState.value.step)

        // Now explicitly start Nearby Jam, background, and return to foreground
        manager.startAdvertising("Alice", "BGRM11", "https://listen.mixify.co.in")
        NearbyJamService.onStop(owner)
        NearbyJamService.onStart(owner)
        testDispatcher.scheduler.runCurrent()

        assertTrue(manager.uiState.value.isAdvertising)
        assertEquals(JamMode.HOST, manager.uiState.value.mode)
        assertEquals("BGRM11", manager.uiState.value.activeRoomCode)
    }

    @Test
    fun restartingApp_withSavedVisibilityPreferences_restoresPassiveDiscoveryWithoutAdvertising() {
        // Default preference on a fresh install is false
        assertFalse(fakePrefs.getBoolean("nearby_jam_visibility", false))
        assertFalse(AppSettings.nearbyVisibility.value)

        // User explicitly turns on passive visibility in settings and leaves the app
        AppSettings.setNearbyVisibility(true)
        assertTrue(fakePrefs.getBoolean("nearby_jam_visibility", false))

        // Simulate app process restart: reset singletons and reload preference from storage
        NearbyJamService.resetForTests()
        AppSettings.nearbyVisibility.value = fakePrefs.getBoolean("nearby_jam_visibility", false)
        setListenTogetherState(
            ListenTogether.State(
                code = "RESTRT",
                you = PartyMember(memberId = "host-1", displayName = "Alice", isHost = true),
                connection = ListenTogether.Connection.LIVE,
            ),
        )

        val restartedManager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, restartedManager)
        testDispatcher.scheduler.runCurrent()

        // Passive visibility is restored without auto-starting Host Jam broadcasting
        assertTrue(AppSettings.nearbyVisibility.value)
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
        assertFalse(restartedManager.uiState.value.isAdvertising)
        assertEquals(JamMode.NONE, restartedManager.uiState.value.mode)
        assertEquals(JamStep.IDLE, restartedManager.uiState.value.step)
        assertNull(restartedManager.uiState.value.activeRoomCode)

        // Contrast with restarting when saved visibility is false (default)
        AppSettings.setNearbyVisibility(false)
        NearbyJamService.resetForTests()
        AppSettings.nearbyVisibility.value = fakePrefs.getBoolean("nearby_jam_visibility", false)
        val freshManager = NearbyJamManager(testApplication, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(testApplication, freshManager)
        testDispatcher.scheduler.runCurrent()

        assertFalse(AppSettings.nearbyVisibility.value)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
        assertFalse(freshManager.uiState.value.isAdvertising)
        assertEquals(JamStep.IDLE, freshManager.uiState.value.step)
    }

    // ---- Helpers ----

    private fun fakeConnectionsClient(): ConnectionsClient {
        val voidTask: Task<Void?> = object : Task<Void?>() {
            override fun isComplete(): Boolean = true
            override fun isSuccessful(): Boolean = true
            override fun isCanceled(): Boolean = false
            override fun getResult(): Void? = null
            override fun <X : Throwable?> getResult(exceptionType: Class<X>): Void? = null
            override fun getException(): Exception? = null
            override fun addOnSuccessListener(listener: OnSuccessListener<in Void?>): Task<Void?> =
                apply { listener.onSuccess(null) }
            override fun addOnSuccessListener(executor: Executor, listener: OnSuccessListener<in Void?>): Task<Void?> =
                apply { listener.onSuccess(null) }
            override fun addOnSuccessListener(activity: Activity, listener: OnSuccessListener<in Void?>): Task<Void?> =
                apply { listener.onSuccess(null) }
            override fun addOnFailureListener(listener: OnFailureListener): Task<Void?> = this
            override fun addOnFailureListener(executor: Executor, listener: OnFailureListener): Task<Void?> = this
            override fun addOnFailureListener(activity: Activity, listener: OnFailureListener): Task<Void?> = this
        }

        return Proxy.newProxyInstance(
            ConnectionsClient::class.java.classLoader,
            arrayOf(ConnectionsClient::class.java),
        ) { _, method, _ ->
            if (method.returnType == Task::class.java) voidTask else null
        } as ConnectionsClient
    }

    private fun setListenTogetherState(state: ListenTogether.State) {
        val field = ListenTogether::class.java.getDeclaredField("_state")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(ListenTogether) as MutableStateFlow<ListenTogether.State>
        flow.value = state
    }

    private fun swapAppSettingsPrefs(newPrefs: SharedPreferences): Any? {
        val field = AppSettings::class.java.getDeclaredField("prefs")
        field.isAccessible = true
        val old = runCatching { field.get(AppSettings) }.getOrNull()
        field.set(AppSettings, newPrefs)
        return old
    }

    private fun restoreAppSettingsPrefs(oldPrefs: Any?) {
        if (oldPrefs != null) {
            val field = AppSettings::class.java.getDeclaredField("prefs")
            field.isAccessible = true
            field.set(AppSettings, oldPrefs)
        }
    }

    private fun dummyLifecycleOwner(): LifecycleOwner {
        return Proxy.newProxyInstance(
            LifecycleOwner::class.java.classLoader,
            arrayOf(LifecycleOwner::class.java),
        ) { _, _, _ -> null } as LifecycleOwner
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = mutableMapOf<String, Any?>()

        override fun getAll(): Map<String, *> = HashMap(data)
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: Set<String>?): Set<String>? =
            data[key] as? Set<String> ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Number)?.toInt() ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Number)?.toLong() ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Number)?.toFloat() ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {}

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) =
                apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removed.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
    }
}

