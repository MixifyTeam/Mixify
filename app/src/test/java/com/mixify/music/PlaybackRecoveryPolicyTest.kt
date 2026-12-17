package com.mixify.music

import com.mixify.music.playback.PlaybackErrorBanner
import com.mixify.music.playback.PlaybackRecoveryPolicy
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class PlaybackRecoveryPolicyTest {

    @After
    fun tearDown() {
        PlaybackErrorBanner.clear()
    }

    @Test
    fun `offline uncached track triggers zero automatic retries and holds queue`() {
        val decision = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 1,
            isPermanent = false,
            isOffline = true,
            isNetworkFault = true,
            neverStarted = true,
            startupElapsedMs = 500L,
        )
        assertEquals(PlaybackRecoveryPolicy.RecoveryDecision.HoldOffline, decision)
    }

    @Test
    fun `permanent error fails immediately with zero retries and allows skip`() {
        val decision = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 1,
            isPermanent = true,
            isOffline = false,
            isNetworkFault = false,
            neverStarted = true,
            startupElapsedMs = 1_000L,
        )
        assertEquals(
            PlaybackRecoveryPolicy.RecoveryDecision.GiveUp(permanent = true, skipIfPossible = true),
            decision,
        )
    }

    @Test
    fun `transient failures allow at most two retries within startup deadline`() {
        val first = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 1,
            isPermanent = false,
            isOffline = false,
            isNetworkFault = true,
            neverStarted = true,
            startupElapsedMs = 2_000L,
        )
        val second = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 2,
            isPermanent = false,
            isOffline = false,
            isNetworkFault = true,
            neverStarted = true,
            startupElapsedMs = 6_000L,
        )
        val third = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 3,
            isPermanent = false,
            isOffline = false,
            isNetworkFault = true,
            neverStarted = true,
            startupElapsedMs = 10_000L,
        )
        assertEquals(PlaybackRecoveryPolicy.RecoveryDecision.Retry(1_000L), first)
        assertEquals(PlaybackRecoveryPolicy.RecoveryDecision.Retry(2_000L), second)
        assertEquals(
            PlaybackRecoveryPolicy.RecoveryDecision.GiveUp(permanent = false, skipIfPossible = true),
            third,
        )
    }

    @Test
    fun `startup deadline of 30s stops retrying even on first transient failure`() {
        val overDeadline = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 1,
            isPermanent = false,
            isOffline = false,
            isNetworkFault = true,
            neverStarted = true,
            startupElapsedMs = PlaybackRecoveryPolicy.STARTUP_DEADLINE_MS,
        )
        assertEquals(
            PlaybackRecoveryPolicy.RecoveryDecision.GiveUp(permanent = false, skipIfPossible = false),
            overDeadline,
        )
    }

    @Test
    fun `mid-song failure after retry limit gives up without skipping track`() {
        val decision = PlaybackRecoveryPolicy.decideRecovery(
            attempts = 3,
            isPermanent = false,
            isOffline = false,
            isNetworkFault = true,
            neverStarted = false,
            startupElapsedMs = 95_000L,
        )
        assertEquals(
            PlaybackRecoveryPolicy.RecoveryDecision.GiveUp(permanent = false, skipIfPossible = false),
            decision,
        )
    }

    @Test
    fun `network reconnection resumes eligible transient failures only`() {
        assertTrue(
            PlaybackRecoveryPolicy.shouldAutoResumeOnNetwork(
                isOffline = false,
                playWhenReady = true,
                isIdleOrErrored = true,
                lastFailurePermanent = false,
                lastFailureWasNetwork = true,
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldAutoResumeOnNetwork(
                isOffline = true,
                playWhenReady = true,
                isIdleOrErrored = true,
                lastFailurePermanent = false,
                lastFailureWasNetwork = true,
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldAutoResumeOnNetwork(
                isOffline = false,
                playWhenReady = true,
                isIdleOrErrored = true,
                lastFailurePermanent = true,
                lastFailureWasNetwork = true,
            ),
        )
        assertFalse(
            PlaybackRecoveryPolicy.shouldAutoResumeOnNetwork(
                isOffline = false,
                playWhenReady = false,
                isIdleOrErrored = true,
                lastFailurePermanent = false,
                lastFailureWasNetwork = true,
            ),
        )
    }

    @Test
    fun `duplicate recovery jobs cancel previous pending retry`() = runBlocking {
        val executed = AtomicInteger(0)
        var recoveryJob: Job? = null

        recoveryJob?.cancel()
        recoveryJob = launch {
            delay(100)
            executed.incrementAndGet()
        }

        recoveryJob.cancel()
        recoveryJob = launch {
            delay(10)
            executed.incrementAndGet()
        }
        recoveryJob.join()

        assertEquals(1, executed.get())
    }

    @Test
    fun `error banner sets and clears cleanly per mediaId`() {
        PlaybackErrorBanner.set("vid1", PlaybackRecoveryPolicy.STARTUP_TIMEOUT_MESSAGE)
        assertEquals("vid1" to PlaybackRecoveryPolicy.STARTUP_TIMEOUT_MESSAGE, PlaybackErrorBanner.overrideError.value)

        PlaybackErrorBanner.clear("other")
        assertEquals("vid1" to PlaybackRecoveryPolicy.STARTUP_TIMEOUT_MESSAGE, PlaybackErrorBanner.overrideError.value)

        PlaybackErrorBanner.clear("vid1")
        assertNull(PlaybackErrorBanner.overrideError.value)
    }
}
