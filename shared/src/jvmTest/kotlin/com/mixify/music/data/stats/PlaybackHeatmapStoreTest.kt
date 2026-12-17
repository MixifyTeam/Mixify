package com.mixify.music.data.stats

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackHeatmapStoreTest {

    private val tempDirs = mutableListOf<File>()

    private fun newTempDir(): File =
        Files.createTempDirectory("mixify_heatmap_test_").toFile().also { tempDirs.add(it) }

    @AfterTest
    fun tearDown() {
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    @Test
    fun persistsAndReloadsAcrossRepositoryInstances() = runBlocking {
        val dir = newTempDir()
        val repo1 = PlaybackHeatmapRepository(directoryOf = { dir })
        repo1.recordPlaybackDelta(
            trackId = "track_alpha_1",
            durationMs = 30_000L,
            segmentMsDeltas = mapOf(0 to 5_000L, 1 to 5_000L, 2 to 5_000L),
            segmentListenHits = setOf(0, 1, 2),
            segmentReplayHits = emptySet(),
            newPlaySession = true,
            replayEvents = 0,
        )
        repo1.recordPlaybackDelta(
            trackId = "track_alpha_1",
            durationMs = 30_000L,
            segmentMsDeltas = mapOf(2 to 5_000L),
            segmentListenHits = setOf(2),
            segmentReplayHits = setOf(2),
            newPlaySession = false,
            replayEvents = 1,
        )
        repo1.flushNow()

        val repo2 = PlaybackHeatmapRepository(directoryOf = { dir })
        val loaded = repo2.getRecord("track_alpha_1")
        assertNotNull(loaded)
        assertEquals(20_000L, loaded.totalPlayedMs)
        assertEquals(1, loaded.totalPlayCount)
        assertEquals(1, loaded.totalReplayEvents)
        assertEquals(2, loaded.segments[2]?.listenCount)
        assertEquals(1, loaded.segments[2]?.replayCount)

        val snapshot = repo2.observe("track_alpha_1", 30_000L).first()
        assertEquals(HeatmapStage.MOST_REPLAYED, snapshot.stage)
        assertTrue(snapshot.hasSufficientData)
        assertTrue(snapshot.hasReplayPeak)
        assertEquals(2, snapshot.peakSegmentIndex)
    }

    @Test
    fun emitsProgressivelyDuringNormalPlaybackAndPromotesOnRepeat() = runBlocking {
        val dir = newTempDir()
        val repo = PlaybackHeatmapRepository(directoryOf = { dir })
        val emissions = mutableListOf<TrackHeatmapSnapshot>()
        var nowMs = 5_000_000L
        val tracker = PlaybackSegmentTracker(
            clockMs = { nowMs },
            onCommit = { id, dur, deltas, listens, replays, newSession, replayEvents ->
                repo.recordPlaybackDelta(id, dur, deltas, listens, replays, newSession, replayEvents)
            },
        )

        val collector = launch(Dispatchers.Default) {
            repo.observe("reactive_track", 40_000L)
                .take(4)
                .collect { emissions.add(it) }
        }

        // Wait briefly for initial HIDDEN emission before driving ticks
        withTimeout(3_000L) {
            while (emissions.isEmpty()) kotlinx.coroutines.delay(15L)
        }
        assertEquals(HeatmapStage.HIDDEN, emissions.first().stage)

        // Normal playback ticks: 0s -> 5s (still hidden), 5s -> 10s (LISTENING_ACTIVITY!), 10s -> 15s (grows)
        tracker.onPlaybackState("reactive_track", isPlaying = true, positionMs = 0L, durationMs = 40_000L)
        nowMs += 5_000L
        tracker.onProgressTick("reactive_track", positionMs = 5_000L, durationMs = 40_000L)
        nowMs += 5_000L
        tracker.onProgressTick("reactive_track", positionMs = 10_000L, durationMs = 40_000L)
        nowMs += 5_000L
        tracker.onProgressTick("reactive_track", positionMs = 15_000L, durationMs = 40_000L)

        // Single rewind onto 5s..10s (segment 1) promotes reactively to MOST_REPLAYED
        tracker.onSeek("reactive_track", oldPositionMs = 15_000L, newPositionMs = 5_000L, durationMs = 40_000L, isPlaying = true)
        nowMs += 5_000L
        tracker.onProgressTick("reactive_track", positionMs = 10_000L, durationMs = 40_000L)

        withTimeout(3_000L) { collector.join() }
        repo.flushNow()

        assertEquals(4, emissions.size)
        assertEquals(HeatmapStage.HIDDEN, emissions[0].stage)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, emissions[1].stage)
        assertEquals(HeatmapStage.LISTENING_ACTIVITY, emissions[2].stage)
        assertTrue(emissions[2].points[2] > emissions[1].points[2])
        assertEquals(HeatmapStage.MOST_REPLAYED, emissions[3].stage)
        assertEquals(1, emissions[3].peakSegmentIndex)
    }

    @Test
    fun crossSessionSavedHistoryPromotesWithoutSeeking() = runBlocking {
        val dir = newTempDir()
        var clock = 10_000L
        val repoSession1 = PlaybackHeatmapRepository(directoryOf = { dir }, clockMs = { clock })
        val tracker1 = PlaybackSegmentTracker(
            clockMs = { clock },
            onCommit = { id, dur, deltas, listens, replays, newSession, replayEvents ->
                repoSession1.recordPlaybackDelta(id, dur, deltas, listens, replays, newSession, replayEvents)
            },
        )

        // Session 1: normal playback of whole 30s track without seeking
        tracker1.onPlaybackState("cross_session_track", isPlaying = true, positionMs = 0L, durationMs = 30_000L)
        for (sec in 5..30 step 5) {
            clock += 5_000L
            tracker1.onProgressTick("cross_session_track", positionMs = sec * 1_000L, durationMs = 30_000L)
        }
        tracker1.onTrackEnded("cross_session_track", 30_000L)
        repoSession1.flushNow()

        // Session 2 (fresh repository & tracker): user opens track and listens 0..15s normally
        val repoSession2 = PlaybackHeatmapRepository(directoryOf = { dir }, clockMs = { clock })
        val tracker2 = PlaybackSegmentTracker(
            clockMs = { clock },
            onCommit = { id, dur, deltas, listens, replays, newSession, replayEvents ->
                repoSession2.recordPlaybackDelta(id, dur, deltas, listens, replays, newSession, replayEvents)
            },
        )
        tracker2.onPlaybackState("cross_session_track", isPlaying = true, positionMs = 0L, durationMs = 30_000L)
        for (sec in 5..15 step 5) {
            clock += 5_000L
            tracker2.onProgressTick("cross_session_track", positionMs = sec * 1_000L, durationMs = 30_000L)
        }
        repoSession2.flushNow()

        val snap = repoSession2.observe("cross_session_track", 30_000L).first()
        assertEquals(HeatmapStage.MOST_REPLAYED, snap.stage)
        assertTrue(snap.hasReplayPeak)
        assertTrue(snap.peakSegmentIndex in 0..2)
        assertEquals(2, snap.totalPlayCount)
    }

    @Test
    fun recoversGracefullyFromCorruptDiskFile() = runBlocking {
        val dir = newTempDir()
        val repo = PlaybackHeatmapRepository(directoryOf = { dir })
        repo.recordPlaybackDelta(
            trackId = "corrupt_id",
            durationMs = 25_000L,
            segmentMsDeltas = mapOf(0 to 5_000L),
            segmentListenHits = setOf(0),
            segmentReplayHits = emptySet(),
            newPlaySession = true,
            replayEvents = 0,
        )
        repo.flushNow()

        val heatmapDir = File(dir, "playback_heatmap")
        val jsonFile = heatmapDir.listFiles()?.first { it.name.endsWith(".json") }
        assertNotNull(jsonFile)
        jsonFile.writeText("{not valid json")

        repo.clearMemoryCache()
        assertNull(repo.getRecord("corrupt_id"))
        assertFalse(jsonFile.exists())
    }

    @Test
    fun blendsWithFutureGlobalSourceWhenProvided() = runBlocking {
        val dir = newTempDir()
        val globalSource = object : GlobalHeatmapSource {
            override suspend fun fetchGlobalHeatmap(trackId: String, durationMs: Long): GlobalHeatmapData =
                GlobalHeatmapData(
                    trackId = trackId,
                    normalizedPoints = listOf(0.1f, 0.2f, 0.95f, 0.3f),
                    sampleCount = 250L,
                )
        }
        val repo = PlaybackHeatmapRepository(directoryOf = { dir }, globalSource = globalSource)
        val snapshot = repo.observe("dQw4w9WgXcQ", 20_000L).first { it.hasSufficientData }
        assertEquals(HeatmapDataSource.GLOBAL, snapshot.source)
        assertEquals(HeatmapStage.MOST_REPLAYED, snapshot.stage)
        assertEquals(2, snapshot.peakSegmentIndex)
        assertEquals(10_000L, snapshot.peakPositionMs)
    }

    @Test
    fun serializesTrackRecordRoundTrip() {
        val record = TrackHeatmapRecord(
            trackId = "dQw4w9WgXcQ",
            durationMs = 45_000L,
            totalPlayCount = 3,
            totalReplayEvents = 2,
            totalPlayedMs = 95_000L,
            segments = mapOf(1 to SegmentStat(listenCount = 3, replayCount = 2, playedMs = 15_000L)),
        )
        val encoded = Json.encodeToString(record)
        val decoded = Json.decodeFromString<TrackHeatmapRecord>(encoded)
        assertEquals(record, decoded)
    }
}
