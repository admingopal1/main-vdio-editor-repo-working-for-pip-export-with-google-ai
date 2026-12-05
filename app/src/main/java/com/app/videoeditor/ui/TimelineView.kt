package com.app.videoeditor.ui

import android.graphics.Paint as NativePaint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.app.videoeditor.AudioTrack
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.PipClip
import com.app.videoeditor.TextLayer
import com.app.videoeditor.Tool
import com.app.videoeditor.TransitionType
import com.app.videoeditor.VolumePoint
import com.app.videoeditor.fmt
import com.app.videoeditor.ui.theme.LocalStudioColors
import com.app.videoeditor.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs

private val RULER_HEIGHT = 22.dp
private val MAIN_TRACK_HEIGHT = 60.dp
private val PIP_TRACK_HEIGHT = 36.dp
private val TEXT_LANE_ROW_HEIGHT = 26.dp
private val AUDIO_TRACK_HEIGHT = 34.dp
private val TRACK_ROW_GAP = 6.dp
private val GUTTER_WIDTH = 54.dp

/**
 * Obsidian Frame multi-track magnetic timeline:
 * - Row-aligned pinned left track header gutter (never overlaps clips)
 * - 2-finger pinch-to-zoom timeline scaling with live zoom indicator pill
 * - Isolated PlaybackClock leaf playhead & scroll synchronization (0 tile recompositions during playback)
 * - Viewport-culled filmstrip & waveform rendering for smooth scrolling on long projects
 * - Direct-manipulation left/right trim handles on Main Video, PiP, Text, and Audio lanes
 * - Live volume automation curve overlay on Audio tracks
 */
@Composable
fun TimelineView(
    vm: EditorViewModel,
    dpPerSec: Float,
    onZoomChange: (Float) -> Unit = {},
    multiSelectMode: Boolean = false,
    maxHeight: Dp = 240.dp,
    tick: () -> Unit,
    onAdd: () -> Unit,
    onAddPip: (() -> Unit)? = null,
    openTool: (Tool) -> Unit
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val verticalScroll = rememberScrollState()
    var expected by remember { mutableIntStateOf(-1) }
    var trimming by remember { mutableStateOf(false) }
    var selectedAudioId by remember { mutableStateOf<Long?>(null) }
    var pinchingZoom by remember { mutableStateOf(false) }

    val junctionWidthDp = 22f
    val widths = vm.clips.map { maxOf((it.outputMs / 1000f) * dpPerSec, 64f) }
    val starts = ArrayList<Float>().also { l ->
        var x = 0f
        widths.forEachIndexed { idx, w ->
            l.add(x)
            x += w + if (idx < widths.lastIndex) junctionWidthDp else 4f
        }
    }
    val totalDp = if (widths.isEmpty()) 0f else starts.last() + widths.last()

    val clipsNow by rememberUpdatedState(vm.clips)
    val widthsNow by rememberUpdatedState(widths)
    val startsNow by rememberUpdatedState(starts)
    val dpPerSecNow by rememberUpdatedState(dpPerSec)
    val onZoomChangeNow by rememberUpdatedState(onZoomChange)

    // Auto-hide zoom indicator pill shortly after pinch settles
    LaunchedEffect(pinchingZoom, dpPerSec) {
        if (pinchingZoom) {
            delay(900L)
            pinchingZoom = false
        }
    }

    // Isolated leaf scroll synchronizer (reads vm.playbackClock without recomposing TimelineView)
    TimelinePlayheadSync(
        vm = vm,
        scroll = scroll,
        starts = starts,
        widths = widths,
        trimming = trimming,
        onExpected = { expected = it }
    )

    // User horizontal scrub -> seeks active clip cleanly
    LaunchedEffect(Unit) {
        snapshotFlow { scroll.value to scroll.isScrollInProgress }.collect { (v, inProgress) ->
            if (!inProgress || abs(v - expected) <= 2) return@collect
            val cl = clipsNow
            if (cl.isEmpty()) return@collect
            val offDp = with(density) { v.toDp().value }
            val idx = startsNow.indexOfLast { it <= offDp }.coerceAtLeast(0)
            val frac = ((offDp - startsNow[idx]) / widthsNow[idx].coerceAtLeast(1f)).coerceIn(0f, 1f)
            val targetClip = cl[idx]
            val span = if (targetClip.isImage) targetClip.outputMs else targetClip.trimmedMs
            vm.scrubTo(targetClip, (frac * span).toLong())
        }
    }

    val sortedPips = remember(vm.pipClips) { vm.pipClips.sortedByDescending { it.zIndex } }
    val hasTextLayers = remember(vm.clips) { vm.clips.any { it.layers.isNotEmpty() } }
    val textRows = remember(vm.clips) {
        if (!hasTextLayers) 0 else vm.clips.maxOf { minOf(it.layers.size, 3) }.coerceAtLeast(1)
    }

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(max = maxHeight)
            .background(colors.chrome)
            .border(0.5.dp, colors.border)
            .verticalScroll(verticalScroll)
    ) {
        // 1. Pinned Row-Aligned Left Track Header Gutter (strict 1:1 height match with timeline rows;
        //    right divider drawn via drawBehind so Row height wraps content instead of expanding to fillMaxHeight)
        if (vm.clips.isNotEmpty()) {
            PinnedTrackHeaderGutter(
                vm = vm,
                sortedPips = sortedPips,
                textRows = textRows,
                dpPerSec = dpPerSec,
                tick = tick
            )
        }

        // 2. Scrollable Multi-Track Canvas with 2-Finger Pinch-to-Zoom & Centered Playhead
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                val zoom = event.calculateZoom()
                                if (abs(zoom - 1f) > 0.01f) {
                                    pinchingZoom = true
                                    val nextDp = (dpPerSecNow * zoom).coerceIn(16f, 220f)
                                    onZoomChangeNow(nextDp)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
        ) {
            val half = maxWidth / 2
            val viewportWidthDp = maxWidth.value

            // Viewport culling bounds (overscanned by 180dp on each side for seamless fling)
            val visibleRangeDp by remember(viewportWidthDp, density) {
                derivedStateOf {
                    val scrollDp = with(density) { scroll.value.toDp().value }
                    val halfDp = viewportWidthDp / 2f
                    val minX = scrollDp - halfDp - 180f
                    val maxX = scrollDp + halfDp + 180f
                    minX..maxX
                }
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scroll)
                    .padding(vertical = 8.dp)
            ) {
                Column(
                    Modifier.padding(start = half, end = half),
                    verticalArrangement = Arrangement.spacedBy(TRACK_ROW_GAP)
                ) {
                    // Row 0: Timecode Ruler + Markers & Beats
                    val totalSec = ((vm.totalMs / 1000L) + 3L).coerceAtLeast(5L).toInt()
                    val rulerWidthDp = maxOf(totalDp, totalSec * dpPerSec)
                    Box(Modifier.width(rulerWidthDp.dp).height(RULER_HEIGHT)) {
                        TimeRuler(rulerWidthDp.dp, dpPerSec, totalSec)
                        vm.markers.forEach { m ->
                            val mxDp = (m.timeMs / 1000f) * dpPerSec
                            if (m.isBeat) {
                                Box(
                                    Modifier
                                        .offset(x = (mxDp - 9f).coerceAtLeast(0f).dp, y = 1.dp)
                                        .size(18.dp, 20.dp)
                                        .clickable { tick(); vm.jumpToMarker(m) }
                                        .testTag("timeline_beat_${m.id}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(m.color))
                                    )
                                }
                            } else {
                                Box(
                                    Modifier
                                        .offset(x = (mxDp - 10f).coerceAtLeast(0f).dp, y = 0.dp)
                                        .size(20.dp, 22.dp)
                                        .clickable { tick(); vm.jumpToMarker(m) }
                                        .testTag("timeline_marker_${m.id}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        Modifier
                                            .size(14.dp, 18.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Color(m.color).copy(alpha = 0.92f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Rounded.Bookmark,
                                            contentDescription = m.label,
                                            tint = colors.stage,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Row 1: Main Video & Photo Filmstrip Track
                    Row(
                        Modifier.height(MAIN_TRACK_HEIGHT),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        vm.clips.forEachIndexed { i, c ->
                            val clipStart = starts[i]
                            val clipEnd = clipStart + widths[i]
                            val isVisible = clipEnd >= visibleRangeDp.start && clipStart <= visibleRangeDp.endInclusive
                            key(c.id) {
                                ClipTile(
                                    vm = vm,
                                    c = c,
                                    w = widths[i].dp,
                                    dpPerSec = dpPerSec,
                                    isVisible = isVisible,
                                    multiSelectMode = multiSelectMode,
                                    tick = tick,
                                    onTrimming = { trimming = it }
                                )
                            }
                            if (i < vm.clips.lastIndex) {
                                val hasTr = c.transitionType != TransitionType.None && c.transitionMs > 0L
                                Box(
                                    Modifier
                                        .width(junctionWidthDp.dp)
                                        .height(MAIN_TRACK_HEIGHT)
                                        .clickable {
                                            tick()
                                            vm.selectedId = c.id
                                            openTool(Tool.Transition)
                                        }
                                        .testTag("transition_junction_$i"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        Modifier
                                            .size(18.dp, 26.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (hasTr) colors.keyframeAccent else colors.elevated)
                                            .border(
                                                0.8.dp,
                                                if (hasTr) colors.textPrimary else colors.border,
                                                RoundedCornerShape(5.dp)
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Rounded.SwapHoriz,
                                            contentDescription = "Clip transition",
                                            tint = if (hasTr) colors.stage else colors.textSecondary,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            Modifier
                                .size(48.dp, MAIN_TRACK_HEIGHT)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.panel)
                                .border(1.dp, colors.border, RoundedCornerShape(8.dp))
                                .clickable { onAdd() }
                                .testTag("timeline_add_clip_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Add clip", tint = colors.tallyAccent)
                        }
                    }

                    // Row 2: PiP Overlay Lanes (or Ghost Add PiP prompt)
                    if (sortedPips.isNotEmpty()) {
                        sortedPips.forEach { pip ->
                            key(pip.id) {
                                PipTimelineBar(
                                    vm = vm,
                                    pip = pip,
                                    totalDp = totalDp,
                                    dpPerSec = dpPerSec,
                                    tick = tick,
                                    onTrimming = { trimming = it },
                                    openPipTool = { openTool(Tool.Pip) }
                                )
                            }
                        }
                    } else if (vm.clips.isNotEmpty()) {
                        Box(
                            Modifier.height(PIP_TRACK_HEIGHT),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Row(
                                Modifier
                                    .clip(RoundedCornerShape(7.dp))
                                    .background(colors.panel.copy(alpha = 0.72f))
                                    .border(0.6.dp, colors.pipTrack.copy(alpha = 0.55f), RoundedCornerShape(7.dp))
                                    .clickable {
                                        tick()
                                        if (onAddPip != null) onAddPip() else openTool(Tool.Pip)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("timeline_ghost_add_pip"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    Icons.Rounded.PictureInPictureAlt,
                                    contentDescription = "Add PiP track",
                                    tint = colors.pipTrack,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    "+ Add PiP Overlay",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.pipTrack
                                )
                            }
                        }
                    }

                    // Row 3: Text & Caption Lanes (with left/right trim handles)
                    if (hasTextLayers && textRows > 0) {
                        Box(
                            Modifier
                                .width(maxOf(totalDp, 120f).dp)
                                .height(TEXT_LANE_ROW_HEIGHT * textRows)
                        ) {
                            vm.clips.forEachIndexed { i, c ->
                                c.layers.forEachIndexed { li, l ->
                                    key(l.id) {
                                        TextTimelineBar(
                                            vm = vm,
                                            clip = c,
                                            layer = l,
                                            clipStartDp = starts[i],
                                            clipWidthDp = widths[i],
                                            rowIdx = li % 3,
                                            onTrimming = { trimming = it },
                                            openTextTool = { openTool(Tool.Text) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Row 4: Audio Studio Waveform & Automation Lanes (with left/right trim handles)
                    vm.audioTracks.forEach { t ->
                        key(t.id) {
                            AudioTimelineBar(
                                vm = vm,
                                track = t,
                                isSelected = selectedAudioId == t.id,
                                totalDp = totalDp,
                                dpPerSec = dpPerSec,
                                tick = tick,
                                onSelect = { selectedAudioId = t.id },
                                onTrimming = { trimming = it },
                                openAudioTool = { openTool(Tool.Audio) }
                            )
                        }
                    }
                }
            }

            // Transient Zoom Pill when Pinching
            androidx.compose.animation.AnimatedVisibility(
                visible = pinchingZoom,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 8.dp)
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.hudScrim)
                        .border(0.6.dp, colors.tallyAccent.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text(
                        "${(dpPerSec / 60f * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.tallyAccent
                    )
                }
            }

            // Fixed Center Obsidian Frame Playhead Needle (reads vm.playbackClock in leaf scope)
            TimelinePlayheadOverlay(
                vm = vm,
                modifier = Modifier.matchParentSize()
            )
        }
    }
}

@Composable
private fun TimelinePlayheadSync(
    vm: EditorViewModel,
    scroll: ScrollState,
    starts: List<Float>,
    widths: List<Float>,
    trimming: Boolean,
    onExpected: (Int) -> Unit
) {
    val density = LocalDensity.current
    val pos = vm.playbackClock.positionMs
    val sel = vm.selected
    val selIdx = vm.clips.indexOfFirst { it.id == vm.selectedId }
    val targetPx = if (sel != null && selIdx in starts.indices && selIdx in widths.indices) {
        val denom = (if (sel.isImage) sel.outputMs else sel.trimmedMs).coerceAtLeast(1)
        val frac = (pos.toFloat() / denom).coerceIn(0f, 1f)
        with(density) { (starts[selIdx] + widths[selIdx] * frac).dp.roundToPx() }
    } else 0

    LaunchedEffect(targetPx, trimming) {
        if (!trimming && !scroll.isScrollInProgress && scroll.value != targetPx) {
            onExpected(minOf(targetPx, scroll.maxValue))
            scroll.scrollTo(targetPx)
        }
    }
}

@Composable
private fun TimelinePlayheadOverlay(
    vm: EditorViewModel,
    modifier: Modifier = Modifier
) {
    val colors = LocalStudioColors.current
    val currentTimelineMs = vm.playbackClock.projectPositionMs

    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxHeight()
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(colors.tallyAccent)
                    .border(0.5.dp, colors.textPrimary.copy(alpha = 0.85f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
            ) {
                val secTenths = String.format(
                    Locale.US,
                    "%d:%04.1f",
                    (currentTimelineMs / 60000L).coerceAtLeast(0L),
                    ((currentTimelineMs % 60000L).coerceAtLeast(0L)) / 1000f
                )
                Text(
                    secTenths,
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.stage
                )
            }
            Box(
                Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .background(colors.textPrimary)
            )
        }
    }
}

/**
 * Row-aligned left track header gutter that matches every track row's exact height and spacing,
 * eliminating overlap over timeline content.
 */
@Composable
private fun PinnedTrackHeaderGutter(
    vm: EditorViewModel,
    sortedPips: List<PipClip>,
    textRows: Int,
    dpPerSec: Float,
    tick: () -> Unit
) {
    val colors = LocalStudioColors.current
    val allMainMuted = vm.clips.isNotEmpty() && vm.clips.all { it.isImage || it.muted }

    Column(
        Modifier
            .width(GUTTER_WIDTH)
            .background(colors.bg)
            .drawBehind {
                val stroke = 0.75.dp.toPx()
                drawLine(
                    color = colors.border,
                    start = Offset(size.width - stroke * 0.5f, 0f),
                    end = Offset(size.width - stroke * 0.5f, size.height),
                    strokeWidth = stroke
                )
            }
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(TRACK_ROW_GAP),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Ruler spacer + compact zoom readout
        Box(
            Modifier.fillMaxWidth().height(RULER_HEIGHT),
            contentAlignment = Alignment.Center
        ) {
            Text(
                "${(dpPerSec / 60f * 100).toInt()}%",
                fontFamily = MonoFontFamily,
                fontSize = 8.5.sp,
                color = colors.textSecondary
            )
        }

        // Main Track Header (matches MAIN_TRACK_HEIGHT = 60.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .height(MAIN_TRACK_HEIGHT)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.panel)
                .border(0.6.dp, colors.border, RoundedCornerShape(6.dp))
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(colors.videoTrack))
            Column(
                Modifier.fillMaxSize().padding(vertical = 2.dp),
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clickable {
                            tick()
                            vm.toggleMuteAllMainClips()
                        }
                        .testTag("timeline_mute_main_track_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (allMainMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (allMainMuted) "Unmute main track" else "Mute main track",
                        tint = if (allMainMuted) colors.danger else colors.textPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                }
                Box(Modifier.fillMaxWidth(0.7f).height(0.5.dp).background(colors.border))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clickable {
                            tick()
                            vm.trackLockedMain = !vm.trackLockedMain
                        }
                        .testTag("timeline_lock_main_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (vm.trackLockedMain) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = "Lock main track",
                        tint = if (vm.trackLockedMain) colors.keyframeAccent else colors.textSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        // PiP Track Headers (matches PIP_TRACK_HEIGHT = 36.dp per lane)
        if (sortedPips.isNotEmpty()) {
            sortedPips.forEachIndexed { idx, pip ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(PIP_TRACK_HEIGHT)
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.panel)
                        .border(
                            0.6.dp,
                            if (vm.trackLockedPip) colors.keyframeAccent else colors.pipTrack.copy(alpha = 0.5f),
                            RoundedCornerShape(6.dp)
                        )
                        .clickable {
                            tick()
                            if (idx == 0) {
                                vm.trackLockedPip = !vm.trackLockedPip
                            } else {
                                vm.updatePip(pip.id) { it.copy(visible = !it.visible) }
                            }
                        }
                        .let { if (idx == 0) it.testTag("timeline_lock_pip_button") else it },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.width(3.dp).fillMaxHeight().background(colors.pipTrack))
                    Column(
                        Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            when {
                                idx == 0 && vm.trackLockedPip -> Icons.Rounded.Lock
                                idx == 0 -> Icons.Rounded.LockOpen
                                pip.visible -> Icons.Rounded.Visibility
                                else -> Icons.Rounded.VisibilityOff
                            },
                            contentDescription = if (idx == 0) "Lock PiP tracks" else "Toggle PiP visibility",
                            tint = when {
                                idx == 0 && vm.trackLockedPip -> colors.keyframeAccent
                                !pip.visible -> colors.textSecondary
                                else -> colors.pipTrack
                            },
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            "P${pip.zIndex}",
                            fontFamily = MonoFontFamily,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textSecondary
                        )
                    }
                }
            }
        } else {
            // Ghost PiP spacer row to stay 100% aligned with "+ Add PiP Overlay"
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(PIP_TRACK_HEIGHT)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.panel.copy(alpha = 0.45f)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(colors.pipTrack.copy(alpha = 0.45f)))
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("PiP", fontFamily = MonoFontFamily, fontSize = 8.5.sp, color = colors.textSecondary)
                }
            }
        }

        // Text Track Header (matches TEXT_LANE_ROW_HEIGHT * textRows)
        if (textRows > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(TEXT_LANE_ROW_HEIGHT * textRows)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.panel)
                    .border(0.6.dp, colors.textTrack.copy(alpha = 0.45f), RoundedCornerShape(6.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(colors.textTrack))
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        Icons.Rounded.Subtitles,
                        contentDescription = "Text track",
                        tint = colors.textTrack,
                        modifier = Modifier.size(12.dp)
                    )
                    Text("Txt", fontFamily = MonoFontFamily, fontSize = 8.sp, color = colors.textSecondary)
                }
            }
        }

        // Audio Track Headers (matches AUDIO_TRACK_HEIGHT = 34.dp per track)
        vm.audioTracks.forEachIndexed { idx, track ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(AUDIO_TRACK_HEIGHT)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.panel)
                    .border(
                        0.6.dp,
                        if (vm.trackLockedAudio) colors.keyframeAccent else colors.audioTrack.copy(alpha = 0.5f),
                        RoundedCornerShape(6.dp)
                    )
                    .clickable {
                        tick()
                        if (idx == 0) {
                            vm.trackLockedAudio = !vm.trackLockedAudio
                        } else {
                            vm.updateAudio(track.id) { it.copy(muted = !it.muted) }
                        }
                    }
                    .let { if (idx == 0) it.testTag("timeline_lock_audio_button") else it },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(colors.audioTrack))
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        when {
                            idx == 0 && vm.trackLockedAudio -> Icons.Rounded.Lock
                            idx == 0 -> Icons.Rounded.LockOpen
                            track.muted -> Icons.AutoMirrored.Rounded.VolumeOff
                            else -> Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = if (idx == 0) "Lock audio tracks" else "Mute audio track",
                        tint = when {
                            idx == 0 && vm.trackLockedAudio -> colors.keyframeAccent
                            track.muted -> colors.danger
                            else -> colors.audioTrack
                        },
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        if (track.isVoiceover) "VO" else "A${idx + 1}",
                        fontFamily = MonoFontFamily,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeRuler(widthDp: Dp, dpPerSec: Float, totalSec: Int) {
    val colors = LocalStudioColors.current
    val tickColor = colors.textSecondary
    val labelPaint = remember {
        NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(195, 143, 152, 173)
            textSize = 22f
            isFakeBoldText = true
        }
    }
    Canvas(Modifier.width(widthDp).height(RULER_HEIGHT)) {
        val stepSec = when {
            dpPerSec < 22f -> 5
            dpPerSec < 45f -> 2
            else -> 1
        }
        for (s in 0..totalSec) {
            val x = (s * dpPerSec).dp.toPx()
            if (x > size.width) break
            val isMajor = s % stepSec == 0
            if (isMajor) {
                drawLine(
                    color = tickColor.copy(alpha = 0.72f),
                    start = Offset(x, size.height * 0.48f),
                    end = Offset(x, size.height),
                    strokeWidth = 2f
                )
                val label = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
                drawContext.canvas.nativeCanvas.drawText(label, x + 4f, size.height * 0.72f, labelPaint)
            } else if (dpPerSec >= 35f) {
                drawLine(
                    color = tickColor.copy(alpha = 0.35f),
                    start = Offset(x, size.height * 0.72f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.2f
                )
            }
            if (dpPerSec >= 55f) {
                val halfX = ((s + 0.5f) * dpPerSec).dp.toPx()
                if (halfX <= size.width) {
                    drawLine(
                        color = tickColor.copy(alpha = 0.25f),
                        start = Offset(halfX, size.height * 0.78f),
                        end = Offset(halfX, size.height),
                        strokeWidth = 1f
                    )
                }
            }
        }
    }
}

@Composable
private fun ClipTile(
    vm: EditorViewModel,
    c: Clip,
    w: Dp,
    dpPerSec: Float,
    isVisible: Boolean,
    multiSelectMode: Boolean,
    tick: () -> Unit,
    onTrimming: (Boolean) -> Unit
) {
    val colors = LocalStudioColors.current
    val sel = c.id == vm.selectedId
    val isBatchSel = c.id in vm.multiSelectedIds
    var dragging by remember { mutableStateOf(false) }

    Box(
        Modifier
            .size(w, MAIN_TRACK_HEIGHT)
            .alpha(if (dragging) 0.6f else 1f)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.panel)
            .border(
                BorderStroke(
                    if (sel || isBatchSel) 2.dp else 1.dp,
                    when {
                        isBatchSel -> colors.keyframeAccent
                        sel -> colors.tallyAccent
                        else -> colors.videoTrack.copy(alpha = 0.45f)
                    }
                ),
                RoundedCornerShape(8.dp)
            )
            .pointerInput(c.id, sel, c.trimmedMs, multiSelectMode) {
                detectTapGestures { off ->
                    if (multiSelectMode) {
                        tick()
                        vm.toggleMultiSelectClip(c.id)
                    } else if (!sel) {
                        vm.selectedId = c.id
                        vm.stopPlayAll()
                    } else {
                        val span = if (c.isImage) c.outputMs else c.trimmedMs
                        vm.scrubTo(c, ((off.x / size.width) * span).toLong())
                    }
                }
            }
            .pointerInput(c.id) {
                var acc = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = { acc = 0f; dragging = true; tick(); vm.selectedId = c.id; vm.stopPlayAll() },
                    onDrag = { change, amount ->
                        change.consume()
                        acc += amount.x
                        val threshold = size.width * 0.7f
                        if (acc > threshold) { vm.move(1); acc = 0f } else if (acc < -threshold) { vm.move(-1); acc = 0f }
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                )
            }
    ) {
        // Viewport-culled multi-frame filmstrip & embedded audio waveform
        if (isVisible) {
            val strip = vm.clipFilmstrips[c.id]
            val fallbackThumb = vm.thumbs[c.id]
            if (!strip.isNullOrEmpty() || fallbackThumb != null) {
                val tileCount = (w.value / 42f).toInt().coerceIn(1, 18)
                Row(Modifier.fillMaxSize()) {
                    repeat(tileCount) { idx ->
                        val frameBmp = if (!strip.isNullOrEmpty()) {
                            val fIdx = ((idx.toFloat() / tileCount.coerceAtLeast(1)) * strip.size).toInt().coerceIn(0, strip.lastIndex)
                            strip[fIdx]
                        } else fallbackThumb!!
                        if (!frameBmp.isRecycled) {
                            Image(
                                bitmap = frameBmp.asImageBitmap(),
                                contentDescription = "Clip filmstrip frame",
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                }
            }
            if (!c.isImage && !c.muted) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(17.dp)
                        .background(colors.stage.copy(alpha = 0.55f))
                ) {
                    WaveBars(
                        peaks = vm.waves[c.uri.toString()],
                        startMs = c.startMs,
                        endMs = c.endMs,
                        color = colors.audioTrack.copy(alpha = 0.82f),
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // Top badges (multi-select / group / LUT / REV)
        Row(
            Modifier.align(Alignment.TopStart).padding(start = if (sel) 22.dp else 4.dp, top = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isBatchSel) {
                Box(Modifier.background(colors.keyframeAccent, RoundedCornerShape(4.dp)).padding(2.dp)) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = "Batch selected", tint = colors.stage, modifier = Modifier.size(10.dp))
                }
            }
            if (c.groupId != null) {
                Box(Modifier.background(colors.videoTrack.copy(alpha = 0.9f), RoundedCornerShape(4.dp)).padding(2.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = "Grouped clip", tint = colors.textPrimary, modifier = Modifier.size(10.dp))
                }
            }
            if (c.reversed) {
                Box(Modifier.background(colors.danger, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp)) {
                    Text("REV", fontSize = 8.sp, color = colors.textPrimary, fontWeight = FontWeight.Bold)
                }
            }
            if (c.lutName != null) {
                Box(Modifier.background(colors.pipTrack, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp)) {
                    Text("LUT", fontSize = 8.sp, color = colors.textPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Bottom right metadata pill
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = if (sel) 21.dp else 3.dp, bottom = 2.dp)
                .background(colors.hudScrim, RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (c.muted) Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = "Muted", tint = colors.danger, modifier = Modifier.size(10.dp))
            if (c.speed != 1f) Text(String.format(Locale.US, "%.1fx", c.speed), fontSize = 9.sp, color = colors.keyframeAccent, fontWeight = FontWeight.Bold)
            Text(fmt(c.outputMs), style = MaterialTheme.typography.labelSmall, color = colors.textPrimary)
        }

        if (sel) {
            c.keyframes.forEach { k ->
                Box(
                    Modifier
                        .offset(x = w * k.t - 4.dp, y = 4.dp)
                        .size(8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.keyframeAccent)
                )
            }
            // Frame-accurate left trim handle (20.dp touch surface)
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(20.dp)
                    .fillMaxHeight()
                    .background(colors.tallyAccent, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
                    .pointerInput(c.id, c.speed, dpPerSec) {
                        detectHorizontalDragGestures(
                            onDragStart = { onTrimming(true) },
                            onDragEnd = { onTrimming(false) },
                            onDragCancel = { onTrimming(false) }
                        ) { change, dx ->
                            change.consume()
                            val dMs = (dx / density / dpPerSec * 1000f * c.speed).toLong()
                            vm.update(c.id) { it.copy(startMs = (it.startMs + dMs).coerceIn(0L, it.endMs - 250L)) }
                        }
                    },
                contentAlignment = Alignment.Center
            ) { Box(Modifier.width(2.5.dp).height(20.dp).background(colors.stage, RoundedCornerShape(1.5.dp))) }

            // Frame-accurate right trim handle
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(20.dp)
                    .fillMaxHeight()
                    .background(colors.tallyAccent, RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
                    .pointerInput(c.id, c.speed, dpPerSec) {
                        detectHorizontalDragGestures(
                            onDragStart = { onTrimming(true) },
                            onDragEnd = { onTrimming(false) },
                            onDragCancel = { onTrimming(false) }
                        ) { change, dx ->
                            change.consume()
                            val dMs = (dx / density / dpPerSec * 1000f * c.speed).toLong()
                            vm.update(c.id) { it.copy(endMs = (it.endMs + dMs).coerceIn(it.startMs + 250L, it.durationMs)) }
                        }
                    },
                contentAlignment = Alignment.Center
            ) { Box(Modifier.width(2.5.dp).height(20.dp).background(colors.stage, RoundedCornerShape(1.5.dp))) }
        }
    }
}

@Composable
private fun PipTimelineBar(
    vm: EditorViewModel,
    pip: PipClip,
    totalDp: Float,
    dpPerSec: Float,
    tick: () -> Unit,
    onTrimming: (Boolean) -> Unit,
    openPipTool: () -> Unit
) {
    val colors = LocalStudioColors.current
    val isSel = pip.id == vm.selectedPipId
    val xDp = (pip.offsetMs / 1000f) * dpPerSec
    val wDp = maxOf((pip.outputMs / 1000f) * dpPerSec, 68f)
    var dragAccumMs by remember(pip.id) { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .width(maxOf(totalDp, xDp + wDp + 24f).dp)
            .height(PIP_TRACK_HEIGHT)
    ) {
        Box(
            Modifier
                .offset(x = xDp.dp)
                .width(wDp.dp)
                .height(PIP_TRACK_HEIGHT)
                .clip(RoundedCornerShape(7.dp))
                .background(if (isSel) colors.pipTrack.copy(alpha = 0.34f) else colors.pipTrack.copy(alpha = 0.2f))
                .border(
                    BorderStroke(if (isSel) 1.8.dp else 0.8.dp, if (isSel) colors.textPrimary else colors.pipTrack),
                    RoundedCornerShape(7.dp)
                )
                .clickable {
                    vm.selectedPipId = pip.id
                    vm.applyPipPreview(pip)
                    openPipTool()
                }
                .pointerInput(pip.id, dpPerSec, vm.totalMs) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragAccumMs = pip.offsetMs.toFloat()
                            vm.selectedPipId = pip.id
                            onTrimming(true)
                        },
                        onDragEnd = { onTrimming(false) },
                        onDragCancel = { onTrimming(false) }
                    ) { change, dx ->
                        change.consume()
                        val deltaMs = (dx / density / dpPerSec) * 1000f
                        dragAccumMs = (dragAccumMs + deltaMs).coerceIn(0f, (vm.totalMs - 300L).coerceAtLeast(0L).toFloat())
                        val snapped = vm.snapTimelineMs(dragAccumMs.toLong(), thresholdMs = 180L)
                        if (snapped != pip.offsetMs) {
                            if (abs(snapped - dragAccumMs.toLong()) > 10L) tick()
                            vm.updatePip(pip.id) { it.copy(offsetMs = snapped) }
                        }
                    }
                }
                .testTag("pip_timeline_bar_${pip.id}")
        ) {
            vm.pipThumbs[pip.id]?.let { bmp ->
                if (!bmp.isRecycled) {
                    val count = (wDp / 36f).toInt().coerceIn(1, 12)
                    Row(Modifier.fillMaxSize().alpha(0.36f)) {
                        repeat(count) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                }
            }

            if (!pip.isImage && !pip.muted) {
                WaveBars(
                    peaks = vm.waves[pip.uri.toString()],
                    startMs = pip.startMs,
                    endMs = pip.endMs,
                    color = colors.pipTrack.copy(alpha = 0.88f),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(12.dp)
                )
            }

            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = if (isSel) 20.dp else 6.dp, end = if (isSel) 20.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    Modifier
                        .background(colors.pipTrack, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("PiP L${pip.zIndex}", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                }
                Text(
                    pip.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textPrimary,
                    maxLines = 1
                )
                if (!pip.visible) {
                    Icon(
                        Icons.Rounded.VisibilityOff,
                        contentDescription = "PiP track hidden",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(11.dp)
                    )
                }
                if (!pip.isImage) {
                    Icon(
                        if (pip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (pip.muted) "PiP audio muted" else "PiP audio active",
                        tint = if (pip.muted) colors.textSecondary else colors.textPrimary,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    fmt(pip.outputMs),
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    color = colors.textPrimary.copy(alpha = 0.85f)
                )
            }

            pip.keyframes.forEach { k ->
                Box(
                    Modifier
                        .offset(x = (wDp * k.t).dp - 3.dp, y = 2.dp)
                        .size(6.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(colors.keyframeAccent)
                )
            }

            if (isSel) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(16.dp)
                        .fillMaxHeight()
                        .background(colors.pipTrack, RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
                        .pointerInput(pip.id, pip.speed, dpPerSec) {
                            detectHorizontalDragGestures(
                                onDragStart = { onTrimming(true) },
                                onDragEnd = { onTrimming(false) },
                                onDragCancel = { onTrimming(false) }
                            ) { change, dx ->
                                change.consume()
                                val dMs = (dx / density / dpPerSec * 1000f * pip.speed).toLong()
                                vm.updatePip(pip.id) {
                                    val newStart = (it.startMs + dMs).coerceIn(0L, it.endMs - 300L)
                                    it.copy(startMs = newStart)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) { Box(Modifier.width(2.dp).height(14.dp).background(colors.textPrimary, RoundedCornerShape(1.dp))) }

                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(16.dp)
                        .fillMaxHeight()
                        .background(colors.pipTrack, RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
                        .pointerInput(pip.id, pip.speed, dpPerSec) {
                            detectHorizontalDragGestures(
                                onDragStart = { onTrimming(true) },
                                onDragEnd = { onTrimming(false) },
                                onDragCancel = { onTrimming(false) }
                            ) { change, dx ->
                                change.consume()
                                val dMs = (dx / density / dpPerSec * 1000f * pip.speed).toLong()
                                val maxDur = if (pip.isImage) 30_000L else pip.durationMs
                                vm.updatePip(pip.id) {
                                    val newEnd = (it.endMs + dMs).coerceIn(it.startMs + 300L, maxDur)
                                    it.copy(endMs = newEnd)
                                }
                            }
                        },
                    contentAlignment = Alignment.Center
                ) { Box(Modifier.width(2.dp).height(14.dp).background(colors.textPrimary, RoundedCornerShape(1.dp))) }
            }
        }
    }
}

@Composable
private fun TextTimelineBar(
    vm: EditorViewModel,
    clip: Clip,
    layer: TextLayer,
    clipStartDp: Float,
    clipWidthDp: Float,
    rowIdx: Int,
    onTrimming: (Boolean) -> Unit,
    openTextTool: () -> Unit
) {
    val colors = LocalStudioColors.current
    val isSel = layer.id == vm.selectedLayerId && clip.id == vm.selectedId
    val xDp = clipStartDp + clipWidthDp * layer.startFrac
    val wDp = maxOf(clipWidthDp * (layer.endFrac - layer.startFrac), 52f)
    val latestLayer by rememberUpdatedState(layer)

    Box(
        Modifier
            .offset(x = xDp.dp, y = (rowIdx * TEXT_LANE_ROW_HEIGHT.value).dp)
            .width(wDp.dp)
            .height(23.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (isSel) colors.textTrack.copy(alpha = 0.34f) else colors.textTrack.copy(alpha = 0.22f))
            .border(
                if (isSel) 1.5.dp else 0.7.dp,
                if (isSel) colors.textPrimary else colors.textTrack,
                RoundedCornerShape(5.dp)
            )
            .clickable {
                vm.selectedId = clip.id
                vm.selectedLayerId = layer.id
                openTextTool()
            }
            .pointerInput(layer.id, clipWidthDp) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        vm.selectedId = clip.id
                        vm.selectedLayerId = layer.id
                        onTrimming(true)
                    },
                    onDragEnd = { onTrimming(false) },
                    onDragCancel = { onTrimming(false) }
                ) { change, dx ->
                    change.consume()
                    val cur = latestLayer
                    val dFrac = (dx / density) / clipWidthDp.coerceAtLeast(1f)
                    val span = (cur.endFrac - cur.startFrac).coerceIn(0.06f, 1f)
                    val newStart = (cur.startFrac + dFrac).coerceIn(0f, 1f - span)
                    vm.updateLayer(layer.id) { it.copy(startFrac = newStart, endFrac = (newStart + span).coerceAtMost(1f)) }
                }
            }
            .testTag("text_timeline_bar_${layer.id}"),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            Modifier.padding(start = if (isSel) 17.dp else 6.dp, end = if (isSel) 17.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = colors.textTrack, modifier = Modifier.size(11.dp))
            Text(
                layer.text.take(20),
                fontSize = 10.sp,
                maxLines = 1,
                color = colors.textPrimary,
                fontWeight = FontWeight.Medium
            )
        }

        // Keyframe diamonds on text track
        layer.keyframes.forEach { k ->
            Box(
                Modifier
                    .offset(x = (wDp * k.t).dp - 2.5.dp, y = 2.dp)
                    .size(5.dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(colors.keyframeAccent)
            )
        }

        // Direct-manipulation left & right duration trim handles when selected
        if (isSel) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(14.dp)
                    .fillMaxHeight()
                    .background(colors.textTrack, RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp))
                    .pointerInput(layer.id, clipWidthDp) {
                        detectHorizontalDragGestures(
                            onDragStart = { onTrimming(true) },
                            onDragEnd = { onTrimming(false) },
                            onDragCancel = { onTrimming(false) }
                        ) { change, dx ->
                            change.consume()
                            val dFrac = (dx / density) / clipWidthDp.coerceAtLeast(1f)
                            vm.updateLayer(layer.id) {
                                val nextStart = (it.startFrac + dFrac).coerceIn(0f, it.endFrac - 0.06f)
                                it.copy(startFrac = nextStart)
                            }
                        }
                    }
                    .testTag("text_trim_left_${layer.id}"),
                contentAlignment = Alignment.Center
            ) { Box(Modifier.width(2.dp).height(10.dp).background(colors.stage, RoundedCornerShape(1.dp))) }

            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(14.dp)
                    .fillMaxHeight()
                    .background(colors.textTrack, RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp))
                    .pointerInput(layer.id, clipWidthDp) {
                        detectHorizontalDragGestures(
                            onDragStart = { onTrimming(true) },
                            onDragEnd = { onTrimming(false) },
                            onDragCancel = { onTrimming(false) }
                        ) { change, dx ->
                            change.consume()
                            val dFrac = (dx / density) / clipWidthDp.coerceAtLeast(1f)
                            vm.updateLayer(layer.id) {
                                val nextEnd = (it.endFrac + dFrac).coerceIn(it.startFrac + 0.06f, 1f)
                                it.copy(endFrac = nextEnd)
                            }
                        }
                    }
                    .testTag("text_trim_right_${layer.id}"),
                contentAlignment = Alignment.Center
            ) { Box(Modifier.width(2.dp).height(10.dp).background(colors.stage, RoundedCornerShape(1.dp))) }
        }
    }
}

@Composable
private fun AudioTimelineBar(
    vm: EditorViewModel,
    track: AudioTrack,
    isSelected: Boolean,
    totalDp: Float,
    dpPerSec: Float,
    tick: () -> Unit,
    onSelect: () -> Unit,
    onTrimming: (Boolean) -> Unit,
    openAudioTool: () -> Unit
) {
    val colors = LocalStudioColors.current
    val wave = vm.waves[track.uri.toString()]
    val naturalDurMs = when {
        track.durationMs > 0L -> track.durationMs
        wave != null && wave.isNotEmpty() -> wave.size * 100L
        else -> (vm.totalMs - track.offsetMs).coerceAtLeast(1000L)
    }
    val effectiveEndMs = if (track.trimEndMs > track.trimStartMs) {
        track.trimEndMs.coerceAtMost(naturalDurMs)
    } else {
        naturalDurMs
    }
    val activeDurMs = (effectiveEndMs - track.trimStartMs).coerceAtLeast(300L)
    val xDp = minOf(track.offsetMs / 1000f * dpPerSec, maxOf(totalDp - 40f, 0f))
    val remainingDp = maxOf(totalDp - xDp, 60f)
    val trimmedDp = (activeDurMs / 1000f) * dpPerSec
    val wDp = maxOf(if (track.loop && track.offsetMs == 0L) remainingDp else minOf(trimmedDp, remainingDp), 64f)
    var dragAccumMs by remember(track.id) { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .width(maxOf(totalDp, xDp + wDp + 16f).dp)
            .height(AUDIO_TRACK_HEIGHT)
    ) {
        Box(
            Modifier
                .offset(x = xDp.dp)
                .width(wDp.dp)
                .height(AUDIO_TRACK_HEIGHT)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    if (track.isVoiceover) colors.keyframeAccent.copy(alpha = if (isSelected) 0.28f else 0.16f)
                    else colors.audioTrack.copy(alpha = if (isSelected) 0.30f else 0.18f)
                )
                .border(
                    if (isSelected) 1.6.dp else 0.8.dp,
                    if (isSelected) colors.textPrimary else colors.audioTrack,
                    RoundedCornerShape(6.dp)
                )
                .clickable {
                    onSelect()
                    openAudioTool()
                }
                .pointerInput(track.id, dpPerSec, vm.totalMs) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            onSelect()
                            dragAccumMs = track.offsetMs.toFloat()
                            onTrimming(true)
                        },
                        onDragEnd = { onTrimming(false) },
                        onDragCancel = { onTrimming(false) }
                    ) { change, dx ->
                        change.consume()
                        val deltaMs = (dx / density / dpPerSec) * 1000f
                        dragAccumMs = (dragAccumMs + deltaMs).coerceIn(0f, (vm.totalMs - 300L).coerceAtLeast(0L).toFloat())
                        val snapped = vm.snapTimelineMs(dragAccumMs.toLong(), thresholdMs = 180L)
                        if (snapped != track.offsetMs) {
                            if (abs(snapped - dragAccumMs.toLong()) > 10L) tick()
                            vm.updateAudio(track.id) { it.copy(offsetMs = snapped) }
                        }
                    }
                }
                .testTag("audio_timeline_bar_${track.id}"),
            contentAlignment = Alignment.CenterStart
        ) {
            WaveBars(
                peaks = wave,
                startMs = track.trimStartMs,
                endMs = track.trimStartMs + (wDp / dpPerSec * 1000f).toLong(),
                color = colors.audioTrack.copy(alpha = 0.85f),
                modifier = Modifier.fillMaxSize()
            )

            // Live Volume Automation Envelope Overlay
            if (track.volumePoints.size >= 2) {
                AudioAutomationCurveOverlay(
                    points = track.volumePoints,
                    curveColor = colors.keyframeAccent,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Row(
                Modifier.padding(start = if (isSelected) 18.dp else 6.dp, end = if (isSelected) 18.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    if (track.isVoiceover) Icons.Rounded.Mic else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = colors.textPrimary,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    track.name.take(18),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    color = colors.textPrimary
                )
                if (track.muted) {
                    Text("M", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = colors.danger)
                }
                if (track.solo) {
                    Text("S", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = colors.keyframeAccent)
                }
                if (track.duckingAmount > 0.05f || track.voiceEnhance || track.noiseReduction > 0.05f || track.echoAmount > 0.05f || track.compressorAmount > 0.05f || track.reverbAmount > 0.05f) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = "DSP active", tint = colors.keyframeAccent, modifier = Modifier.size(11.dp))
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "${(track.volume * 100).toInt()}%",
                    fontFamily = MonoFontFamily,
                    fontSize = 9.sp,
                    color = colors.textPrimary.copy(alpha = 0.85f)
                )
            }

            // Direct-manipulation left & right trim handles when selected
            if (isSelected) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(15.dp)
                        .fillMaxHeight()
                        .background(colors.audioTrack, RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp))
                        .pointerInput(track.id, dpPerSec, naturalDurMs) {
                            detectHorizontalDragGestures(
                                onDragStart = { onTrimming(true) },
                                onDragEnd = { onTrimming(false) },
                                onDragCancel = { onTrimming(false) }
                            ) { change, dx ->
                                change.consume()
                                val dMs = (dx / density / dpPerSec * 1000f).toLong()
                                vm.updateAudio(track.id) { cur ->
                                    val capEnd = if (cur.trimEndMs > cur.trimStartMs) cur.trimEndMs else naturalDurMs
                                    val nextStart = (cur.trimStartMs + dMs).coerceIn(0L, (capEnd - 300L).coerceAtLeast(0L))
                                    cur.copy(trimStartMs = nextStart)
                                }
                            }
                        }
                        .testTag("audio_trim_left_${track.id}"),
                    contentAlignment = Alignment.Center
                ) { Box(Modifier.width(2.dp).height(12.dp).background(colors.stage, RoundedCornerShape(1.dp))) }

                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(15.dp)
                        .fillMaxHeight()
                        .background(colors.audioTrack, RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp))
                        .pointerInput(track.id, dpPerSec, naturalDurMs) {
                            detectHorizontalDragGestures(
                                onDragStart = { onTrimming(true) },
                                onDragEnd = { onTrimming(false) },
                                onDragCancel = { onTrimming(false) }
                            ) { change, dx ->
                                change.consume()
                                val dMs = (dx / density / dpPerSec * 1000f).toLong()
                                vm.updateAudio(track.id) { cur ->
                                    val baseEnd = if (cur.trimEndMs > cur.trimStartMs) cur.trimEndMs else naturalDurMs
                                    val nextEnd = (baseEnd + dMs).coerceIn(cur.trimStartMs + 300L, naturalDurMs.coerceAtLeast(cur.trimStartMs + 300L))
                                    cur.copy(trimEndMs = nextEnd)
                                }
                            }
                        }
                        .testTag("audio_trim_right_${track.id}"),
                    contentAlignment = Alignment.Center
                ) { Box(Modifier.width(2.dp).height(12.dp).background(colors.stage, RoundedCornerShape(1.dp))) }
            }
        }
    }
}

@Composable
private fun AudioAutomationCurveOverlay(
    points: List<VolumePoint>,
    curveColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier) {
        val sorted = points.sortedBy { it.t }
        if (sorted.size < 2) return@Canvas
        val path = Path()
        sorted.forEachIndexed { idx, pt ->
            val x = pt.t.coerceIn(0f, 1f) * size.width
            // Volume points range 0f..2f; map vertically with margin
            val normGain = (pt.gain / 2f).coerceIn(0f, 1f)
            val y = size.height * (0.9f - normGain * 0.78f)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(
            path = path,
            color = curveColor.copy(alpha = 0.9f),
            style = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        sorted.forEach { pt ->
            val x = pt.t.coerceIn(0f, 1f) * size.width
            val normGain = (pt.gain / 2f).coerceIn(0f, 1f)
            val y = size.height * (0.9f - normGain * 0.78f)
            drawCircle(color = curveColor, radius = 3.2f, center = Offset(x, y))
        }
    }
}

@Composable
fun WaveBars(peaks: FloatArray?, startMs: Long, endMs: Long, color: Color, modifier: Modifier) {
    if (peaks == null || peaks.isEmpty()) return
    Canvas(modifier) {
        val s = (startMs / 100).toInt().coerceIn(0, peaks.size - 1)
        val e = (endMs / 100).toInt().coerceIn(s + 1, peaks.size)
        val n = (size.width / 3f).toInt().coerceAtLeast(1)
        val step = size.width / n
        for (i in 0 until n) {
            val idx = (s + ((i.toFloat() / n) * (e - s)).toInt()).coerceIn(0, peaks.size - 1)
            val h = (peaks[idx] * size.height).coerceAtLeast(1.5f)
            val x = i * step
            drawLine(color, Offset(x, (size.height - h) / 2f), Offset(x, (size.height + h) / 2f), strokeWidth = 2f)
        }
    }
}
