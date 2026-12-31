package com.mixify.music.playback

import android.content.Context
import com.mixify.music.BuildConfig
import com.mixify.music.data.settings.AppSettings
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** A random install token that survives a process restart but expires at midnight IST. */
internal class DailyListener(context: Context) : (Long) -> String {
    private val prefs = context.getSharedPreferences("listening_day", Context.MODE_PRIVATE)

    @Synchronized
    override fun invoke(day: Long): String {
        if (prefs.getLong("day", -1) == day) prefs.getString("id", null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putLong("day", day).putString("id", id).apply()
        return id
    }
}

/** Only playback time advances the timer. Media IDs never leave the player. */
class LiveCounter(
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val url: String = BuildConfig.LIVE_COUNTER_URL,
    private val isDebug: Boolean = BuildConfig.DEBUG,
    private val listenerForDay: ((Long) -> String)? = null,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallMs: () -> Long = System::currentTimeMillis,
) {
    private val network = Mutex()
    private var heartbeat: Job? = null
    private var threshold: Job? = null
    private var playing = false
    private var enabled = AppSettings.shareLiveListeningStatus.value
    private var sessionId = UUID.randomUUID().toString()
    private var current: String? = null
    private var remaining = 30_000L
    private var started: Long? = null
    private var destroyed = false
    private var counted = false
    private val settings = scope.launch {
        AppSettings.shareLiveListeningStatus.collectLatest { next ->
            if (enabled == next || destroyed) return@collectLatest
            enabled = next
            reconcile()
            if (!next) {
                sessionId = UUID.randomUUID().toString()
                remaining = 30_000L
            }
        }
    }

    fun onIsPlayingChanged(isPlaying: Boolean) {
        playing = isPlaying
        reconcile()
    }

    fun onTrackChanged(id: String?, newPlay: Boolean, isPlaying: Boolean) {
        if (current != id || newPlay) {
            pauseClock()
            current = id
            remaining = 30_000L
            counted = false
        }
        onIsPlayingChanged(isPlaying && id != null)
    }

    fun onServiceDestroyed() {
        destroyed = true
        settings.cancel()
        reconcile()
    }

    private fun reconcile() {
        if (isDebug || url.isBlank()) return
        if (destroyed || !enabled || !playing) {
            pauseClock()
            if (heartbeat != null) {
                heartbeat?.cancel()
                heartbeat = null
                val old = sessionId
                scope.launch(ioDispatcher) { post("stop", old) }
            }
            return
        }
        val session = sessionId
        if (heartbeat == null) {
            heartbeat = scope.launch(ioDispatcher) {
                while (true) {
                    post("heartbeat", session)
                    delay(60_000L)
                }
            }
        }
        if (current != null && !counted && started == null && listenerForDay != null) {
            started = elapsedMs()
            threshold = scope.launch {
                delay(remaining)
                report(session)
            }
        }
    }

    private fun pauseClock() {
        threshold?.cancel()
        threshold = null
        val start = started ?: return
        started = null
        remaining = (remaining - (elapsedMs() - start).coerceAtLeast(0)).coerceAtLeast(0)
        if (remaining == 0L && enabled && !destroyed) report(sessionId)
    }

    private fun report(session: String) {
        if (counted || !AppSettings.shareLiveListeningStatus.value) return
        counted = true
        started = null
        val day = today()
        val play = UUID.randomUUID().toString()
        scope.launch(ioDispatcher) {
            if (!post("play", session, day, play)) {
                delay(2_000L)
                if (day == today()) post("play", session, day, play)
            }
        }
    }

    private fun today() = (wallMs() + 19_800_000L) / 86_400_000L

    private suspend fun post(action: String, session: String, day: Long = today(), play: String? = null): Boolean =
        network.withLock {
            if (action != "stop" && !AppSettings.shareLiveListeningStatus.value) return@withLock true
            val json = buildString {
                append("""{"sessionId":"$session"""")
                if (action != "stop" && listenerForDay != null) {
                    append(""","day":$day,"listenerId":"${listenerForDay(day)}"""")
                }
                if (play != null) append(""","playId":"$play"""")
                append('}')
            }
            val request = Request.Builder().url("$url/api/listening/$action")
                .post(json.toRequestBody("application/json".toMediaType())).build()
            try {
                val call = client.newCall(request)
                call.timeout().timeout(10, TimeUnit.SECONDS)
                call.execute().use { it.isSuccessful || it.code in 400..499 }
            } catch (_: IOException) {
                false
            }
        }
}
