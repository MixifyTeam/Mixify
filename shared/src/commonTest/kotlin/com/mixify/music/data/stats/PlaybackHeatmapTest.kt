package com.mixify.music.data.stats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackHeatmapTest {

    private class FakeClock(var nowMs: Long = 1_000_000L) {
        fun advance(ms: Long) {
            nowMs += ms
        }
    }

    private class InMemoryAccumulator(private val clock: FakeClock) {
        private var record: TrackHeatmapRecord? = null

        val tracker = PlaybackSegmentTracker(
            clockMs = { clock.nowMs },
            onCommit = { trackId, durationMs, deltas, listenHits, replayHits, newSession, replayEvents ->
                val base = record ?: TrackHeatmapRecord(trackId = trackId)
                val segments = HashMap(base.segments)
                var addedMs = 0L
                for ((seg, ms) in deltas) {
                    val prev = segments[seg] ?: SegmentStat()
                    segments[seg] = SegmentStat(
                        listenCount = prev.listenCount + if (seg in listenHits) 1 else 0,
                        replayCount = prev.replayCount + if (seg in replayHits) 1 else 0,
                        playedMs = prev.playedMs + ms,
                    )
                    addedMs += ms
                }
                record = base.copy(
                    durationMs = durationMs.takeIf { it > 0L } ?: base.durationMs,
                    totalPlayCount = base.totalPlayCount + if (newSession) 1 else 0,
                    totalReplayEvents = base.totalReplayEvents + replayEvents,
                    totalPlayedMs = base.totalPlayedMs + addedMs,
                    segments = segments,
                )
            },
        )

        fun snapshot(durationMs: Long = 120_000L): TrackHeatmapSnapshot =
            HeatmapProcessor.buildSnapshot(record, durationMs)

        fun currentRecord(): TrackHeatmapRecord? = record
    }

    @Test
    fun tracksContinuousFiveSecondSegmentsAcrossProgressTicks() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L)
        for (sec in 5..25 step 5) {
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = sec * 1_000L, durationMs = 60_000L)
        }
        tracker.onStopped()

        val rec = acc.currentRecord()
        assertNotNull(rec)
        assertEquals(25_000L, rec.totalPlayedMs)
        assertEquals(1, rec.totalPlayCount)
        assertEquals(0, rec.totalReplayEvents)
        for (seg in 0..4) {
            assertEquals(1, rec.segments[seg]?.listenCount)
            assertEquals(5_000L, rec.segments[seg]?.playedMs)
        }
        assertNull(rec.segments[5])
    }

    @Test
    fun excludesPausedAndBufferingTime() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L)
        clock.advance(4_000L)
        // Pause at 4s
        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = false, positionMs = 4_000L, durationMs = 60_000L)
        // Idle paused/buffering for 45 minutes
        clock.advance(45 * 60_000L)
        // Stray progress tick while paused must be ignored
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 4_000L, durationMs = 60_000L)
        // Resume at 4s and play to 10s
        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 4_000L, durationMs = 60_000L)
        clock.advance(6_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 10_000L, durationMs = 60_000L)

        val rec = acc.currentRecord()
        assertNotNull(rec)
        assertEquals(10_000L, rec.totalPlayedMs)
        assertEquals(5_000L, rec.segments[0]?.playedMs)
        assertEquals(5_000L, rec.segments[1]?.playedMs)
        assertEquals(1, rec.segments[0]?.listenCount)
        assertEquals(1, rec.segments[1]?.listenCount)
    }

    @Test
    fun excludesSkippedForwardSegments() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 120_000L)
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 5_000L, durationMs = 120_000L)
        // User seeks forward from 5s to 45s (skipping segments 1..8)
        tracker.onSeek(
            trackId = "dQw4w9WgXcQ",
            oldPositionMs = 5_000L,
            newPositionMs = 45_000L,
            durationMs = 120_000L,
            isPlaying = true,
        )
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 50_000L, durationMs = 120_000L)

        val rec = acc.currentRecord()
        assertNotNull(rec)
        assertEquals(10_000L, rec.totalPlayedMs)
        assertEquals(1, rec.segments[0]?.listenCount)
        assertEquals(1, rec.segments[9]?.listenCount)
        for (skippedSeg in 1..8) {
            assertNull(rec.segments[skippedSeg], "Skipped segment $skippedSeg should not be credited")
        }
    }

    @Test
    fun unnotifiedLargePositionJumpIsIgnoredAsSkip() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 120_000L)
        clock.advance(5_000L)
        // Position jumped by 35s inside a 5s wall interval -> ignored
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 35_000L, durationMs = 120_000L)
        assertNull(acc.currentRecord())
    }

    @Test
    fun recordsBackwardSeekReplaysAndIdentifiesPeakSegment() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        // First listen from 0s to 35s
        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L)
        for (sec in 5..35 step 5) {
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = sec * 1_000L, durationMs = 60_000L)
        }

        // Progressive Listening Activity is visible after 35s, with no replay peak yet.
        val activitySnap = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, activitySnap.stage)
        assertTrue(activitySnap.hasSufficientData)
        assertFalse(activitySnap.hasReplayPeak)
        assertEquals(-1, activitySnap.peakSegmentIndex)

        // User rewinds back to 15s (segment 3) and listens 15s..25s twice more
        repeat(2) {
            tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 35_000L, newPositionMs = 15_000L, durationMs = 60_000L, isPlaying = true)
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 20_000L, durationMs = 60_000L)
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 25_000L, durationMs = 60_000L)
        }

        // Extra rewind directly onto 20s..25s (segment 4) so segment 4 is strictly the peak
        tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 25_000L, newPositionMs = 20_000L, durationMs = 60_000L, isPlaying = true)
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 25_000L, durationMs = 60_000L)

        val snap = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.MOST_REPLAYED, snap.stage)
        assertTrue(snap.hasSufficientData)
        assertTrue(snap.hasReplayPeak)
        assertEquals(12, snap.points.size)
        assertEquals(4, snap.peakSegmentIndex)
        assertEquals(20_000L, snap.peakPositionMs)
        assertTrue(snap.totalReplayEvents >= 3)
        assertTrue(snap.points[4] > snap.points[0])
    }

    @Test
    fun progressiveVisibilityAppearsDuringNormalPlaybackWithoutSeeking() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L)
        // At 5s: only 1 segment -> still hidden
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 5_000L, durationMs = 60_000L)
        val snap5s = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.HIDDEN, snap5s.stage)
        assertFalse(snap5s.hasSufficientData)

        // At 10s: 2 segments, 10s real playback -> Listening Activity appears automatically
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 10_000L, durationMs = 60_000L)
        val snap10s = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, snap10s.stage)
        assertTrue(snap10s.hasSufficientData)
        assertFalse(snap10s.hasReplayPeak)
        assertEquals(-1, snap10s.peakSegmentIndex)
        assertTrue(snap10s.points[0] > 0f && snap10s.points[1] > 0f)
        assertEquals(0f, snap10s.points[8])

        // At 20s: grows progressively along normal playback without seeking
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 15_000L, durationMs = 60_000L)
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 20_000L, durationMs = 60_000L)
        val snap20s = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, snap20s.stage)
        assertTrue(snap20s.points[3] > 0f)
        assertFalse(snap20s.hasReplayPeak)
    }

    @Test
    fun singleRepeatedSegmentPromotesToMostReplayedPeak() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L)
        for (sec in 5..20 step 5) {
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = sec * 1_000L, durationMs = 60_000L)
        }
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, acc.snapshot(60_000L).stage)

        // Single rewind onto 10s..15s (segment 2) and genuine listen -> promotes to Most Replayed
        tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 20_000L, newPositionMs = 10_000L, durationMs = 60_000L, isPlaying = true)
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 15_000L, durationMs = 60_000L)

        val snap = acc.snapshot(60_000L)
        assertEquals(HeatmapStage.MOST_REPLAYED, snap.stage)
        assertTrue(snap.hasReplayPeak)
        assertEquals(2, snap.peakSegmentIndex)
        assertEquals(10_000L, snap.peakPositionMs)
    }

    @Test
    fun forwardSeekThenRewindNeverCountsSkippedSegmentsAsReplays() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 120_000L)
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 5_000L, durationMs = 120_000L)

        // Seek forward past segments 1..7, then quickly scrub back through 4..6 (<2.5s each)
        tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 5_000L, newPositionMs = 45_000L, durationMs = 120_000L, isPlaying = true)
        clock.advance(1_000L)
        tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 45_000L, newPositionMs = 20_000L, durationMs = 120_000L, isPlaying = true)
        clock.advance(1_500L)
        tracker.onSeek("dQw4w9WgXcQ", oldPositionMs = 20_000L, newPositionMs = 10_000L, durationMs = 120_000L, isPlaying = true)
        // Listen to previously unheard segment 2 (10s..15s) -> should be listenCount=1, replayCount=0
        clock.advance(5_000L)
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 15_000L, durationMs = 120_000L)

        val rec = acc.currentRecord()
        assertNotNull(rec)
        assertEquals(1, rec.segments[2]?.listenCount)
        assertEquals(0, rec.segments[2]?.replayCount)
        assertEquals(0, rec.totalReplayEvents)
        assertNull(rec.segments[4])
    }

    @Test
    fun repeatOneSameTrackCreditsReplays() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 25_000L)
        for (sec in 5..25 step 5) {
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = sec * 1_000L, durationMs = 25_000L)
        }
        // Repeat-one transitions onto the same track ID and replays segments 2..3
        tracker.onTrackTransition("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 25_000L, previousEnded = true)
        for (sec in 5..20 step 5) {
            clock.advance(5_000L)
            tracker.onProgressTick("dQw4w9WgXcQ", positionMs = sec * 1_000L, durationMs = 25_000L)
        }

        val snap = acc.snapshot(25_000L)
        assertEquals(HeatmapStage.MOST_REPLAYED, snap.stage)
        assertTrue(snap.hasSufficientData)
        assertTrue(snap.hasReplayPeak)
        assertTrue((acc.currentRecord()?.segments?.get(1)?.replayCount ?: 0) >= 1)
        assertEquals(2, acc.currentRecord()?.totalPlayCount)
    }

    @Test
    fun uniformFullListensStayListeningActivityWithoutFakePeak() {
        val record = TrackHeatmapRecord(
            trackId = "dQw4w9WgXcQ",
            durationMs = 30_000L,
            totalPlayCount = 2,
            totalPlayedMs = 60_000L,
            segments = (0 until 6).associateWith { SegmentStat(listenCount = 2, replayCount = 0, playedMs = 10_000L) },
        )
        val snap = HeatmapProcessor.buildSnapshot(record, 30_000L)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, snap.stage)
        assertTrue(snap.hasSufficientData)
        assertFalse(snap.hasReplayPeak)
        assertEquals(-1, snap.peakSegmentIndex)
    }

    @Test
    fun migratesV0RecordsAndRejectsIncompatibleFutureSchema() {
        val v0 = TrackHeatmapRecord(
            schemaVersion = 0,
            trackId = "dQw4w9WgXcQ",
            durationMs = 30_000L,
            segmentDurationMs = 0L,
            segments = mapOf(
                -1 to SegmentStat(listenCount = 5, playedMs = 10_000L),
                0 to SegmentStat(listenCount = 0, replayCount = 0, playedMs = 0L),
                2 to SegmentStat(listenCount = 3, replayCount = 1, playedMs = 15_000L),
            ),
        )
        val migrated = HeatmapProcessor.migrateRecord(v0)
        assertNotNull(migrated)
        assertEquals(HEATMAP_SCHEMA_VERSION, migrated.schemaVersion)
        assertEquals(HEATMAP_SEGMENT_DURATION_MS, migrated.segmentDurationMs)
        assertEquals(setOf(2), migrated.segments.keys)

        val future = v0.copy(schemaVersion = HEATMAP_SCHEMA_VERSION + 1)
        assertNull(HeatmapProcessor.migrateRecord(future))
    }

    @Test
    fun anonymousPayloadExcludesLocalIdsAndIncludesPublicYoutubeIds() {
        val segments = mapOf(
            0 to SegmentStat(listenCount = 1, playedMs = 5_000L),
            1 to SegmentStat(listenCount = 2, playedMs = 10_000L),
            2 to SegmentStat(listenCount = 4, replayCount = 2, playedMs = 20_000L),
            3 to SegmentStat(listenCount = 1, playedMs = 5_000L),
        )
        val ytRecord = TrackHeatmapRecord(
            trackId = "dQw4w9WgXcQ",
            durationMs = 20_000L,
            totalPlayCount = 4,
            totalPlayedMs = 40_000L,
            segments = segments,
        )
        val payload = HeatmapProcessor.toAnonymousPayload(ytRecord)
        assertNotNull(payload)
        assertEquals("dQw4w9WgXcQ", payload.trackId)
        assertEquals(4, payload.normalizedBuckets.size)
        assertTrue(payload.normalizedBuckets.all { it in 0f..1f })

        val localRecord = ytRecord.copy(trackId = "content://media/external/audio/12345")
        assertNull(HeatmapProcessor.toAnonymousPayload(localRecord))

        // Listening Activity without repeat contrast must not submit anonymous replay payload
        val activityOnly = TrackHeatmapRecord(
            trackId = "dQw4w9WgXcQ",
            durationMs = 20_000L,
            totalPlayCount = 1,
            totalPlayedMs = 15_000L,
            segments = mapOf(
                0 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                1 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                2 to SegmentStat(listenCount = 1, playedMs = 5_000L),
            ),
        )
        assertNull(HeatmapProcessor.toAnonymousPayload(activityOnly))
    }

    @Test
    fun supportsPlaybackSpeedScaling() {
        val clock = FakeClock()
        val acc = InMemoryAccumulator(clock)
        val tracker = acc.tracker

        tracker.onPlaybackState("dQw4w9WgXcQ", isPlaying = true, positionMs = 0L, durationMs = 60_000L, speed = 1.5f)
        clock.advance(4_000L)
        // At 1.5x, 4s wall time produces 6s of audio progress
        tracker.onProgressTick("dQw4w9WgXcQ", positionMs = 6_000L, durationMs = 60_000L, speed = 1.5f)

        val rec = acc.currentRecord()
        assertNotNull(rec)
        assertEquals(6_000L, rec.totalPlayedMs)
        assertEquals(1, rec.segments[0]?.listenCount)
        assertEquals(5_000L, rec.segments[0]?.playedMs)
        assertEquals(1_000L, rec.segments[1]?.playedMs)
    }

    @Test
    fun newSongWithoutRecordHasNoReplayPeakOrFakeTimestamp() {
        val snap = HeatmapProcessor.buildSnapshot(null, 180_000L)
        assertEquals(HeatmapStage.HIDDEN, snap.stage)
        assertFalse(snap.hasReplayPeak)
        assertFalse(snap.hasSufficientData)
        assertEquals(-1, snap.peakSegmentIndex)
        assertEquals(0L, snap.peakPositionMs)
    }

    @Test
    fun listeningActivityDistinguishesFromGenuineReplayPeak() {
        val record = TrackHeatmapRecord(
            trackId = "newTrack123",
            durationMs = 120_000L,
            totalPlayCount = 1,
            totalPlayedMs = 30_000L,
            segments = mapOf(
                0 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                1 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                2 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                3 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                4 to SegmentStat(listenCount = 1, playedMs = 5_000L),
                5 to SegmentStat(listenCount = 1, playedMs = 5_000L),
            ),
        )
        val snap = HeatmapProcessor.buildSnapshot(record, 120_000L)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, snap.stage)
        assertTrue(snap.hasSufficientData)
        assertFalse(snap.hasReplayPeak)
        assertEquals(-1, snap.peakSegmentIndex)
        assertEquals(0L, snap.peakPositionMs)
    }

    @Test
    fun genuineReplayPeakPromotesStageAndCalculatesPeakPosition() {
        val record = TrackHeatmapRecord(
            trackId = "replayedTrack456",
            durationMs = 180_000L,
            totalPlayCount = 3,
            totalReplayEvents = 2,
            totalPlayedMs = 90_000L,
            segments = mapOf(
                0 to SegmentStat(listenCount = 2, replayCount = 0, playedMs = 10_000L),
                5 to SegmentStat(listenCount = 3, replayCount = 2, playedMs = 25_000L),
                6 to SegmentStat(listenCount = 3, replayCount = 2, playedMs = 25_000L),
            ),
        )
        val snap = HeatmapProcessor.buildSnapshot(record, 180_000L)
        assertEquals(HeatmapStage.MOST_REPLAYED, snap.stage)
        assertTrue(snap.hasReplayPeak)
        assertTrue(snap.hasSufficientData)
        assertTrue(snap.peakSegmentIndex in setOf(5, 6))
        assertTrue(snap.peakPositionMs > 0L)
    }
}
