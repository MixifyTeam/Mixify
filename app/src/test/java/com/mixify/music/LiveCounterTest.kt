package com.mixify.music

import com.mixify.music.data.settings.AppSettings
import com.mixify.music.playback.LiveCounter
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCounterTest {

    private lateinit var testScope: TestScope
    private val requests = mutableListOf<Request>()
    
    private val mockClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("".toResponseBody(null))
                .build()
        }
        .build()

    @Before
    fun setup() {
        testScope = TestScope(UnconfinedTestDispatcher())
        requests.clear()
        AppSettings.shareLiveListeningStatus.value = true
    }

    @Test
    fun `starts heartbeat immediately when playing`() = testScope.runTest {
        val counter = LiveCounter(backgroundScope, mockClient, UnconfinedTestDispatcher(testScheduler), "http://localhost", false)
        counter.onIsPlayingChanged(true)
        
        // Wait for first execution
        advanceTimeBy(100)
        assertTrue("Expected a heartbeat", requests.any { it.url.toString().endsWith("/api/listening/heartbeat") })
        
        counter.onServiceDestroyed()
    }

    @Test
    fun `sends repeated heartbeats every 60 seconds`() = testScope.runTest {
        val counter = LiveCounter(backgroundScope, mockClient, UnconfinedTestDispatcher(testScheduler), "http://localhost", false)
        counter.onIsPlayingChanged(true)
        
        advanceTimeBy(125_000)
        
        val heartbeats = requests.filter { it.url.toString().endsWith("/api/listening/heartbeat") }
        println("Heartbeats size: ${heartbeats.size}")
        assertTrue("Expected at least 3 heartbeats but got ${heartbeats.size}", heartbeats.size >= 3) // t=0, t=60, t=120
        
        counter.onServiceDestroyed()
    }

    @Test
    fun `sends stop event on pause`() = testScope.runTest {
        val counter = LiveCounter(backgroundScope, mockClient, UnconfinedTestDispatcher(testScheduler), "http://localhost", false)
        counter.onIsPlayingChanged(true)
        advanceTimeBy(100)
        requests.clear()
        
        counter.onIsPlayingChanged(false)
        advanceTimeBy(100)
        
        assertTrue("Expected a stop event", requests.any { it.url.toString().endsWith("/api/listening/stop") })
    }

    @Test
    fun `sends stop event on service destroyed`() = testScope.runTest {
        val counter = LiveCounter(backgroundScope, mockClient, UnconfinedTestDispatcher(testScheduler), "http://localhost", false)
        counter.onIsPlayingChanged(true)
        advanceTimeBy(100)
        requests.clear()
        
        counter.onServiceDestroyed()
        advanceTimeBy(100)
        
        assertTrue("Expected a stop event", requests.any { it.url.toString().endsWith("/api/listening/stop") })
    }
    
    @Test
    fun `respects share setting toggle`() = testScope.runTest {
        AppSettings.shareLiveListeningStatus.value = false
        val counter = LiveCounter(backgroundScope, mockClient, UnconfinedTestDispatcher(testScheduler), "http://localhost", false)
        
        counter.onIsPlayingChanged(true)
        advanceTimeBy(100_000)
        
        // No heartbeats should be sent if disabled
        assertTrue(requests.none { it.url.toString().endsWith("/api/listening/heartbeat") })
        
        AppSettings.shareLiveListeningStatus.value = true
        advanceTimeBy(100)
        // Now it should send a heartbeat since it was playing
        assertTrue(requests.any { it.url.toString().endsWith("/api/listening/heartbeat") })
        
        counter.onServiceDestroyed()
    }

    private fun testCounter(scope: TestScope) = LiveCounter(
        scope.backgroundScope, mockClient, UnconfinedTestDispatcher(scope.testScheduler),
        "http://localhost", false,
        listenerForDay = { "09056074-b488-46b1-8bd9-f2d3dccffd3c" },
        elapsedMs = { scope.testScheduler.currentTime },
        wallMs = { 1_800_000_000_000L + scope.testScheduler.currentTime },
    )

    private fun plays() = requests.filter { it.url.encodedPath == "/api/listening/play" }

    @Test
    fun `pauses do not count and a qualified play is sent only once`() = testScope.runTest {
        val counter = testCounter(this)
        counter.onTrackChanged("private-track", true, true)
        advanceTimeBy(19_000)
        counter.onIsPlayingChanged(false)
        advanceTimeBy(90_000)
        counter.onIsPlayingChanged(true)
        advanceTimeBy(10_999)
        assertTrue(plays().isEmpty())
        advanceTimeBy(2)
        assertEquals(1, plays().size)
        counter.onIsPlayingChanged(false)
        counter.onIsPlayingChanged(true)
        advanceTimeBy(80_000)
        assertEquals(1, plays().size)
        val body = okio.Buffer().also { plays().single().body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("\"listenerId\"") && body.contains("\"playId\""))
        assertTrue(!body.contains("private-track"))
        counter.onServiceDestroyed()
    }

    @Test
    fun `skips reset time, a duplicate callback does not, repeats count again`() = testScope.runTest {
        val counter = testCounter(this)
        counter.onTrackChanged("A", true, true)
        advanceTimeBy(29_000)
        counter.onTrackChanged("B", true, true)
        advanceTimeBy(12_000)
        assertTrue(plays().isEmpty())
        counter.onTrackChanged("B", false, true)
        advanceTimeBy(18_001)
        assertEquals(1, plays().size)
        counter.onTrackChanged("B", true, true)
        advanceTimeBy(30_001)
        assertEquals(2, plays().size)
        counter.onServiceDestroyed()
    }

    @Test
    fun `opting out or destroying the service cancels pending plays`() = testScope.runTest {
        val counter = testCounter(this)
        counter.onTrackChanged("A", true, true)
        advanceTimeBy(15_000)
        AppSettings.shareLiveListeningStatus.value = false
        advanceTimeBy(60_000)
        AppSettings.shareLiveListeningStatus.value = true
        advanceTimeBy(20_000)
        counter.onServiceDestroyed()
        advanceTimeBy(60_000)
        assertTrue(plays().isEmpty())
    }
}
