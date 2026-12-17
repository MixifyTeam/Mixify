package com.mixify.music.data.sources

import com.mixify.music.data.MonotonicClock
import com.mixify.music.data.TrackLog
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class ProviderException(
    val statusCode: Int? = null,
    val retryAfterMs: Long? = null,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Tracks the health of music providers to prevent repeatedly querying unavailable
 * or rate-limited APIs. Implements cooldowns, failure tracking, and latency monitoring.
 */
object ProviderHealthMonitor {
    private const val TAG = "Mixify"

    // Config
    private const val MAX_CONSECUTIVE_FAILURES = 3
    private const val COOLDOWN_DURATION_MS = 60_000L // 1 minute cooldown
    private const val RATE_LIMIT_COOLDOWN_MS = 300_000L // 5 minutes for rate limit (HTTP 429)

    private val providerStates = ConcurrentHashMap<String, ProviderState>()
    private val mutex = Mutex()

    data class ProviderState(
        var consecutiveFailures: Int = 0,
        var lastFailureTime: Long = 0,
        var cooldownUntil: Long = 0,
        var totalLatencyMs: Long = 0,
        var requestCount: Long = 0
    ) {
        val averageLatency: Long get() = if (requestCount > 0) totalLatencyMs / requestCount else 0
        val isInCooldown: Boolean get() = MonotonicClock.nowMs() < cooldownUntil
    }

    suspend fun isProviderAvailable(configId: String): Boolean = mutex.withLock {
        val state = providerStates[configId] ?: return true
        if (state.isInCooldown) {
            TrackLog.w(TAG, "Provider $configId is in cooldown until ${state.cooldownUntil}. Skipping.")
            return false
        }
        return true
    }

    suspend fun recordSuccess(configId: String, latencyMs: Long) = mutex.withLock {
        val state = providerStates.getOrPut(configId) { ProviderState() }
        state.consecutiveFailures = 0
        state.cooldownUntil = 0
        state.totalLatencyMs += latencyMs
        state.requestCount++
    }

    suspend fun recordFailure(configId: String, isRateLimit: Boolean = false, retryAfterMs: Long? = null) = mutex.withLock {
        val state = providerStates.getOrPut(configId) { ProviderState() }
        state.consecutiveFailures++
        state.lastFailureTime = MonotonicClock.nowMs()

        val cooldown = retryAfterMs ?: if (isRateLimit) RATE_LIMIT_COOLDOWN_MS else COOLDOWN_DURATION_MS
        if (isRateLimit || retryAfterMs != null) {
            state.cooldownUntil = state.lastFailureTime + cooldown
            TrackLog.w(TAG, "Provider $configId hit rate limit/cooldown. Applied for ${cooldown}ms.")
        } else if (state.consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
            state.cooldownUntil = state.lastFailureTime + COOLDOWN_DURATION_MS
            TrackLog.w(TAG, "Provider $configId failed ${state.consecutiveFailures} times consecutively. Cooldown applied.")
        }
    }

    internal suspend fun reset() = mutex.withLock {
        providerStates.clear()
    }

    suspend fun <T> runWithHealthCheck(configId: String, block: suspend () -> T): T? {
        if (!isProviderAvailable(configId)) return null
        val startTime = MonotonicClock.nowMs()
        return try {
            val result = block()
            recordSuccess(configId, (MonotonicClock.nowMs() - startTime).coerceAtLeast(0L))
            result
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: ProviderException) {
            val isRateLimit = e.statusCode == 429 || e.message?.contains("429") == true || e.message?.contains("rate limit", ignoreCase = true) == true
            recordFailure(configId, isRateLimit = isRateLimit, retryAfterMs = e.retryAfterMs)
            throw e
        } catch (e: Exception) {
            val isRateLimit = e.message?.contains("429") == true || e.message?.contains("rate limit", ignoreCase = true) == true
            recordFailure(configId, isRateLimit = isRateLimit)
            throw e
        }
    }
}