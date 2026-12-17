package com.mixify.music.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure decision policy for playback error recovery and startup deadlines,
 * plus a lightweight banner signal for non-ExoPlayer terminal states (such as
 * a 30-second startup watchdog timeout).
 */
object PlaybackRecoveryPolicy {
    const val MAX_TRANSIENT_RETRIES = 2
    const val STARTUP_DEADLINE_MS = 30_000L
    const val STARTUP_TIMEOUT_MESSAGE = "Playback timed out. Check your internet and try again."

    sealed interface RecoveryDecision {
        data class Retry(val delayMs: Long) : RecoveryDecision
        data object HoldOffline : RecoveryDecision
        data class GiveUp(val permanent: Boolean, val skipIfPossible: Boolean) : RecoveryDecision
    }

    fun decideRecovery(
        attempts: Int,
        isPermanent: Boolean,
        isOffline: Boolean,
        isNetworkFault: Boolean,
        neverStarted: Boolean,
        startupElapsedMs: Long,
        defaultDelayMs: Long = 350L,
    ): RecoveryDecision {
        if (isPermanent) {
            return RecoveryDecision.GiveUp(permanent = true, skipIfPossible = true)
        }
        if (isOffline && (isNetworkFault || neverStarted)) {
            return RecoveryDecision.HoldOffline
        }
        if (neverStarted && startupElapsedMs >= STARTUP_DEADLINE_MS) {
            return RecoveryDecision.GiveUp(permanent = false, skipIfPossible = false)
        }
        if (attempts > MAX_TRANSIENT_RETRIES) {
            return RecoveryDecision.GiveUp(permanent = false, skipIfPossible = neverStarted)
        }
        val delayMs = if (isNetworkFault) {
            (attempts * 1000L).coerceIn(1000L, 2000L)
        } else {
            defaultDelayMs
        }
        return RecoveryDecision.Retry(delayMs = delayMs)
    }

    fun shouldAutoResumeOnNetwork(
        isOffline: Boolean,
        playWhenReady: Boolean,
        isIdleOrErrored: Boolean,
        lastFailurePermanent: Boolean,
        lastFailureWasNetwork: Boolean,
    ): Boolean = !isOffline &&
        playWhenReady &&
        isIdleOrErrored &&
        !lastFailurePermanent &&
        lastFailureWasNetwork
}

object PlaybackErrorBanner {
    private val _overrideError = MutableStateFlow<Pair<String?, String>?>(null)
    val overrideError: StateFlow<Pair<String?, String>?> = _overrideError.asStateFlow()

    fun set(mediaId: String?, message: String) {
        _overrideError.value = mediaId to message
    }

    fun clear(mediaId: String? = null) {
        val current = _overrideError.value ?: return
        if (mediaId == null || current.first == null || current.first == mediaId) {
            _overrideError.value = null
        }
    }
}
