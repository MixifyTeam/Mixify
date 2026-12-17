package com.mixify.music.data.stats

import kotlinx.serialization.Serializable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Fixed 5-second segment bucket width for playback heatmap tracking. */
const val HEATMAP_SEGMENT_DURATION_MS = 5_000L

/** Minimum actual playback inside a 5s segment before it earns a listen count. */
const val HEATMAP_MIN_SEGMENT_LISTEN_MS = 2_500L

/** Backward seek distance required to treat a jump back as an intentional replay. */
const val HEATMAP_REPLAY_BACKWARD_SEEK_MS = 3_000L

/** Maximum single tick span credited without a discontinuity, guarding against stale clocks. */
const val HEATMAP_MAX_CONTINUOUS_SPAN_MS = 12_000L

/** Maximum extra position drift above wall-clock * speed before treating delta as an unnotified jump. */
const val HEATMAP_MAX_DRIFT_MS = 3_000L

/** Minimum cumulative actual playback time before progressive Listening Activity appears. */
const val HEATMAP_ACTIVITY_MIN_PLAYED_MS = 10_000L

/** Minimum distinct segments with real playback before Listening Activity appears. */
const val HEATMAP_ACTIVITY_MIN_SEGMENTS = 2

/** Minimum cumulative actual playback time on a track before Most Replayed can activate. */
const val HEATMAP_MIN_TOTAL_PLAYED_MS = 15_000L

/** Minimum distinct 5s segments with real listening before Most Replayed can activate. */
const val HEATMAP_MIN_COVERED_SEGMENTS = 2

/** Minimum listen count on a peak segment (unless an explicit replay event occurred). */
const val HEATMAP_MIN_PEAK_COUNT = 2

/** Current on-disk schema version for [TrackHeatmapRecord]. */
const val HEATMAP_SCHEMA_VERSION = 1

/** Progressive visibility stage of a track's playback heatmap. */
enum class HeatmapStage {
    /** Insufficient real playback data recorded so far; nothing is shown. */
    HIDDEN,

    /**
     * Real playback data exists from normal listening, showing a subtle
     * progressive listening-activity wave without claiming a replay peak.
     */
    LISTENING_ACTIVITY,

    /**
     * Genuine repeat listening exists (intentional rewind, repeat play, or
     * uneven multi-session replays), highlighting the Most Replayed peak.
     */
    MOST_REPLAYED,
}

/** Origin of the heatmap curve currently shown to the user. */
enum class HeatmapDataSource {
    LOCAL,
    GLOBAL,
    BLENDED,
}

/**
 * Aggregated listening statistics for a single 5-second segment of a track.
 */
@Serializable
data class SegmentStat(
    val listenCount: Int = 0,
    val replayCount: Int = 0,
    val playedMs: Long = 0L,
) {
    /** Combined engagement weight giving intentional rewinds extra prominence. */
    fun effectiveScore(): Float = listenCount.toFloat() + (replayCount * 0.5f)
}

/**
 * Persisted per-track 5-second segment statistics.
 *
 * Segments are stored sparsely by 0-based segment index (`positionMs / 5000`)
 * so unplayed portions of long tracks or mixes consume zero memory and disk.
 */
@Serializable
data class TrackHeatmapRecord(
    val schemaVersion: Int = HEATMAP_SCHEMA_VERSION,
    val trackId: String,
    val durationMs: Long = 0L,
    val segmentDurationMs: Long = HEATMAP_SEGMENT_DURATION_MS,
    val totalPlayCount: Int = 0,
    val totalReplayEvents: Int = 0,
    val totalPlayedMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val segments: Map<Int, SegmentStat> = emptyMap(),
)

/**
 * UI-ready, smoothed and normalized playback heatmap for a single track.
 */
data class TrackHeatmapSnapshot(
    val trackId: String,
    val durationMs: Long,
    val segmentDurationMs: Long = HEATMAP_SEGMENT_DURATION_MS,
    val stage: HeatmapStage = HeatmapStage.HIDDEN,
    /** Smoothed intensities normalized to 0f..1f, one per 5-second segment. Empty when [stage] is [HeatmapStage.HIDDEN]. */
    val points: List<Float>,
    /** Raw listen counts per segment (before smoothing). */
    val rawCounts: List<Int>,
    /** Index of the most replayed 5-second segment, or -1 unless [stage] is [HeatmapStage.MOST_REPLAYED]. */
    val peakSegmentIndex: Int,
    /** Start timestamp (ms) of the most replayed 5-second segment. */
    val peakPositionMs: Long,
    /** Center fraction (0f..1f) of the most replayed segment along the seekbar. */
    val peakFraction: Float,
    val peakScore: Float,
    val totalPlayCount: Int,
    val totalReplayEvents: Int,
    /** True whenever the graph should be shown ([HeatmapStage.LISTENING_ACTIVITY] or [HeatmapStage.MOST_REPLAYED]). */
    val hasSufficientData: Boolean,
    val source: HeatmapDataSource = HeatmapDataSource.LOCAL,
) {
    /** True only when genuine repeat listening supports a highlighted Most Replayed peak. */
    val hasReplayPeak: Boolean
        get() = stage == HeatmapStage.MOST_REPLAYED && peakSegmentIndex >= 0

    companion object {
        fun empty(trackId: String, durationMs: Long): TrackHeatmapSnapshot = TrackHeatmapSnapshot(
            trackId = trackId,
            durationMs = durationMs,
            stage = HeatmapStage.HIDDEN,
            points = emptyList(),
            rawCounts = emptyList(),
            peakSegmentIndex = -1,
            peakPositionMs = 0L,
            peakFraction = 0f,
            peakScore = 0f,
            totalPlayCount = 0,
            totalReplayEvents = 0,
            hasSufficientData = false,
            source = HeatmapDataSource.LOCAL,
        )
    }
}

/**
 * Privacy-preserving payload designed for future anonymous global playback heatmaps.
 *
 * Contains zero user identifiers, device identifiers, timestamps, or local file paths.
 * Quantized normalized intensities allow backend aggregation without revealing raw history.
 */
@Serializable
data class AnonymousHeatmapPayload(
    val schemaVersion: Int = 1,
    val trackId: String,
    val durationBucketMs: Long,
    val segmentDurationMs: Long = HEATMAP_SEGMENT_DURATION_MS,
    val normalizedBuckets: List<Float>,
    val sampleWeight: Int,
)

/**
 * Remote global heatmap curve returned by a future anonymous community statistics backend.
 */
@Serializable
data class GlobalHeatmapData(
    val trackId: String,
    val segmentDurationMs: Long = HEATMAP_SEGMENT_DURATION_MS,
    val normalizedPoints: List<Float>,
    val sampleCount: Long = 0L,
)

/**
 * Extension point for future anonymous global playback statistics.
 * Local playback statistics work completely offline via [NoOpGlobalHeatmapSource].
 */
interface GlobalHeatmapSource {
    suspend fun fetchGlobalHeatmap(trackId: String, durationMs: Long): GlobalHeatmapData? = null
    suspend fun contributeAnonymousStats(payload: AnonymousHeatmapPayload) = Unit
}

object NoOpGlobalHeatmapSource : GlobalHeatmapSource

/**
 * Pure computation pipeline: schema migration, progressive Listening Activity vs
 * Most Replayed stage classification, smoothing, normalization, peak selection,
 * and future global data blending.
 */
object HeatmapProcessor {

    private val YOUTUBE_ID_REGEX = Regex("[A-Za-z0-9_-]{11}")

    /**
     * Migrates a persisted record from an older schema version to [HEATMAP_SCHEMA_VERSION].
     * Returns null if the record is from an incompatible future schema or invalid.
     */
    fun migrateRecord(record: TrackHeatmapRecord): TrackHeatmapRecord? {
        if (record.trackId.isBlank()) return null
        if (record.schemaVersion > HEATMAP_SCHEMA_VERSION) return null
        if (record.schemaVersion == HEATMAP_SCHEMA_VERSION) {
            return sanitizeRecord(record)
        }
        // v0 -> v1 migration: normalize segment duration and sanitize any negative counts.
        val migratedSegments = record.segments
            .filterKeys { it >= 0 }
            .mapValues { (_, stat) ->
                SegmentStat(
                    listenCount = stat.listenCount.coerceAtLeast(0),
                    replayCount = stat.replayCount.coerceAtLeast(0),
                    playedMs = stat.playedMs.coerceAtLeast(0L),
                )
            }
            .filterValues { stat -> stat.listenCount > 0 || stat.replayCount > 0 || stat.playedMs > 0L }
        return sanitizeRecord(
            record.copy(
                schemaVersion = HEATMAP_SCHEMA_VERSION,
                segmentDurationMs = record.segmentDurationMs.takeIf { it > 0L } ?: HEATMAP_SEGMENT_DURATION_MS,
                segments = migratedSegments,
            ),
        )
    }

    private fun sanitizeRecord(record: TrackHeatmapRecord): TrackHeatmapRecord {
        val cleanSegments = record.segments.filter { (index, stat) ->
            index >= 0 && (stat.listenCount > 0 || stat.replayCount > 0 || stat.playedMs > 0L)
        }
        return if (cleanSegments.size == record.segments.size) {
            record
        } else {
            record.copy(segments = cleanSegments)
        }
    }

    /**
     * Builds a UI-ready [TrackHeatmapSnapshot] from local data and optional future global data.
     *
     * Progressively surfaces [HeatmapStage.LISTENING_ACTIVITY] during ordinary playback once
     * real listening data is collected, upgrades to [HeatmapStage.MOST_REPLAYED] once genuine
     * repeat listening identifies a peak, and never fabricates or extrapolates missing segments.
     */
    fun buildSnapshot(
        record: TrackHeatmapRecord?,
        durationMs: Long,
        globalData: GlobalHeatmapData? = null,
    ): TrackHeatmapSnapshot {
        val effectiveDurationMs = when {
            durationMs > 0L -> durationMs
            record != null && record.durationMs > 0L -> record.durationMs
            else -> 0L
        }
        val trackId = record?.trackId ?: globalData?.trackId ?: ""
        if (trackId.isBlank() || effectiveDurationMs < HEATMAP_SEGMENT_DURATION_MS) {
            return TrackHeatmapSnapshot.empty(trackId, effectiveDurationMs)
        }

        val segmentDurationMs = record?.segmentDurationMs?.takeIf { it > 0L }
            ?: HEATMAP_SEGMENT_DURATION_MS
        val segmentCount = ceil(effectiveDurationMs.toDouble() / segmentDurationMs.toDouble())
            .toInt()
            .coerceAtLeast(1)

        val localReplayRaw = FloatArray(segmentCount)
        val localActivityRaw = FloatArray(segmentCount)
        val rawCounts = IntArray(segmentCount)
        var coveredSegments = 0
        var activeSegments = 0
        var maxListenCount = 0
        var maxReplayCount = 0
        var maxRawScore = 0f
        var minRawScore = Float.MAX_VALUE
        var maxActivityScore = 0f

        if (record != null) {
            for (i in 0 until segmentCount) {
                val stat = record.segments[i]
                val count = stat?.listenCount ?: 0
                val replays = stat?.replayCount ?: 0
                val played = stat?.playedMs ?: 0L
                val score = stat?.effectiveScore() ?: 0f
                val activity = if (stat != null) {
                    max(
                        score,
                        (played.coerceAtMost(segmentDurationMs).toFloat() / segmentDurationMs.toFloat()),
                    )
                } else {
                    0f
                }
                rawCounts[i] = count
                localReplayRaw[i] = score
                localActivityRaw[i] = activity
                if (count > 0) coveredSegments++
                if (count > 0 || played >= HEATMAP_MIN_SEGMENT_LISTEN_MS) activeSegments++
                if (count > maxListenCount) maxListenCount = count
                if (replays > maxReplayCount) maxReplayCount = replays
                if (score > maxRawScore) maxRawScore = score
                if (score < minRawScore) minRawScore = score
                if (activity > maxActivityScore) maxActivityScore = activity
            }
        } else {
            minRawScore = 0f
        }

        val requiredActivityMs = min(HEATMAP_ACTIVITY_MIN_PLAYED_MS, effectiveDurationMs)
        val requiredActivitySegments = min(HEATMAP_ACTIVITY_MIN_SEGMENTS, segmentCount)
        val hasActivityData = record != null &&
            record.totalPlayedMs >= requiredActivityMs &&
            activeSegments >= requiredActivitySegments &&
            maxActivityScore > 0f

        val requiredReplayMs = min(
            HEATMAP_MIN_TOTAL_PLAYED_MS,
            max(requiredActivityMs, (effectiveDurationMs * 0.6).toLong()),
        )
        val requiredReplaySegments = min(HEATMAP_MIN_COVERED_SEGMENTS, segmentCount)
        val hasRepeatSignal = maxListenCount >= HEATMAP_MIN_PEAK_COUNT || maxReplayCount >= 1
        val hasPeakContrast = maxRawScore > minRawScore || maxReplayCount >= 1
        val hasReplayData = record != null &&
            record.totalPlayedMs >= requiredReplayMs &&
            coveredSegments >= requiredReplaySegments &&
            hasRepeatSignal &&
            hasPeakContrast

        val validGlobal = globalData?.takeIf {
            it.normalizedPoints.size >= 3 && it.sampleCount > 0L
        }

        if (!hasActivityData && !hasReplayData && validGlobal == null) {
            return TrackHeatmapSnapshot(
                trackId = trackId,
                durationMs = effectiveDurationMs,
                segmentDurationMs = segmentDurationMs,
                stage = HeatmapStage.HIDDEN,
                points = emptyList(),
                rawCounts = rawCounts.toList(),
                peakSegmentIndex = -1,
                peakPositionMs = 0L,
                peakFraction = 0f,
                peakScore = 0f,
                totalPlayCount = record?.totalPlayCount ?: 0,
                totalReplayEvents = record?.totalReplayEvents ?: 0,
                hasSufficientData = false,
                source = HeatmapDataSource.LOCAL,
            )
        }

        val resampledGlobal = validGlobal?.let { resampleNormalized(it.normalizedPoints, segmentCount) }

        if (!hasReplayData && validGlobal == null) {
            // Progressive Listening Activity stage: reflect real playback so far without inventing a replay peak.
            val activityPoints = normalizeActivity(smoothScores(localActivityRaw), localActivityRaw)
            return TrackHeatmapSnapshot(
                trackId = trackId,
                durationMs = effectiveDurationMs,
                segmentDurationMs = segmentDurationMs,
                stage = HeatmapStage.LISTENING_ACTIVITY,
                points = activityPoints.toList(),
                rawCounts = rawCounts.toList(),
                peakSegmentIndex = -1,
                peakPositionMs = 0L,
                peakFraction = 0f,
                peakScore = 0f,
                totalPlayCount = record?.totalPlayCount ?: 0,
                totalReplayEvents = record?.totalReplayEvents ?: 0,
                hasSufficientData = true,
                source = HeatmapDataSource.LOCAL,
            )
        }

        val smoothedLocal = if (hasReplayData) {
            normalizeWithContrast(smoothScores(localReplayRaw), localReplayRaw)
        } else if (hasActivityData) {
            normalizeActivity(smoothScores(localActivityRaw), localActivityRaw)
        } else {
            null
        }

        val finalPoints: FloatArray
        val source: HeatmapDataSource
        when {
            smoothedLocal != null && resampledGlobal != null -> {
                val localPlayCount = record?.totalPlayCount ?: 0
                val localWeight = if (hasReplayData) {
                    (localPlayCount.toFloat() / 6f).coerceIn(0.35f, 0.85f)
                } else {
                    0.25f
                }
                finalPoints = FloatArray(segmentCount) { i ->
                    (smoothedLocal[i] * localWeight + resampledGlobal[i] * (1f - localWeight))
                        .coerceIn(0f, 1f)
                }
                source = HeatmapDataSource.BLENDED
            }
            smoothedLocal != null -> {
                finalPoints = smoothedLocal
                source = HeatmapDataSource.LOCAL
            }
            else -> {
                finalPoints = resampledGlobal ?: FloatArray(segmentCount)
                source = HeatmapDataSource.GLOBAL
            }
        }

        // Peak selection: prefer exact raw segment with highest engagement so Jump lands on the
        // true most replayed 5s segment, using replayCount, playedMs, and smoothed score as tie-breakers.
        var peakIndex = 0
        if (hasReplayData) {
            var bestScore = -1f
            var bestReplays = -1
            var bestPlayedMs = -1L
            var bestSmoothed = -1f
            for (i in 0 until segmentCount) {
                val stat = record.segments[i]
                val score = stat?.effectiveScore() ?: 0f
                val replays = stat?.replayCount ?: 0
                val played = stat?.playedMs ?: 0L
                val smoothed = finalPoints[i]
                val better = score > bestScore ||
                    (score == bestScore && replays > bestReplays) ||
                    (score == bestScore && replays == bestReplays && played > bestPlayedMs) ||
                    (score == bestScore && replays == bestReplays && played == bestPlayedMs && smoothed > bestSmoothed)
                if (better) {
                    bestScore = score
                    bestReplays = replays
                    bestPlayedMs = played
                    bestSmoothed = smoothed
                    peakIndex = i
                }
            }
        } else {
            var best = -1f
            for (i in finalPoints.indices) {
                if (finalPoints[i] > best) {
                    best = finalPoints[i]
                    peakIndex = i
                }
            }
        }

        val peakStartMs = (peakIndex.toLong() * segmentDurationMs)
            .coerceIn(0L, (effectiveDurationMs - 1_000L).coerceAtLeast(0L))
        val segmentCenterMs = min(
            effectiveDurationMs.toFloat(),
            peakIndex * segmentDurationMs + segmentDurationMs * 0.5f,
        )
        val peakFraction = (segmentCenterMs / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)

        return TrackHeatmapSnapshot(
            trackId = trackId,
            durationMs = effectiveDurationMs,
            segmentDurationMs = segmentDurationMs,
            stage = HeatmapStage.MOST_REPLAYED,
            points = finalPoints.toList(),
            rawCounts = rawCounts.toList(),
            peakSegmentIndex = peakIndex,
            peakPositionMs = peakStartMs,
            peakFraction = peakFraction,
            peakScore = if (hasReplayData) maxRawScore else finalPoints[peakIndex],
            totalPlayCount = record?.totalPlayCount ?: 0,
            totalReplayEvents = record?.totalReplayEvents ?: 0,
            hasSufficientData = true,
            source = source,
        )
    }

    /**
     * Applies a 5-tap Gaussian-like smoothing kernel across adjacent 5-second buckets
     * so the curve transitions smoothly without jagged single-bucket spikes.
     */
    internal fun smoothScores(raw: FloatArray): FloatArray {
        val n = raw.size
        if (n < 3) return raw.copyOf()
        val kernel = floatArrayOf(0.08f, 0.22f, 0.40f, 0.22f, 0.08f)
        val out = FloatArray(n)
        for (i in 0 until n) {
            var sum = 0f
            for (k in -2..2) {
                val idx = (i + k).coerceIn(0, n - 1)
                sum += raw[idx] * kernel[k + 2]
            }
            out[i] = sum
        }
        return out
    }

    /**
     * Normalizes initial Listening Activity smoothly without exaggerating single-pass
     * playback into a peak crest, keeping unplayed segments strictly at 0f.
     */
    private fun normalizeActivity(smoothed: FloatArray, raw: FloatArray): FloatArray {
        var maxVal = 0f
        for (v in smoothed) {
            if (v > maxVal) maxVal = v
        }
        if (maxVal <= 0f) return FloatArray(smoothed.size)
        val scaleDenominator = max(1f, maxVal)
        return FloatArray(smoothed.size) { i ->
            if (raw[i] <= 0f && smoothed[i] <= 0.001f) {
                0f
            } else {
                (smoothed[i] / scaleDenominator).coerceIn(if (raw[i] > 0f) 0.10f else 0f, 1f)
            }
        }
    }

    private fun normalizeWithContrast(smoothed: FloatArray, raw: FloatArray): FloatArray {
        var maxVal = 0f
        var minPlayed = Float.MAX_VALUE
        var hasZero = false
        for (i in smoothed.indices) {
            val v = smoothed[i]
            if (v > maxVal) maxVal = v
            if (raw[i] <= 0f) {
                hasZero = true
            } else if (v < minPlayed) {
                minPlayed = v
            }
        }
        if (maxVal <= 0f) return FloatArray(smoothed.size)

        // When every segment has been played, gently subtract part of the common floor
        // so high-replay peaks remain visually distinct even after many full-track listens.
        val floor = if (!hasZero && minPlayed < maxVal) {
            min(minPlayed * 0.72f, maxVal * 0.78f)
        } else {
            0f
        }
        val span = (maxVal - floor).coerceAtLeast(1e-4f)
        return FloatArray(smoothed.size) { i ->
            if (raw[i] <= 0f && smoothed[i] <= 0.001f) {
                0f
            } else {
                ((smoothed[i] - floor) / span).coerceIn(if (raw[i] > 0f) 0.06f else 0f, 1f)
            }
        }
    }

    private fun resampleNormalized(source: List<Float>, targetCount: Int): FloatArray {
        if (source.isEmpty() || targetCount <= 0) return FloatArray(0)
        if (source.size == targetCount) return FloatArray(targetCount) { source[it].coerceIn(0f, 1f) }
        if (targetCount == 1) return floatArrayOf(source.max().coerceIn(0f, 1f))
        return FloatArray(targetCount) { i ->
            val pos = i.toFloat() * (source.size - 1) / (targetCount - 1)
            val low = pos.toInt().coerceIn(0, source.lastIndex)
            val high = (low + 1).coerceIn(0, source.lastIndex)
            val frac = pos - low
            (source[low] * (1f - frac) + source[high] * frac).coerceIn(0f, 1f)
        }
    }

    /**
     * Converts a local [TrackHeatmapRecord] into an anonymized, privacy-safe payload
     * suitable for future aggregate community statistics.
     * Returns null for non-public track identifiers (local files, private server streams)
     * or tracks without genuine replay statistics.
     */
    fun toAnonymousPayload(record: TrackHeatmapRecord): AnonymousHeatmapPayload? {
        if (!YOUTUBE_ID_REGEX.matches(record.trackId)) return null
        val snapshot = buildSnapshot(record, record.durationMs)
        if (!snapshot.hasReplayPeak) return null
        val quantized = snapshot.points.map { ((it * 100f).roundToInt() / 100f).coerceIn(0f, 1f) }
        val durationBucket = ((record.durationMs + 2_500L) / HEATMAP_SEGMENT_DURATION_MS) * HEATMAP_SEGMENT_DURATION_MS
        return AnonymousHeatmapPayload(
            trackId = record.trackId,
            durationBucketMs = durationBucket,
            segmentDurationMs = record.segmentDurationMs,
            normalizedBuckets = quantized,
            sampleWeight = record.totalPlayCount.coerceAtLeast(1),
        )
    }
}

/**
 * Tracks actual continuous audio playback in 5-second segments while excluding
 * pauses, buffering, seeks, and skipped segments.
 *
 * Designed around ExoPlayer's lifecycle callbacks and 5-second progress sampler
 * so it needs zero extra timers or background polling threads.
 */
class PlaybackSegmentTracker(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onCommit: (
        trackId: String,
        durationMs: Long,
        segmentMsDeltas: Map<Int, Long>,
        segmentListenHits: Set<Int>,
        segmentReplayHits: Set<Int>,
        newPlaySession: Boolean,
        replayEvents: Int,
    ) -> Unit,
) {
    private var activeTrackId: String? = null
    private var activeDurationMs: Long = 0L
    private var isActivePlaying: Boolean = false
    private var spanStartPosMs: Long = 0L
    private var spanStartWallMs: Long = 0L
    private var activeSpeed: Float = 1f

    /** Audio ms accumulated per segment in the current continuous pass. */
    private val passSegmentMs = HashMap<Int, Long>()

    /** Segments already credited a listen hit in the current continuous pass. */
    private val passCreditedSegments = HashSet<Int>()

    /** Segments genuinely heard (>= 2.5s) during this session; only these can become replay hits. */
    private val sessionHeardSegments = HashSet<Int>()

    private var replayEventPendingForPass: Boolean = false
    private var playSessionCountedForPass: Boolean = false

    fun onPlaybackState(
        trackId: String?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float = 1f,
    ) {
        val cleanId = trackId?.takeIf { it.isNotBlank() }
        if (cleanId == null) {
            flushAndResetTrack()
            return
        }
        if (cleanId != activeTrackId) {
            transitionToTrack(cleanId, isPlaying, positionMs, durationMs, speed)
            return
        }
        if (durationMs > 0L) activeDurationMs = durationMs
        val now = clockMs()
        if (!isPlaying) {
            if (isActivePlaying) {
                creditContinuousSpan(positionMs, now, speed)
            }
            isActivePlaying = false
        } else {
            if (!isActivePlaying) {
                isActivePlaying = true
                spanStartPosMs = positionMs.coerceAtLeast(0L)
                spanStartWallMs = now
                activeSpeed = speed.coerceIn(0.25f, 4f)
            } else {
                creditContinuousSpan(positionMs, now, speed)
            }
        }
    }

    fun onProgressTick(
        trackId: String?,
        positionMs: Long,
        durationMs: Long,
        speed: Float = 1f,
    ) {
        val cleanId = trackId?.takeIf { it.isNotBlank() } ?: return
        if (cleanId != activeTrackId) {
            transitionToTrack(cleanId, isPlaying = true, positionMs, durationMs, speed)
            return
        }
        if (durationMs > 0L) activeDurationMs = durationMs
        if (!isActivePlaying) return
        creditContinuousSpan(positionMs, clockMs(), speed)
    }

    fun onSeek(
        trackId: String?,
        oldPositionMs: Long,
        newPositionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        speed: Float = 1f,
    ) {
        val cleanId = trackId?.takeIf { it.isNotBlank() } ?: return
        if (cleanId != activeTrackId) {
            transitionToTrack(cleanId, isPlaying, newPositionMs, durationMs, speed)
            return
        }
        if (durationMs > 0L) activeDurationMs = durationMs
        val now = clockMs()
        if (isActivePlaying) {
            // Credit only whatever tail was genuinely played right before the seek.
            creditContinuousSpan(oldPositionMs, now, speed)
        }
        val cleanNew = newPositionMs.coerceAtLeast(0L)
        val cleanOld = oldPositionMs.coerceAtLeast(0L)
        if (cleanNew <= cleanOld - HEATMAP_REPLAY_BACKWARD_SEEK_MS) {
            // Intentional backward seek: clear current-pass locks from targetSeg onward so
            // genuine playback (>= 2.5s) in previously heard segments records a replay hit.
            // Segments never heard before still only earn a first listen, never a replay.
            val targetSeg = segmentOf(cleanNew)
            passCreditedSegments.removeAll { it >= targetSeg }
            passSegmentMs.keys.removeAll { it >= targetSeg }
            if (sessionHeardSegments.any { it >= targetSeg }) {
                replayEventPendingForPass = true
            }
        }
        spanStartPosMs = cleanNew
        spanStartWallMs = now
        isActivePlaying = isPlaying
        activeSpeed = speed.coerceIn(0.25f, 4f)
    }

    fun onTrackTransition(
        newTrackId: String?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float = 1f,
        previousEnded: Boolean = false,
    ) {
        val oldId = activeTrackId
        if (oldId != null && isActivePlaying) {
            val endPos = if (previousEnded && activeDurationMs > 0L) {
                activeDurationMs
            } else {
                spanStartPosMs + (((clockMs() - spanStartWallMs) * activeSpeed).toLong())
            }
            creditContinuousSpan(endPos, clockMs(), activeSpeed)
        }
        val cleanNew = newTrackId?.takeIf { it.isNotBlank() }
        if (cleanNew == null) {
            clearState()
            return
        }
        val repeatingSameTrack = (cleanNew == oldId)
        activeTrackId = cleanNew
        activeDurationMs = durationMs.coerceAtLeast(0L)
        isActivePlaying = isPlaying
        spanStartPosMs = positionMs.coerceAtLeast(0L)
        spanStartWallMs = clockMs()
        activeSpeed = speed.coerceIn(0.25f, 4f)
        passSegmentMs.clear()
        passCreditedSegments.clear()
        playSessionCountedForPass = false
        if (repeatingSameTrack) {
            replayEventPendingForPass = sessionHeardSegments.isNotEmpty()
        } else {
            sessionHeardSegments.clear()
            replayEventPendingForPass = false
        }
    }

    fun onTrackEnded(trackId: String?, durationMs: Long) {
        val cleanId = trackId?.takeIf { it.isNotBlank() } ?: return
        if (cleanId == activeTrackId && isActivePlaying) {
            if (durationMs > 0L) activeDurationMs = durationMs
            val endPos = if (activeDurationMs > 0L) activeDurationMs else spanStartPosMs
            creditContinuousSpan(endPos, clockMs(), activeSpeed)
        }
        isActivePlaying = false
        passSegmentMs.clear()
        passCreditedSegments.clear()
        playSessionCountedForPass = false
    }

    fun onStopped() {
        flushAndResetTrack()
    }

    private fun transitionToTrack(
        cleanId: String,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        onTrackTransition(
            newTrackId = cleanId,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            speed = speed,
            previousEnded = false,
        )
    }

    private fun flushAndResetTrack() {
        val id = activeTrackId
        if (id != null && isActivePlaying) {
            val estimatedEnd = spanStartPosMs + (((clockMs() - spanStartWallMs) * activeSpeed).toLong())
            val clampedEnd = if (activeDurationMs > 0L) min(estimatedEnd, activeDurationMs) else estimatedEnd
            creditContinuousSpan(clampedEnd, clockMs(), activeSpeed)
        }
        clearState()
    }

    private fun clearState() {
        activeTrackId = null
        activeDurationMs = 0L
        isActivePlaying = false
        spanStartPosMs = 0L
        spanStartWallMs = 0L
        passSegmentMs.clear()
        passCreditedSegments.clear()
        sessionHeardSegments.clear()
        replayEventPendingForPass = false
        playSessionCountedForPass = false
    }

    private fun creditContinuousSpan(endPosMs: Long, nowWallMs: Long, speed: Float) {
        val trackId = activeTrackId ?: return
        val effectiveSpeed = speed.coerceIn(0.25f, 4f)
        activeSpeed = effectiveSpeed
        val wallDeltaMs = (nowWallMs - spanStartWallMs).coerceAtLeast(0L)
        val cleanEndPos = endPosMs.coerceAtLeast(0L)
        val posDeltaMs = cleanEndPos - spanStartPosMs
        val maxExpectedAudioMs = min(
            HEATMAP_MAX_CONTINUOUS_SPAN_MS,
            (wallDeltaMs * effectiveSpeed).toLong() + HEATMAP_MAX_DRIFT_MS,
        )

        // Ignore negative jumps, zero progress, or jumps larger than physical playback could cover
        // (e.g., an unnotified seek/skip or process wake from doze).
        if (posDeltaMs !in 1L..maxExpectedAudioMs) {
            spanStartPosMs = cleanEndPos
            spanStartWallMs = nowWallMs
            return
        }

        val cappedEnd = if (activeDurationMs > 0L) min(cleanEndPos, activeDurationMs) else cleanEndPos
        if (cappedEnd <= spanStartPosMs) {
            spanStartPosMs = cleanEndPos
            spanStartWallMs = nowWallMs
            return
        }

        val msDeltas = HashMap<Int, Long>()
        val listenHits = HashSet<Int>()
        val replayHits = HashSet<Int>()

        var cursor = spanStartPosMs
        while (cursor < cappedEnd) {
            val segIdx = segmentOf(cursor)
            val segEnd = (segIdx + 1).toLong() * HEATMAP_SEGMENT_DURATION_MS
            val sliceEnd = min(cappedEnd, segEnd)
            val sliceMs = sliceEnd - cursor
            if (sliceMs > 0L) {
                msDeltas[segIdx] = (msDeltas[segIdx] ?: 0L) + sliceMs
                val totalInPass = (passSegmentMs[segIdx] ?: 0L) + sliceMs
                passSegmentMs[segIdx] = totalInPass
                if (totalInPass >= HEATMAP_MIN_SEGMENT_LISTEN_MS && passCreditedSegments.add(segIdx)) {
                    listenHits.add(segIdx)
                    val wasAlreadyHeard = !sessionHeardSegments.add(segIdx)
                    if (wasAlreadyHeard) {
                        replayHits.add(segIdx)
                    }
                }
            }
            cursor = sliceEnd
        }

        val newPlaySession = if (!playSessionCountedForPass && listenHits.isNotEmpty()) {
            playSessionCountedForPass = true
            true
        } else {
            false
        }
        val replayEvents = if (replayEventPendingForPass && replayHits.isNotEmpty()) {
            replayEventPendingForPass = false
            1
        } else {
            0
        }

        if (msDeltas.isNotEmpty()) {
            onCommit(
                trackId,
                activeDurationMs,
                msDeltas,
                listenHits,
                replayHits,
                newPlaySession,
                replayEvents,
            )
        }

        spanStartPosMs = cappedEnd
        spanStartWallMs = nowWallMs
    }

    private fun segmentOf(positionMs: Long): Int =
        (positionMs.coerceAtLeast(0L) / HEATMAP_SEGMENT_DURATION_MS).toInt()
}
