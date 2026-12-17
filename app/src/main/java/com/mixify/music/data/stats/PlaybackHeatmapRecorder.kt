package com.mixify.music.data.stats

import com.mixify.music.data.model.Song
import com.mixify.music.data.model.durationMillis

/**
 * Connects [PlaybackService]'s ExoPlayer lifecycle and 5-second progress sampler
 * to [PlaybackSegmentTracker] and [PlaybackHeatmapStore].
 *
 * Uses the existing playback sampler and listener callbacks so recording actual
 * 5-second segment listens, seeks, and replays introduces zero background
 * polling threads or extra battery overhead.
 */
object PlaybackHeatmapRecorder {

    private val tracker = PlaybackSegmentTracker(
        onCommit = { trackId, durationMs, segmentMsDeltas, listenHits, replayHits, newPlaySession, replayEvents ->
            PlaybackHeatmapStore.repositoryOrNull()?.recordPlaybackDelta(
                trackId = trackId,
                durationMs = durationMs,
                segmentMsDeltas = segmentMsDeltas,
                segmentListenHits = listenHits,
                segmentReplayHits = replayHits,
                newPlaySession = newPlaySession,
                replayEvents = replayEvents,
            )
        },
    )

    @Synchronized
    fun onPlayingChanged(
        song: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        tracker.onPlaybackState(
            trackId = song?.videoId,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = resolveDurationMs(durationMs, song),
            speed = speed,
        )
    }

    @Synchronized
    fun onProgressTick(
        song: Song?,
        positionMs: Long,
        durationMs: Long,
        speed: Float,
    ) {
        tracker.onProgressTick(
            trackId = song?.videoId,
            positionMs = positionMs,
            durationMs = resolveDurationMs(durationMs, song),
            speed = speed,
        )
    }

    @Synchronized
    fun onSeek(
        song: Song?,
        oldPositionMs: Long,
        newPositionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        speed: Float,
    ) {
        tracker.onSeek(
            trackId = song?.videoId,
            oldPositionMs = oldPositionMs,
            newPositionMs = newPositionMs,
            durationMs = resolveDurationMs(durationMs, song),
            isPlaying = isPlaying,
            speed = speed,
        )
    }

    @Synchronized
    fun onTrackTransition(
        newSong: Song?,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        speed: Float,
        previousEnded: Boolean,
    ) {
        tracker.onTrackTransition(
            newTrackId = newSong?.videoId,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = resolveDurationMs(durationMs, newSong),
            speed = speed,
            previousEnded = previousEnded,
        )
        PlaybackHeatmapStore.flushAsync()
    }

    @Synchronized
    fun onTrackEnded(song: Song?, durationMs: Long) {
        tracker.onTrackEnded(
            trackId = song?.videoId,
            durationMs = resolveDurationMs(durationMs, song),
        )
    }

    @Synchronized
    fun onStopped() {
        tracker.onStopped()
    }

    private fun resolveDurationMs(exoDurationMs: Long, song: Song?): Long =
        exoDurationMs.takeIf { it > 0L } ?: song?.durationMillis() ?: 0L
}
