package com.mixify.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mixify.music.data.stats.HEATMAP_SEGMENT_DURATION_MS
import com.mixify.music.data.stats.HeatmapStage
import com.mixify.music.data.stats.TrackHeatmapSnapshot
import com.mixify.music.sharedui.resources.Res
import com.mixify.music.sharedui.resources.jump_to_most_replayed
import com.mixify.music.sharedui.resources.listening_activity
import com.mixify.music.sharedui.resources.listening_activity_accessibility
import com.mixify.music.sharedui.resources.most_replayed_at
import com.mixify.music.sharedui.resources.playback_heatmap_accessibility
import com.mixify.music.ui.haptics.Haptic
import com.mixify.music.ui.haptics.rememberHaptics
import org.jetbrains.compose.resources.stringResource
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

private const val MAX_DISPLAY_CONTROL_POINTS = 96
private const val HEATMAP_ANIM_MS = 320
private const val HEATMAP_MORPH_MS = 260
private const val PEAK_PROXIMITY_THRESHOLD = 0.03f
private const val END_SEEK_GUARD_MS = 1_500L
private const val LISTENING_ACTIVITY_AMPLITUDE_SCALE = 0.56f

internal data class HeatmapCurvePoint(val x: Float, val y: Float)

internal data class HeatmapCubicSegment(
    val c1x: Float,
    val c1y: Float,
    val c2x: Float,
    val c2y: Float,
    val endX: Float,
    val endY: Float,
)

internal fun stageAmplitudeScale(stage: HeatmapStage): Float = when (stage) {
    HeatmapStage.HIDDEN -> 0f
    HeatmapStage.LISTENING_ACTIVITY -> LISTENING_ACTIVITY_AMPLITUDE_SCALE
    HeatmapStage.MOST_REPLAYED -> 1f
}

internal fun interpolateHeatmapPoints(
    from: List<Float>,
    to: List<Float>,
    fraction: Float,
): List<Float> {
    if (to.isEmpty()) return emptyList()
    if (from.size != to.size || fraction >= 1f) return to.map { it.coerceIn(0f, 1f) }
    if (fraction <= 0f) return from.map { it.coerceIn(0f, 1f) }
    val clamped = fraction.coerceIn(0f, 1f)
    return List(to.size) { i ->
        val start = from[i].coerceIn(0f, 1f)
        val end = to[i].coerceIn(0f, 1f)
        (start + (end - start) * clamped).coerceIn(0f, 1f)
    }
}

/**
 * Downsamples long tracks/mixes to at most [maxPoints] visual vertices while
 * preserving local maxima so replay peaks are never flattened away.
 */
internal fun downsampleHeatmapPoints(
    points: List<Float>,
    maxPoints: Int = MAX_DISPLAY_CONTROL_POINTS,
): List<Float> {
    if (points.size <= maxPoints || maxPoints <= 0) return points
    val step = ceil(points.size.toDouble() / maxPoints.toDouble()).toInt().coerceAtLeast(1)
    val result = ArrayList<Float>(maxPoints)
    var index = 0
    while (index < points.size) {
        val end = (index + step).coerceAtMost(points.size)
        var peak = 0f
        for (i in index until end) {
            val v = points[i].coerceIn(0f, 1f)
            if (v > peak) peak = v
        }
        result.add(peak)
        index = end
    }
    return result
}

/**
 * Converts normalized intensities (0f..1f) into canvas-space anchor points across
 * `[0f..width]`, anchoring both edges smoothly onto `[topPadPx..baselineY]`.
 */
internal fun buildHeatmapCurveCoords(
    points: List<Float>,
    width: Float,
    topPadPx: Float,
    baselineY: Float,
): List<HeatmapCurvePoint> {
    if (points.isEmpty() || width <= 0f || baselineY <= topPadPx) return emptyList()
    val usableHeight = baselineY - topPadPx
    fun yFor(value: Float): Float = baselineY - value.coerceIn(0f, 1f) * usableHeight

    val coords = ArrayList<HeatmapCurvePoint>(points.size + 2)
    coords.add(HeatmapCurvePoint(0f, yFor(points.first() * 0.65f)))
    val count = points.size
    for (i in 0 until count) {
        val centerX = ((i + 0.5f) / count.toFloat()) * width
        coords.add(HeatmapCurvePoint(centerX, yFor(points[i])))
    }
    coords.add(HeatmapCurvePoint(width, yFor(points.last() * 0.65f)))
    return coords
}

/**
 * Computes Fritsch-Carlson monotone cubic Bezier segments for [coords] so the
 * resulting curve is smooth everywhere and guaranteed never to overshoot past
 * the baseline or ceiling.
 */
internal fun computeMonotoneCubicSegments(coords: List<HeatmapCurvePoint>): List<HeatmapCubicSegment> {
    val n = coords.size
    if (n < 2) return emptyList()

    val d = FloatArray(n - 1)
    for (i in 0 until n - 1) {
        val dx = (coords[i + 1].x - coords[i].x).coerceAtLeast(1e-3f)
        d[i] = (coords[i + 1].y - coords[i].y) / dx
    }

    val m = FloatArray(n)
    m[0] = d[0]
    m[n - 1] = d[n - 2]
    for (i in 1 until n - 1) {
        m[i] = if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) * 0.5f
    }

    // Fritsch-Carlson monotonicity clamp prevents ringing/undershoot on steep peaks.
    for (i in 0 until n - 1) {
        if (abs(d[i]) < 1e-5f) {
            m[i] = 0f
            m[i + 1] = 0f
        } else {
            val alpha = m[i] / d[i]
            val beta = m[i + 1] / d[i]
            val hypotSq = alpha * alpha + beta * beta
            if (hypotSq > 9f) {
                val tau = 3f / sqrt(hypotSq)
                m[i] = tau * alpha * d[i]
                m[i + 1] = tau * beta * d[i]
            }
        }
    }

    val segments = ArrayList<HeatmapCubicSegment>(n - 1)
    for (i in 0 until n - 1) {
        val p0 = coords[i]
        val p1 = coords[i + 1]
        val dx = (p1.x - p0.x) / 3f
        segments.add(
            HeatmapCubicSegment(
                c1x = p0.x + dx,
                c1y = p0.y + m[i] * dx,
                c2x = p1.x - dx,
                c2y = p1.y - m[i + 1] * dx,
                endX = p1.x,
                endY = p1.y,
            ),
        )
    }
    return segments
}

internal fun buildMonotoneCubicPath(
    coords: List<HeatmapCurvePoint>,
    baselineY: Float,
    strokeOut: Path,
    fillOut: Path,
) {
    strokeOut.reset()
    fillOut.reset()
    if (coords.size < 2) return
    val segments = computeMonotoneCubicSegments(coords)

    strokeOut.moveTo(coords[0].x, coords[0].y)
    fillOut.moveTo(coords[0].x, baselineY)
    fillOut.lineTo(coords[0].x, coords[0].y)

    for (seg in segments) {
        strokeOut.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
        fillOut.cubicTo(seg.c1x, seg.c1y, seg.c2x, seg.c2y, seg.endX, seg.endY)
    }

    fillOut.lineTo(coords.last().x, baselineY)
    fillOut.close()
}

internal fun evaluateCurveYAtFraction(
    coords: List<HeatmapCurvePoint>,
    width: Float,
    fraction: Float,
): Float {
    if (coords.isEmpty()) return 0f
    val targetX = fraction.coerceIn(0f, 1f) * width
    if (targetX <= coords.first().x) return coords.first().y
    if (targetX >= coords.last().x) return coords.last().y
    for (i in 0 until coords.lastIndex) {
        val a = coords[i]
        val b = coords[i + 1]
        if (targetX in a.x..b.x) {
            val span = (b.x - a.x).coerceAtLeast(1e-3f)
            val t = ((targetX - a.x) / span).coerceIn(0f, 1f)
            return a.y + (b.y - a.y) * t
        }
    }
    return coords.last().y
}

internal fun clampPeakSeekTarget(
    peakPositionMs: Long,
    durationMs: Long,
    endGuardMs: Long = END_SEEK_GUARD_MS,
): Long {
    if (durationMs <= 0L) return peakPositionMs.coerceAtLeast(0L)
    val maxSafe = (durationMs - endGuardMs).coerceAtLeast(0L)
    return peakPositionMs.coerceIn(0L, maxSafe)
}

internal fun formatHeatmapTime(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val minutes = TimeUnit.MILLISECONDS.toMinutes(ms)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(Locale.ROOT, minutes, seconds)
}

/**
 * Observes the smoothed playback heatmap for [trackId], collecting from
 * [PlayerHost.observeTrackHeatmap] only while enabled and applicable.
 */
@Composable
internal fun rememberTrackHeatmap(
    trackId: String,
    durationMs: Long,
    enabled: Boolean,
): State<TrackHeatmapSnapshot?> = produceState<TrackHeatmapSnapshot?>(
    initialValue = null,
    key1 = trackId,
    key2 = durationMs,
    key3 = enabled,
) {
    if (!enabled || trackId.isBlank() || durationMs < HEATMAP_SEGMENT_DURATION_MS) {
        value = null
        return@produceState
    }
    PlayerPlatform.host.observeTrackHeatmap(trackId, durationMs).collect { snapshot ->
        value = snapshot
    }
}

private sealed interface HeatmapHeaderState {
    data object Hidden : HeatmapHeaderState
    data object ListeningActivity : HeatmapHeaderState
    data class MostReplayed(val peakPositionMs: Long) : HeatmapHeaderState
}

/**
 * Progressive playback visualization and YouTube-inspired "Most Replayed"
 * heatmap positioned directly above [ThinSlider].
 *
 * Shows a subtle [HeatmapStage.LISTENING_ACTIVITY] wave as real listening accumulates
 * during normal playback, then upgrades smoothly into [HeatmapStage.MOST_REPLAYED]
 * with a highlighted peak crest and optional quick jump pill once genuine repeat
 * listening is recorded.
 *
 * Reads the live playhead [shown] strictly inside the draw phase so progress
 * ticks never trigger recompositions.
 */
@Composable
internal fun PlaybackHeatmapSection(
    trackId: String,
    durationMs: Long,
    shown: () -> Float,
    scrubbing: Boolean,
    hiddenByOverlay: Boolean,
    controlsLocked: Boolean,
    compact: Boolean,
    reduceAnimation: Boolean,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onJumpToMs: (Long) -> Unit,
    onBlockedControl: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val showHeatmap by PlayerSettings.showPlaybackHeatmap.collectAsStateWithLifecycle()
    val showJumpButton by PlayerSettings.showJumpToMostReplayed.collectAsStateWithLifecycle()
    val snapshot by rememberTrackHeatmap(
        trackId = trackId,
        durationMs = durationMs,
        enabled = showHeatmap,
    )

    val activeSnapshot = snapshot?.takeIf {
        showHeatmap &&
            !hiddenByOverlay &&
            it.stage == HeatmapStage.MOST_REPLAYED &&
            it.hasReplayPeak &&
            it.peakPositionMs > 0L
    }
    val visible = activeSnapshot != null

    val animDuration = if (reduceAnimation) 1 else HEATMAP_ANIM_MS

    AnimatedVisibility(
        visible = visible,
        modifier = modifier.fillMaxWidth(),
        enter = fadeIn(tween(animDuration, easing = FastOutSlowInEasing)) +
            expandVertically(tween(animDuration, easing = FastOutSlowInEasing), expandFrom = Alignment.Bottom),
        exit = fadeOut(tween(animDuration, easing = FastOutSlowInEasing)) +
            shrinkVertically(tween(animDuration, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Bottom),
    ) {
        val current = activeSnapshot ?: return@AnimatedVisibility
        val haptics = rememberHaptics()
        val tint = LocalPlayerTint.current

        val headerState: HeatmapHeaderState = when {
            scrubbing -> HeatmapHeaderState.Hidden
            showJumpButton && !controlsLocked && current.hasReplayPeak && current.peakPositionMs > 0L ->
                HeatmapHeaderState.MostReplayed(current.peakPositionMs)
            else -> HeatmapHeaderState.Hidden
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            AnimatedVisibility(
                visible = headerState != HeatmapHeaderState.Hidden,
                enter = fadeIn(tween(if (reduceAnimation) 1 else 220, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(if (reduceAnimation) 1 else 160, easing = FastOutSlowInEasing)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = if (compact) 2.dp else 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    AnimatedContent(
                        targetState = headerState,
                        transitionSpec = {
                            val d = if (reduceAnimation) 1 else 200
                            fadeIn(tween(d, easing = FastOutSlowInEasing)) togetherWith
                                fadeOut(tween(d / 2, easing = FastOutSlowInEasing))
                        },
                        label = "heatmap_header_stage",
                    ) { state ->
                        when (state) {
                            is HeatmapHeaderState.MostReplayed -> JumpToMostReplayedPill(
                                peakPositionMs = state.peakPositionMs,
                                tint = tint,
                                compact = compact,
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onJumpToMs(clampPeakSeekTarget(state.peakPositionMs, durationMs))
                                },
                            )
                            else -> Box(Modifier.size(0.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningActivityLabel(tint: Color) {
    Row(
        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(5.dp)
                .background(tint.copy(alpha = 0.45f), CircleShape),
        )
        Text(
            text = stringResource(Res.string.listening_activity),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Normal,
            ),
            color = tint.copy(alpha = 0.54f),
            maxLines = 1,
        )
    }
}

@Composable
private fun JumpToMostReplayedPill(
    peakPositionMs: Long,
    tint: Color,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val timeFormatted = formatHeatmapTime(peakPositionMs)
    val label = stringResource(Res.string.most_replayed_at, timeFormatted)
    val a11yLabel = stringResource(Res.string.jump_to_most_replayed)
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(tint.copy(alpha = 0.16f))
            .border(width = 0.8.dp, color = tint.copy(alpha = 0.35f), shape = shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                contentDescription = "$a11yLabel ($label)"
            }
            .padding(
                horizontal = if (compact) 9.dp else 11.dp,
                vertical = if (compact) 3.5.dp else 4.5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(tint.copy(alpha = 0.95f), CircleShape),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = if (compact) 11.sp else 11.5.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = tint.copy(alpha = 0.95f),
            maxLines = 1,
        )
    }
}

@Composable
private fun PlaybackHeatmapGraph(
    snapshot: TrackHeatmapSnapshot,
    shown: () -> Float,
    tint: Color,
    scrubbing: Boolean,
    controlsLocked: Boolean,
    compact: Boolean,
    reduceAnimation: Boolean,
    onDraggingChanged: (Boolean) -> Unit,
    onScrub: (Float) -> Unit,
    onScrubFinished: () -> Unit,
    onBlockedControl: () -> Unit,
) {
    val isReplayStage = snapshot.hasReplayPeak
    val a11yDescription = stringResource(
        if (isReplayStage) Res.string.playback_heatmap_accessibility
        else Res.string.listening_activity_accessibility,
    )
    val targetPoints = remember(snapshot.points, snapshot.stage) {
        val scale = stageAmplitudeScale(snapshot.stage)
        downsampleHeatmapPoints(snapshot.points, MAX_DISPLAY_CONTROL_POINTS)
            .map { (it * scale).coerceIn(0f, 1f) }
    }

    var fromPoints by remember(snapshot.trackId) { mutableStateOf(targetPoints) }
    var activeTarget by remember(snapshot.trackId) { mutableStateOf(targetPoints) }
    val morphProgress = remember(snapshot.trackId) { Animatable(1f) }

    LaunchedEffect(targetPoints, reduceAnimation) {
        if (targetPoints == activeTarget) return@LaunchedEffect
        if (reduceAnimation || activeTarget.size != targetPoints.size) {
            fromPoints = targetPoints
            activeTarget = targetPoints
            morphProgress.snapTo(1f)
        } else {
            fromPoints = interpolateHeatmapPoints(fromPoints, activeTarget, morphProgress.value)
            activeTarget = targetPoints
            morphProgress.snapTo(0f)
            morphProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = HEATMAP_MORPH_MS, easing = FastOutSlowInEasing),
            )
            fromPoints = activeTarget
        }
    }

    val displayPoints = interpolateHeatmapPoints(fromPoints, activeTarget, morphProgress.value)
    val graphHeight = if (compact) 20.dp else 26.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(graphHeight)
            .semantics { contentDescription = a11yDescription }
            .pointerInput(controlsLocked) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (controlsLocked) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!pointer.pressed) {
                                pointer.consume()
                                break
                            }
                        }
                        onBlockedControl()
                        return@awaitEachGesture
                    }

                    onDraggingChanged(true)
                    onScrub((down.position.x / size.width).coerceIn(0f, 1f))

                    while (true) {
                        val event = awaitPointerEvent()
                        val pointer = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!pointer.pressed) {
                            pointer.consume()
                            break
                        }
                        if (pointer.positionChanged()) {
                            onScrub((pointer.position.x / size.width).coerceIn(0f, 1f))
                            pointer.consume()
                        }
                    }

                    onDraggingChanged(false)
                    onScrubFinished()
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val topPad = 5.dp.toPx()
                    val baselineY = size.height
                    val coords = buildHeatmapCurveCoords(
                        points = displayPoints,
                        width = size.width,
                        topPadPx = topPad,
                        baselineY = baselineY,
                    )
                    val strokePath = Path()
                    val fillPath = Path()
                    buildMonotoneCubicPath(coords, baselineY, strokePath, fillPath)

                    val playedFillTopAlpha = if (isReplayStage) 0.42f else 0.24f
                    val playedFillBottomAlpha = if (isReplayStage) 0.05f else 0.03f
                    val unplayedFillTopAlpha = if (isReplayStage) 0.20f else 0.11f
                    val unplayedFillBottomAlpha = if (isReplayStage) 0.025f else 0.015f
                    val playedStrokeAlpha = if (isReplayStage) 0.90f else 0.58f
                    val unplayedStrokeAlpha = if (isReplayStage) 0.42f else 0.28f

                    val playedFillBrush = Brush.verticalGradient(
                        colors = listOf(tint.copy(alpha = playedFillTopAlpha), tint.copy(alpha = playedFillBottomAlpha)),
                        startY = topPad,
                        endY = baselineY,
                    )
                    val unplayedFillBrush = Brush.verticalGradient(
                        colors = listOf(tint.copy(alpha = unplayedFillTopAlpha), tint.copy(alpha = unplayedFillBottomAlpha)),
                        startY = topPad,
                        endY = baselineY,
                    )
                    val playedStroke = Stroke(
                        width = (if (isReplayStage) 1.6.dp else 1.25.dp).toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )
                    val unplayedStroke = Stroke(
                        width = (if (isReplayStage) 1.25.dp else 1.0.dp).toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    )

                    val peakX = (snapshot.peakFraction.coerceIn(0f, 1f) * size.width)
                        .coerceIn(4.dp.toPx(), (size.width - 4.dp.toPx()).coerceAtLeast(4.dp.toPx()))
                    val peakY = evaluateCurveYAtFraction(coords, size.width, snapshot.peakFraction)
                        .coerceIn(topPad, baselineY)
                    val glowRadius = 11.dp.toPx()
                    val peakGlowBrush = Brush.radialGradient(
                        colors = listOf(tint.copy(alpha = 0.42f), Color.Transparent),
                        center = Offset(peakX, peakY),
                        radius = glowRadius,
                    )

                    onDrawBehind {
                        if (coords.size < 2) return@onDrawBehind
                        val currentFraction = shown().coerceIn(0f, 1f)
                        val playheadX = currentFraction * size.width

                        if (playheadX > 0f) {
                            clipRect(left = 0f, top = 0f, right = playheadX, bottom = baselineY) {
                                drawPath(fillPath, brush = playedFillBrush)
                                drawPath(
                                    path = strokePath,
                                    color = tint.copy(alpha = playedStrokeAlpha),
                                    style = playedStroke,
                                )
                            }
                        }

                        if (playheadX < size.width) {
                            clipRect(left = playheadX, top = 0f, right = size.width, bottom = baselineY) {
                                drawPath(fillPath, brush = unplayedFillBrush)
                                drawPath(
                                    path = strokePath,
                                    color = tint.copy(alpha = unplayedStrokeAlpha),
                                    style = unplayedStroke,
                                )
                            }
                        }

                        if (isReplayStage) {
                            // Highlight the most replayed segment crest + subtle drop-line to the seekbar.
                            drawCircle(
                                brush = peakGlowBrush,
                                radius = glowRadius,
                                center = Offset(peakX, peakY),
                            )
                            drawLine(
                                color = tint.copy(alpha = 0.32f),
                                start = Offset(peakX, peakY + 3.dp.toPx()),
                                end = Offset(peakX, baselineY),
                                strokeWidth = 1.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                            val nearPeak = abs(currentFraction - snapshot.peakFraction) <= PEAK_PROXIMITY_THRESHOLD
                            val crestRadius = if (nearPeak) 4.0.dp.toPx() else 3.0.dp.toPx()
                            drawCircle(
                                color = tint.copy(alpha = 0.96f),
                                radius = crestRadius,
                                center = Offset(peakX, peakY),
                            )
                            drawCircle(
                                color = tint.copy(alpha = 0.34f),
                                radius = crestRadius + 2.dp.toPx(),
                                center = Offset(peakX, peakY),
                                style = Stroke(width = 1.dp.toPx()),
                            )
                        }

                        if (scrubbing) {
                            val clampedX = playheadX.coerceIn(1.dp.toPx(), (size.width - 1.dp.toPx()).coerceAtLeast(1.dp.toPx()))
                            drawLine(
                                color = tint.copy(alpha = 0.72f),
                                start = Offset(clampedX, topPad),
                                end = Offset(clampedX, baselineY),
                                strokeWidth = 1.2.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                },
        )
    }
}
