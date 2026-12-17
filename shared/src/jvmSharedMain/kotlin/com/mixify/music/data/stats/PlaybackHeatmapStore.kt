package com.mixify.music.data.stats

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Disk-backed, memory-bounded store for per-track 5-second playback heatmaps.
 *
 * Follows Mixify's existing file-based statistics pattern ([AnalysisStore] /
 * [ListeningStats]): one small JSON file per track with atomic temp-file
 * swaps on [Dispatchers.IO], an LRU in-memory cache capped at [MAX_CACHE_ENTRIES],
 * and automatic pruning past [MAX_STORED_TRACKS].
 */
class PlaybackHeatmapRepository(
    private val directoryOf: () -> File,
    private val globalSource: GlobalHeatmapSource = NoOpGlobalHeatmapSource,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val directory: File by lazy { File(directoryOf(), DIRECTORY_NAME) }
    private val cacheLock = Any()
    private val writeMutex = Mutex()

    private val lruCache = object : LinkedHashMap<String, TrackHeatmapRecord>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TrackHeatmapRecord>): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    /** Dirty records pending flush to disk, kept separately so LRU eviction never drops an unsaved write. */
    private val dirtyRecords = HashMap<String, TrackHeatmapRecord>()
    private var updatesSinceFlush = 0
    private var scheduledFlushJob: Job? = null

    /** Emits trackIds whose local heatmap state changed. */
    private val trackUpdates = MutableSharedFlow<String>(extraBufferCapacity = 32)

    /**
     * Reads [trackId]'s persisted record (from LRU cache or disk), running schema
     * migration if an older schema version is encountered.
     */
    fun getRecord(trackId: String): TrackHeatmapRecord? {
        if (trackId.isBlank()) return null
        synchronized(cacheLock) {
            dirtyRecords[trackId]?.let { return it }
            lruCache[trackId]?.let { return it }
        }
        val file = fileFor(trackId)
        if (!file.isFile) return null
        val loaded = runCatching {
            val decoded = json.decodeFromString(TrackHeatmapRecord.serializer(), file.readText())
            HeatmapProcessor.migrateRecord(decoded)?.takeIf { it.trackId == trackId }
        }.onFailure {
            file.delete()
        }.getOrNull() ?: return null

        synchronized(cacheLock) {
            dirtyRecords[trackId]?.let { return it }
            lruCache[trackId] = loaded
        }
        return loaded
    }

    /**
     * Applies incremental segment playback deltas in memory and schedules an
     * asynchronous atomic write to disk.
     */
    fun recordPlaybackDelta(
        trackId: String,
        durationMs: Long,
        segmentMsDeltas: Map<Int, Long>,
        segmentListenHits: Set<Int>,
        segmentReplayHits: Set<Int>,
        newPlaySession: Boolean,
        replayEvents: Int,
    ) {
        if (trackId.isBlank() || segmentMsDeltas.isEmpty()) return
        val existing = getRecord(trackId) ?: TrackHeatmapRecord(trackId = trackId)
        val now = clockMs()

        var prevPlayedMs = 0L
        var updatedPlayedMs = 0L

        synchronized(cacheLock) {
            val base = dirtyRecords[trackId] ?: lruCache[trackId] ?: existing
            prevPlayedMs = base.totalPlayedMs
            val updatedSegments = HashMap(base.segments)
            var addedMs = 0L

            for ((segIndex, deltaMs) in segmentMsDeltas) {
                if (segIndex < 0 || deltaMs <= 0L) continue
                val prev = updatedSegments[segIndex] ?: SegmentStat()
                val addListen = if (segIndex in segmentListenHits) 1 else 0
                val addReplay = if (segIndex in segmentReplayHits) 1 else 0
                updatedSegments[segIndex] = SegmentStat(
                    listenCount = prev.listenCount + addListen,
                    replayCount = prev.replayCount + addReplay,
                    playedMs = prev.playedMs + deltaMs,
                )
                addedMs += deltaMs
            }

            if (addedMs <= 0L && segmentListenHits.isEmpty() && segmentReplayHits.isEmpty()) return

            val resolvedDuration = when {
                durationMs > 0L -> durationMs
                base.durationMs > 0L -> base.durationMs
                else -> 0L
            }

            updatedPlayedMs = base.totalPlayedMs + addedMs
            val updated = base.copy(
                schemaVersion = HEATMAP_SCHEMA_VERSION,
                durationMs = resolvedDuration,
                totalPlayCount = base.totalPlayCount + if (newPlaySession) 1 else 0,
                totalReplayEvents = base.totalReplayEvents + replayEvents.coerceAtLeast(0),
                totalPlayedMs = updatedPlayedMs,
                updatedAtEpochMs = now,
                segments = updatedSegments,
            )

            lruCache[trackId] = updated
            dirtyRecords[trackId] = updated
            updatesSinceFlush++
        }

        // Notify UI observers whenever segment counts change or cumulative listening crosses
        // the progressive Listening Activity / Most Replayed visibility thresholds.
        val crossedActivityThreshold =
            prevPlayedMs < HEATMAP_ACTIVITY_MIN_PLAYED_MS && updatedPlayedMs >= HEATMAP_ACTIVITY_MIN_PLAYED_MS
        val crossedReplayThreshold =
            prevPlayedMs < HEATMAP_MIN_TOTAL_PLAYED_MS && updatedPlayedMs >= HEATMAP_MIN_TOTAL_PLAYED_MS
        if (
            segmentListenHits.isNotEmpty() ||
            segmentReplayHits.isNotEmpty() ||
            crossedActivityThreshold ||
            crossedReplayThreshold
        ) {
            trackUpdates.tryEmit(trackId)
        }

        if (updatesSinceFlush >= FLUSH_EVERY_UPDATES) {
            flushAsync()
        } else {
            scheduleDeferredFlush()
        }
    }

    /**
     * Observes the smoothed, normalized heatmap for [trackId].
     * Emits immediately with local (+ optional global) data, and updates reactively
     * whenever playback adds new segment data for [trackId].
     */
    fun observe(trackId: String, durationMs: Long): Flow<TrackHeatmapSnapshot> = flow {
        if (trackId.isBlank()) {
            emit(TrackHeatmapSnapshot.empty(trackId, durationMs))
            return@flow
        }
        val initialRecord = getRecord(trackId)
        emit(HeatmapProcessor.buildSnapshot(initialRecord, durationMs, null))

        // Future global heatmap hook (no-op when offline / disabled).
        val globalData = runCatching { globalSource.fetchGlobalHeatmap(trackId, durationMs) }.getOrNull()
        emit(HeatmapProcessor.buildSnapshot(getRecord(trackId), durationMs, globalData))

        trackUpdates.collect { updatedId ->
            if (updatedId == trackId) {
                emit(HeatmapProcessor.buildSnapshot(getRecord(trackId), durationMs, globalData))
            }
        }
    }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    /** Schedules a flush after idle delay so rapid ticks batch into one disk write. */
    private fun scheduleDeferredFlush() {
        synchronized(cacheLock) {
            if (scheduledFlushJob?.isActive == true) return
            scheduledFlushJob = ioScope.launch {
                delay(DEFERRED_FLUSH_MS)
                flushNow()
            }
        }
    }

    /** Flushes all pending dirty records asynchronously on [Dispatchers.IO]. */
    fun flushAsync(): Job = ioScope.launch {
        flushNow()
    }

    /** Writes all pending dirty records atomically to disk. */
    suspend fun flushNow() = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val batch: Map<String, TrackHeatmapRecord> = synchronized(cacheLock) {
                scheduledFlushJob?.cancel()
                scheduledFlushJob = null
                updatesSinceFlush = 0
                if (dirtyRecords.isEmpty()) {
                    emptyMap()
                } else {
                    HashMap(dirtyRecords).also { dirtyRecords.clear() }
                }
            }
            if (batch.isEmpty()) return@withLock

            runCatching {
                if (!directory.exists()) directory.mkdirs()
                for ((trackId, record) in batch) {
                    val target = fileFor(trackId)
                    val temp = File(directory, "${target.name}.tmp")
                    try {
                        temp.writeText(json.encodeToString(TrackHeatmapRecord.serializer(), record))
                        moveInto(temp, target)
                    } finally {
                        temp.delete()
                    }
                }
                pruneOldestIfNeeded()
            }
        }
    }

    private fun moveInto(temporary: File, target: File) {
        if (temporary.renameTo(target)) return
        if (target.exists() && target.delete() && temporary.renameTo(target)) return
        temporary.copyTo(target, overwrite = true)
        temporary.delete()
    }

    private fun pruneOldestIfNeeded() {
        val files = directory.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= MAX_STORED_TRACKS) return
        files.sortedBy { it.lastModified() }
            .take(files.size - MAX_STORED_TRACKS)
            .forEach { it.delete() }
    }

    private fun fileFor(trackId: String): File = File(directory, "${sha256Hex(trackId)}.json")

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    /** Clears in-memory caches and dirty state (for tests). */
    fun clearMemoryCache() {
        synchronized(cacheLock) {
            lruCache.clear()
            dirtyRecords.clear()
            updatesSinceFlush = 0
            scheduledFlushJob?.cancel()
            scheduledFlushJob = null
        }
    }

    companion object {
        private const val DIRECTORY_NAME = "playback_heatmap"
        private const val MAX_CACHE_ENTRIES = 32
        private const val MAX_STORED_TRACKS = 2_000
        private const val FLUSH_EVERY_UPDATES = 4
        private const val DEFERRED_FLUSH_MS = 12_000L
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}

/**
 * Process-wide singleton store initialized in Application.onCreate.
 */
object PlaybackHeatmapStore {
    @Volatile
    private var rootDir: File? = null

    @Volatile
    private var repository: PlaybackHeatmapRepository? = null

    fun init(filesDir: File) {
        if (rootDir == filesDir && repository != null) return
        rootDir = filesDir
        repository = PlaybackHeatmapRepository(directoryOf = { filesDir })
    }

    fun repositoryOrNull(): PlaybackHeatmapRepository? = repository

    fun observe(trackId: String, durationMs: Long): Flow<TrackHeatmapSnapshot> {
        val repo = repository ?: return flow {
            emit(TrackHeatmapSnapshot.empty(trackId, durationMs))
        }
        return repo.observe(trackId, durationMs)
    }

    fun getRecord(trackId: String): TrackHeatmapRecord? = repository?.getRecord(trackId)

    fun flushAsync() {
        repository?.flushAsync()
    }
}
