package com.mixify.music.ui.player

import com.mixify.music.data.stats.HeatmapStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHeatmapUiHelperTest {

    @Test
    fun `downsampling preserves peak intensities on long tracks`() {
        val points = MutableList(300) { 0.2f }
        points[142] = 1.0f
        val downsampled = downsampleHeatmapPoints(points, maxPoints = 96)
        assertTrue(downsampled.size <= 96)
        assertEquals(1.0f, downsampled.maxOrNull() ?: 0f, 1e-4f)
    }

    @Test
    fun `curve coords stay bounded between topPad and baseline`() {
        val coords = buildHeatmapCurveCoords(
            points = listOf(0f, 0.25f, 1f, 0.5f, 0f),
            width = 300f,
            topPadPx = 10f,
            baselineY = 60f,
        )
        assertEquals(7, coords.size)
        assertEquals(0f, coords.first().x, 1e-3f)
        assertEquals(300f, coords.last().x, 1e-3f)
        for (pt in coords) {
            assertTrue(pt.y in 10f..60f)
        }
        val yAtPeak = evaluateCurveYAtFraction(coords, width = 300f, fraction = 0.5f)
        assertEquals(10f, yAtPeak, 1e-2f)
    }

    @Test
    fun `monotone cubic control points stay inside curve vertical bounds`() {
        val coords = buildHeatmapCurveCoords(
            points = listOf(0.0f, 0.95f, 0.1f, 1.0f, 0.0f),
            width = 200f,
            topPadPx = 8f,
            baselineY = 48f,
        )
        val segments = computeMonotoneCubicSegments(coords)
        assertEquals(coords.size - 1, segments.size)
        for (seg in segments) {
            assertTrue("c1y=${seg.c1y} out of bounds", seg.c1y in 7.99f..48.01f)
            assertTrue("c2y=${seg.c2y} out of bounds", seg.c2y in 7.99f..48.01f)
            assertTrue("endY=${seg.endY} out of bounds", seg.endY in 7.99f..48.01f)
        }
    }

    @Test
    fun `stage amplitude scales distinguish listening activity from most replayed`() {
        val hiddenScale = stageAmplitudeScale(HeatmapStage.HIDDEN)
        val activityScale = stageAmplitudeScale(HeatmapStage.LISTENING_ACTIVITY)
        val replayScale = stageAmplitudeScale(HeatmapStage.MOST_REPLAYED)
        assertEquals(0f, hiddenScale, 1e-4f)
        assertTrue(activityScale > 0f && activityScale < replayScale)
        assertEquals(1f, replayScale, 1e-4f)
    }

    @Test
    fun `interpolate heatmap points transitions smoothly across updates`() {
        val start = listOf(0.2f, 0.4f, 0.0f)
        val end = listOf(0.2f, 0.8f, 0.6f)
        assertEquals(start, interpolateHeatmapPoints(start, end, 0f))
        assertEquals(end, interpolateHeatmapPoints(start, end, 1f))
        val mid = interpolateHeatmapPoints(start, end, 0.5f)
        assertEquals(0.2f, mid[0], 1e-4f)
        assertEquals(0.6f, mid[1], 1e-4f)
        assertEquals(0.3f, mid[2], 1e-4f)

        // Mismatched sizes (track switch) snap immediately to target
        val otherTrack = listOf(0.1f, 0.9f)
        assertEquals(otherTrack, interpolateHeatmapPoints(start, otherTrack, 0.5f))
    }

    @Test
    fun `peak seek clamping respects end guard`() {
        assertEquals(178_500L, clampPeakSeekTarget(179_500L, durationMs = 180_000L, endGuardMs = 1_500L))
        assertEquals(45_000L, clampPeakSeekTarget(45_000L, durationMs = 180_000L))
        assertEquals(0L, clampPeakSeekTarget(-500L, durationMs = 180_000L))
    }

    @Test
    fun `formats timestamps cleanly`() {
        assertEquals("0:00", formatHeatmapTime(0L))
        assertEquals("0:05", formatHeatmapTime(5_000L))
        assertEquals("1:24", formatHeatmapTime(84_000L))
    }
}
