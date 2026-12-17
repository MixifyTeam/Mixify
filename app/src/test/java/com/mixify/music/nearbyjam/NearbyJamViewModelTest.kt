package com.mixify.music.nearbyjam

import android.app.Activity
import android.app.Application
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.tasks.OnFailureListener
import com.google.android.gms.tasks.OnSuccessListener
import com.google.android.gms.tasks.Task
import com.mixify.music.data.nearbyjam.JamMode
import com.mixify.music.data.nearbyjam.JamStep
import com.mixify.music.data.nearbyjam.NearbyJamManager
import com.mixify.music.data.nearbyjam.NearbyJamService
import com.mixify.music.data.nearbyjam.NearbyJamViewModel
import com.mixify.music.data.settings.AppSettings
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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
class NearbyJamViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val application = Application()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        AppSettings.nearbyVisibility.value = false
        NearbyJamService.resetForTests()
    }

    @After
    fun tearDown() {
        NearbyJamService.resetForTests()
        AppSettings.nearbyVisibility.value = false
        Dispatchers.resetMain()
    }

    @Test
    fun testConstructorReflection() {
        val constructor = NearbyJamViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(constructor)
    }

    @Test
    fun testRequiredPermissions() {
        val permissions = NearbyJamViewModel.requiredPermissions()
        assertNotNull(permissions)
        assertTrue(permissions.isNotEmpty())
    }

    @Test
    fun onCleared_preservesSessionWhenGlobalDiscoveryEnabled() {
        val manager = NearbyJamManager(application)
        NearbyJamService.initWithManagerForTests(application, manager)
        NearbyJamService.enableGlobalDiscovery()

        // Put manager into an advertising state
        manager.startAdvertising("Test Host", "ABC123", "https://example.com")
        val vm = NearbyJamViewModel(application, manager)

        // Invoke onCleared via reflection
        val onClearedMethod = NearbyJamViewModel::class.java.getDeclaredMethod("onCleared")
        onClearedMethod.isAccessible = true
        onClearedMethod.invoke(vm)

        // Session should NOT be stopped because global discovery is enabled!
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)
        assertEquals(JamMode.HOST, manager.uiState.value.mode)
    }

    @Test
    fun onCleared_stopsSessionWhenGlobalDiscoveryDisabled() {
        val manager = NearbyJamManager(application)
        NearbyJamService.initWithManagerForTests(application, manager)
        NearbyJamService.disableGlobalDiscovery()

        val vm = NearbyJamViewModel(application, manager)

        val onClearedMethod = NearbyJamViewModel::class.java.getDeclaredMethod("onCleared")
        onClearedMethod.isAccessible = true
        onClearedMethod.invoke(vm)

        // Session was stopped and state is idle
        assertEquals(JamStep.IDLE, manager.uiState.value.step)
        assertEquals(JamMode.NONE, manager.uiState.value.mode)
    }

    @Test
    fun clearError_resetsErrorMessage() {
        val manager = NearbyJamManager(application)
        val vm = NearbyJamViewModel(application, manager)

        manager.setError("Test error message")
        assertEquals("Test error message", vm.uiState.value.errorMessage)

        vm.clearError()
        assertNull(vm.uiState.value.errorMessage)
    }

    @Test
    fun onCleared_preservesSessionWhenConnectedPeerExists_evenIfGlobalDiscoveryDisabled() {
        val manager = NearbyJamManager(application)
        NearbyJamService.initWithManagerForTests(application, manager)
        NearbyJamService.disableGlobalDiscovery()

        val uiStateField = NearbyJamManager::class.java.getDeclaredField("_uiState")
        uiStateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val uiStateFlow = uiStateField.get(manager) as kotlinx.coroutines.flow.MutableStateFlow<com.mixify.music.data.nearbyjam.NearbyJamUiState>
        uiStateFlow.value = com.mixify.music.data.nearbyjam.NearbyJamUiState(
            mode = JamMode.GUEST,
            step = JamStep.CONNECTED,
            connectedPeers = listOf(com.mixify.music.data.nearbyjam.NearbyPeer("ep-1", "Host")),
        )

        val vm = NearbyJamViewModel(application, manager)
        val onClearedMethod = NearbyJamViewModel::class.java.getDeclaredMethod("onCleared")
        onClearedMethod.isAccessible = true
        onClearedMethod.invoke(vm)

        assertEquals(JamStep.CONNECTED, manager.uiState.value.step)
        assertEquals(1, manager.uiState.value.connectedPeers.size)
    }

    @Test
    fun setCreatingRoom_updatesCreatingState() {
        val manager = NearbyJamManager(application)
        manager.setCreatingRoom(true)
        assertTrue(manager.uiState.value.isCreatingRoom)
        assertNull(manager.uiState.value.errorMessage)

        manager.setCreatingRoom(false)
        assertEquals(false, manager.uiState.value.isCreatingRoom)
    }

    @Test
    fun manualStartAndStopHost_transitionsAndClearsState() {
        val manager = NearbyJamManager(application, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(application, manager)
        val vm = NearbyJamViewModel(application, manager)

        manager.startAdvertising("Manual Host", "MAN123", "https://listen.mixify.co.in")
        NearbyJamService.enableGlobalDiscovery()

        assertTrue(vm.uiState.value.isAdvertising)
        assertEquals(JamMode.HOST, vm.uiState.value.mode)
        assertEquals(JamStep.ADVERTISING, vm.uiState.value.step)
        assertEquals("MAN123", vm.uiState.value.activeRoomCode)
        assertTrue(NearbyJamService.globalDiscoveryEnabled.value)

        vm.stopHostNearbyVisibility()

        assertFalse(vm.uiState.value.isAdvertising)
        assertEquals(JamMode.NONE, vm.uiState.value.mode)
        assertEquals(JamStep.IDLE, vm.uiState.value.step)
        assertNull(vm.uiState.value.activeRoomCode)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun manualStartAndStopGuestScanning_cleansUpWhenIdle() {
        val manager = NearbyJamManager(application, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(application, manager)
        val vm = NearbyJamViewModel(application, manager)

        manager.startDiscovery("Manual Guest")
        NearbyJamService.enableGlobalDiscovery()

        assertTrue(vm.uiState.value.isDiscovering)
        assertEquals(JamMode.GUEST, vm.uiState.value.mode)
        assertEquals(JamStep.DISCOVERING, vm.uiState.value.step)

        vm.stopGuestScanning()

        assertFalse(vm.uiState.value.isDiscovering)
        assertEquals(JamMode.NONE, vm.uiState.value.mode)
        assertEquals(JamStep.IDLE, vm.uiState.value.step)
        assertFalse(NearbyJamService.globalDiscoveryEnabled.value)
    }

    @Test
    fun stopHostNearbyVisibility_cancelsInFlightHostFlowJob() {
        val manager = NearbyJamManager(application, fakeConnectionsClient())
        NearbyJamService.initWithManagerForTests(application, manager)
        val vm = NearbyJamViewModel(application, manager)

        val gate = CompletableDeferred<Unit>()
        val pendingJob = kotlinx.coroutines.CoroutineScope(testDispatcher).launch {
            manager.setCreatingRoom(true)
            gate.await()
            manager.startAdvertising("Late Host", "LATE99", "https://listen.mixify.co.in")
        }
        val hostJobField = NearbyJamViewModel::class.java.getDeclaredField("hostFlowJob")
        hostJobField.isAccessible = true
        hostJobField.set(vm, pendingJob)

        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.isCreatingRoom)

        vm.stopHostNearbyVisibility()
        gate.complete(Unit)
        testDispatcher.scheduler.runCurrent()

        assertTrue(pendingJob.isCancelled)
        assertFalse(vm.uiState.value.isCreatingRoom)
        assertFalse(vm.uiState.value.isAdvertising)
        assertEquals(JamStep.IDLE, vm.uiState.value.step)
    }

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
}
