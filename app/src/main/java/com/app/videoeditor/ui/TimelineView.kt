package com.app.videoeditor.ui

import android.graphics.Paint as NativePaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
import com.app.videoeditor.fmt
import com.app.videoeditor.ui.theme.StudioAccentAmber
import com.app.videoeditor.ui.theme.StudioAudioEmerald
import com.app.videoeditor.ui.theme.StudioBg
import com.app.videoeditor.ui.theme.StudioBorder
import com.app.videoeditor.ui.theme.StudioPipCoral
import com.app.videoeditor.ui.theme.StudioPrimary
import com.app.videoeditor.ui.theme.StudioSurface
import com.app.videoeditor.ui.theme.StudioSurfaceElevated
import com.app.videoeditor.ui.theme.StudioTextIndigo
import com.app.videoeditor.ui.theme.StudioTextSecondary
import java.util.Locale
import kotlin.math.abs

/**
 * Flagship CapCut-style multi-track magnetic timeline:
 * - Timecode ruler with formatted MM:SS labels, major/minor ticks, and live tenth-second playhead pill
 * - Main video & photo filmstrip track (repeating frame tiles, embedded audio waveform, transition junctions between clips, mute-all track pill, frame-accurate trim handles, keyframe diamonds)
 * - Direct-manipulation PiP overlay lanes (thumbnail, embedded PiP audio waveform, drag-to-shift offsetMs with magnetic snapping, left/right trim handles, layer/mute badges)
 * - Direct-manipulation Text & Caption lanes (drag-to-shift & left/right duration handles)
 * - Direct-manipulation Audio Studio waveform lanes (drag-to-shift offsetMs with magnetic snapping, fade/ducking badges)
 */
@Composable
fun TimelineView(
    vm: EditorViewModel,
    pos: Long,
    dpPerSec: Float,
    multiSelectMode: Boolean = false,
    tick: () -> Unit,
    onAdd: () -> Unit,
    onAddPip: () -> Unit = {},
    openTool: (Tool) -> Unit
) {
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var expected by remember { mutableIntStateOf(-1) }
    var trimming by remember { mutableStateOf(false) }

    val junctionWidthDp = 18f
    val widths = vm.clips.map { maxOf((it.outputMs / 1000f) * dpPerSec, 60f) }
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

    val sel = vm.selected
    val selIdx = vm.clips.indexOfFirst { it.id == vm.selectedId }
    val targetPx = if (sel != null && selIdx >= 0) {
        val frac = if (sel.isImage) 0f else (pos.toFloat() / sel.trimmedMs.coerceAtLeast(1)).coerceIn(0f, 1f)
        with(density) { (starts[selIdx] + widths[selIdx] * frac).dp.roundToPx() }
    } else 0

    LaunchedEffect(targetPx, trimming) {
        if (!trimming && !scroll.isScrollInProgress && scroll.value != targetPx) {
            expected = minOf(targetPx, scroll.maxValue)
            scroll.scrollTo(targetPx)
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { scroll.value to scroll.isScrollInProgress }.collect { (v, inProgress) ->
            if (!inProgress || abs(v - expected) <= 2) return@collect
            val cl = clipsNow
            if (cl.isEmpty()) return@collect
            val offDp = with(density) { v.toDp().value }
            val idx = startsNow.indexOfLast { it <= offDp }.coerceAtLeast(0)
            val frac = ((offDp - startsNow[idx]) / widthsNow[idx]).coerceIn(0f, 1f)
            vm.scrubTo(cl[idx], (frac * cl[idx].trimmedMs).toLong())
        }
    }

    val currentTimelineMs = vm.currentProjectCursorMs()

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .background(StudioSurface)
            .border(0.5.dp, StudioBorder)
    ) {
        val half = maxWidth / 2
        val allMainMuted = vm.clips.isNotEmpty() && vm.clips.all { it.isImage || it.muted }

        Box(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(vertical = 8.dp)) {
            Column(Modifier.padding(start = half, end = half), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // 0. CapCut Time Ruler with MM:SS labels, sub-second ticks & clickable Marker Pins
                val totalSec = ((vm.totalMs / 1000L) + 3L).coerceAtLeast(5L).toInt()
                val rulerWidthDp = maxOf(totalDp, totalSec * dpPerSec)
                Box(Modifier.width(rulerWidthDp.dp).height(20.dp)) {
                    TimeRuler(rulerWidthDp.dp, dpPerSec, totalSec)
                    vm.markers.forEach { m ->
                        val mxDp = (m.timeMs / 1000f) * dpPerSec
                        if (m.isBeat) {
                            Box(
                                Modifier
                                    .offset(x = (mxDp - 4f).coerceAtLeast(0f).dp, y = 4.dp)
                                    .size(9.dp, 9.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color(m.color))
                                    .clickable { tick(); vm.jumpToMarker(m) }
                                    .testTag("timeline_beat_${m.id}")
                            )
                        } else {
                            Box(
                                Modifier
                                    .offset(x = (mxDp - 6f).coerceAtLeast(0f).dp, y = 0.dp)
                                    .size(14.dp, 18.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Color(m.color).copy(alpha = 0.9f))
                                    .clickable { tick(); vm.jumpToMarker(m) }
                                    .testTag("timeline_marker_${m.id}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Bookmark,
                                    contentDescription = m.label,
                                    tint = Color.Black,
                                    modifier = Modifier.size(10.dp)
                                )
                            }
                        }
                    }
                }

                // 1. Main Video & Photo Filmstrip Track (with Transition Junctions + Add button)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    vm.clips.forEachIndexed { i, c ->
                        key(c.id) {
                            ClipTile(
                                vm = vm,
                                c = c,
                                w = widths[i].dp,
                                dpPerSec = dpPerSec,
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
                                    .height(58.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    Modifier
                                        .size(16.dp, 24.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (hasTr) StudioAccentAmber else StudioSurfaceElevated)
                                        .border(
                                            0.8.dp,
                                            if (hasTr) Color.White else StudioBorder,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .clickable {
                                            tick()
                                            vm.selectedId = c.id
                                            openTool(Tool.Transition)
                                        }
                                        .testTag("transition_junction_$i"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.SwapHoriz,
                                        contentDescription = "Clip transition",
                                        tint = if (hasTr) Color.Black else StudioTextSecondary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(4.dp))
                    Box(
                        Modifier
                            .size(44.dp, 58.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(StudioSurfaceElevated)
                            .border(1.dp, StudioBorder, RoundedCornerShape(8.dp))
                            .clickable { onAdd() }
                            .testTag("timeline_add_clip_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add clip", tint = StudioPrimary)
                    }
                }

                // 2. Direct-Manipulation Picture-in-Picture (PiP) Overlay Lanes (Video + Audio Waveforms + Trim + Drag)
                if (vm.pipClips.isNotEmpty()) {
                    vm.pipClips.sortedByDescending { it.zIndex }.forEach { pip ->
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
                    // Subtle CapCut-style "+ Add PiP Overlay" ghost lane prompt
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(StudioSurfaceElevated.copy(alpha = 0.55f))
                            .border(0.5.dp, StudioPipCoral.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .clickable {
                                tick()
                                if (onAddPip != {}) onAddPip() else openTool(Tool.Pip)
                            }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .testTag("timeline_ghost_add_pip"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "Add PiP track",
                            tint = StudioPipCoral,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            "+ Add PiP Video / Photo Overlay Track",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioPipCoral
                        )
                    }
                }

                // 3. Direct-Manipulation Text & Caption Track Lanes
                if (vm.clips.any { it.layers.isNotEmpty() }) {
                    val rows = vm.clips.maxOf { minOf(it.layers.size, 3) }.coerceAtLeast(1)
                    Box(Modifier.width(maxOf(totalDp, 120f).dp).height((rows * 26).dp)) {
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

                // 4. Direct-Manipulation Audio Studio Waveform Lanes
                vm.audioTracks.forEach { t ->
                    key(t.id) {
                        AudioTimelineBar(
                            vm = vm,
                            track = t,
                            totalDp = totalDp,
                            dpPerSec = dpPerSec,
                            tick = tick,
                            onTrimming = { trimming = it },
                            openAudioTool = { openTool(Tool.Audio) }
                        )
                    }
                }
            }
        }

        // Left floating CapCut Track Header Gutter (Mute Main Track Audio + Track Lock Toggles)
        if (vm.clips.isNotEmpty()) {
            Column(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 6.dp, top = 26.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xE610131C))
                            .border(0.8.dp, if (allMainMuted) StudioPipCoral else StudioBorder, RoundedCornerShape(8.dp))
                            .clickable {
                                tick()
                                vm.toggleMuteAllMainClips()
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .testTag("timeline_mute_main_track_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            if (allMainMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = if (allMainMuted) "Unmute main track" else "Mute main track",
                            tint = if (allMainMuted) StudioPipCoral else Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                        Text(
                            if (allMainMuted) "Muted" else "Clip",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (allMainMuted) StudioPipCoral else Color.White
                        )
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xE610131C))
                            .border(0.8.dp, if (vm.trackLockedMain) StudioAccentAmber else StudioBorder, RoundedCornerShape(8.dp))
                            .clickable { tick(); vm.trackLockedMain = !vm.trackLockedMain }
                            .padding(5.dp)
                            .testTag("timeline_lock_main_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (vm.trackLockedMain) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = "Lock main track",
                            tint = if (vm.trackLockedMain) StudioAccentAmber else StudioTextSecondary,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
                if (vm.pipClips.isNotEmpty()) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xE610131C))
                            .border(0.8.dp, if (vm.trackLockedPip) StudioAccentAmber else StudioPipCoral.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                            .clickable { tick(); vm.trackLockedPip = !vm.trackLockedPip }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("timeline_lock_pip_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            if (vm.trackLockedPip) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = "Lock PiP track",
                            tint = if (vm.trackLockedPip) StudioAccentAmber else StudioPipCoral,
                            modifier = Modifier.size(11.dp)
                        )
                        Text("PiP", fontSize = 8.sp, color = Color.White)
                    }
                }
                if (vm.audioTracks.isNotEmpty()) {
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xE610131C))
                            .border(0.8.dp, if (vm.trackLockedAudio) StudioAccentAmber else StudioAudioEmerald.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                            .clickable { tick(); vm.trackLockedAudio = !vm.trackLockedAudio }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                            .testTag("timeline_lock_audio_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            if (vm.trackLockedAudio) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = "Lock audio tracks",
                            tint = if (vm.trackLockedAudio) StudioAccentAmber else StudioAudioEmerald,
                            modifier = Modifier.size(11.dp)
                        )
                        Text("Aud", fontSize = 8.sp, color = Color.White)
                    }
                }
            }
        }

        // Fixed Center CapCut Playhead Needle with Live Tenth-Second Timecode Pill
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxHeight()) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(StudioPrimary)
                        .border(0.5.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 1.dp)
                ) {
                    val secTenths = String.format(
                        Locale.US,
                        "%d:%04.1f",
                        (currentTimelineMs / 60000L).coerceAtLeast(0L),
                        ((currentTimelineMs % 60000L).coerceAtLeast(0L)) / 1000f
                    )
                    Text(
                        secTenths,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Box(Modifier.width(2.dp).fillMaxHeight().background(Color.White))
            }
        }
    }
}

@Composable
private fun TimeRuler(widthDp: Dp, dpPerSec: Float, totalSec: Int) {
    val labelPaint = remember {
        NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(190, 155, 163, 184)
            textSize = 23f
            isFakeBoldText = true
        }
    }
    Canvas(Modifier.width(widthDp).height(18.dp)) {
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
                    color = StudioTextSecondary.copy(alpha = 0.75f),
                    start = Offset(x, size.height * 0.48f),
                    end = Offset(x, size.height),
                    strokeWidth = 2f
                )
                val label = String.format(Locale.US, "%d:%02d", s / 60, s % 60)
                drawContext.canvas.nativeCanvas.drawText(label, x + 4f, size.height * 0.72f, labelPaint)
            } else if (dpPerSec >= 35f) {
                drawLine(
                    color = StudioTextSecondary.copy(alpha = 0.35f),
                    start = Offset(x, size.height * 0.72f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.2f
                )
            }
            if (dpPerSec >= 55f) {
                val halfX = ((s + 0.5f) * dpPerSec).dp.toPx()
                if (halfX <= size.width) {
                    drawLine(
                        color = StudioTextSecondary.copy(alpha = 0.25f),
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
    multiSelectMode: Boolean,
    tick: () -> Unit,
    onTrimming: (Boolean) -> Unit
) {
    val sel = c.id == vm.selectedId
    val isBatchSel = c.id in vm.multiSelectedIds
    var dragging by remember { mutableStateOf(false) }

    Box(
        Modifier
            .size(w, 58.dp)
            .alpha(if (dragging) 0.6f else 1f)
            .clip(RoundedCornerShape(8.dp))
            .background(StudioSurfaceElevated)
            .border(
                BorderStroke(
                    if (sel || isBatchSel) 2.dp else 1.dp,
                    when {
                        isBatchSel -> StudioAccentAmber
                        sel -> StudioPrimary
                        else -> StudioBorder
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
                    } else if (!c.isImage) {
                        vm.scrubTo(c, ((off.x / size.width) * c.trimmedMs).toLong())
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
        // Real multi-frame sampled filmstrip across the clip width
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
                    Image(
                        bitmap = frameBmp.asImageBitmap(),
                        contentDescription = "Clip filmstrip frame",
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        contentScale = ContentScale.Crop
                    )
                }
            }
        }
        // Bottom audio waveform strip inside the video clip
        if (!c.isImage && !c.muted) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(17.dp)
                    .background(Color(0x6606070B))
            ) {
                WaveBars(
                    peaks = vm.waves[c.uri.toString()],
                    startMs = c.startMs,
                    endMs = c.endMs,
                    color = Color(0xCC70E4B8),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Top badges (multi-select / group / LUT / REV)
        Row(
            Modifier.align(Alignment.TopStart).padding(start = if (sel) 20.dp else 4.dp, top = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isBatchSel) {
                Box(Modifier.background(StudioAccentAmber, RoundedCornerShape(4.dp)).padding(2.dp)) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = "Batch selected", tint = Color.Black, modifier = Modifier.size(10.dp))
                }
            }
            if (c.groupId != null) {
                Box(Modifier.background(Color(0xCC5B8CFF), RoundedCornerShape(4.dp)).padding(2.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = "Grouped clip", tint = Color.White, modifier = Modifier.size(10.dp))
                }
            }
            if (c.reversed) {
                Box(Modifier.background(StudioPipCoral, RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp)) {
                    Text("REV", fontSize = 8.sp, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
            if (c.lutName != null) {
                Box(Modifier.background(Color(0xCC7B61FF), RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp)) {
                    Text("LUT", fontSize = 8.sp, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Bottom right metadata pill
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = if (sel) 19.dp else 2.dp, bottom = 2.dp)
                .background(Color(0xCC090A0F), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (c.muted) Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = "Muted", tint = StudioPipCoral, modifier = Modifier.size(10.dp))
            if (c.speed != 1f) Text(String.format(Locale.US, "%.1fx", c.speed), fontSize = 9.sp, color = StudioAccentAmber, fontWeight = FontWeight.Bold)
            Text(fmt(c.outputMs), style = MaterialTheme.typography.labelSmall, color = Color.White)
        }

        if (sel) {
            c.keyframes.forEach { k ->
                Box(
                    Modifier
                        .offset(x = w * k.t - 4.dp, y = 4.dp)
                        .size(8.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(StudioAccentAmber)
                )
            }
            // Frame-accurate left trim handle
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .width(18.dp)
                    .fillMaxHeight()
                    .background(StudioPrimary, RoundedCornerShape(topStart = 8.dp, bottomStart = 8.dp))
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
            ) { Box(Modifier.width(2.dp).height(18.dp).background(Color.White, RoundedCornerShape(1.dp))) }

            // Frame-accurate right trim handle
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(18.dp)
                    .fillMaxHeight()
                    .background(StudioPrimary, RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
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
            ) { Box(Modifier.width(2.dp).height(18.dp).background(Color.White, RoundedCornerShape(1.dp))) }
        }
    }
}

/**
 * Interactive CapCut-style Picture-in-Picture timeline bar:
 * - Shows PiP thumbnail filmstrip + layer badge (L1..L4) + label + audio waveform (for unmuted video PiPs)
 * - Supports horizontal drag to reposition [PipClip.offsetMs] with magnetic timeline snapping
 * - Supports left and right trim handles when selected to trim [PipClip.startMs] and [PipClip.endMs]
 */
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
    val isSel = pip.id == vm.selectedPipId
    val xDp = (pip.offsetMs / 1000f) * dpPerSec
    val wDp = maxOf((pip.outputMs / 1000f) * dpPerSec, 64f)
    var dragAccumMs by remember(pip.id) { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .width(maxOf(totalDp, xDp + wDp + 24f).dp)
            .height(34.dp)
    ) {
        Box(
            Modifier
                .offset(x = xDp.dp)
                .width(wDp.dp)
                .height(34.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (isSel) Color(0xFF3E1929) else Color(0xFF2B1420))
                .border(
                    BorderStroke(if (isSel) 1.8.dp else 0.8.dp, if (isSel) Color.White else StudioPipCoral),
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
            // Subtle thumbnail strip background
            vm.pipThumbs[pip.id]?.let { bmp ->
                val count = (wDp / 36f).toInt().coerceIn(1, 12)
                Row(Modifier.fillMaxSize().alpha(0.38f)) {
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

            // Embedded PiP audio waveform along bottom edge when PiP is an unmuted video
            if (!pip.isImage && !pip.muted) {
                WaveBars(
                    peaks = vm.waves[pip.uri.toString()],
                    startMs = pip.startMs,
                    endMs = pip.endMs,
                    color = StudioPipCoral.copy(alpha = 0.85f),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(12.dp)
                )
            }

            // Left label & audio status row
            Row(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = if (isSel) 18.dp else 6.dp, end = if (isSel) 18.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    Modifier
                        .background(StudioPipCoral, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text("PiP L${pip.zIndex}", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Text(
                    pip.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1
                )
                if (!pip.visible) {
                    Icon(
                        Icons.Rounded.VisibilityOff,
                        contentDescription = "PiP track hidden",
                        tint = StudioTextSecondary,
                        modifier = Modifier.size(11.dp)
                    )
                }
                if (!pip.isImage) {
                    Icon(
                        if (pip.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = if (pip.muted) "PiP audio muted" else "PiP audio active",
                        tint = if (pip.muted) StudioTextSecondary else Color.White,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    fmt(pip.outputMs),
                    fontSize = 9.sp,
                    color = Color.White.copy(alpha = 0.85f)
                )
            }

            // Keyframe diamonds on PiP track
            pip.keyframes.forEach { k ->
                Box(
                    Modifier
                        .offset(x = (wDp * k.t).dp - 3.dp, y = 2.dp)
                        .size(6.dp)
                        .clip(RoundedCornerShape(1.5.dp))
                        .background(StudioAccentAmber)
                )
            }

            if (isSel) {
                // Left trim handle for PiP
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .width(14.dp)
                        .fillMaxHeight()
                        .background(StudioPipCoral, RoundedCornerShape(topStart = 7.dp, bottomStart = 7.dp))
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
                ) {
                    Box(Modifier.width(2.dp).height(12.dp).background(Color.White, RoundedCornerShape(1.dp)))
                }

                // Right trim handle for PiP
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .width(14.dp)
                        .fillMaxHeight()
                        .background(StudioPipCoral, RoundedCornerShape(topEnd = 7.dp, bottomEnd = 7.dp))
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
                ) {
                    Box(Modifier.width(2.dp).height(12.dp).background(Color.White, RoundedCornerShape(1.dp)))
                }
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
    val isSel = layer.id == vm.selectedLayerId && clip.id == vm.selectedId
    val xDp = clipStartDp + clipWidthDp * layer.startFrac
    val wDp = maxOf(clipWidthDp * (layer.endFrac - layer.startFrac), 44f)

    Box(
        Modifier
            .offset(x = xDp.dp, y = (rowIdx * 26).dp)
            .width(wDp.dp)
            .height(23.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (isSel) StudioTextIndigo else StudioTextIndigo.copy(alpha = 0.78f))
            .border(
                if (isSel) 1.5.dp else 0.5.dp,
                if (isSel) Color.White else StudioTextIndigo,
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
                    val dFrac = (dx / density) / clipWidthDp.coerceAtLeast(1f)
                    val span = (layer.endFrac - layer.startFrac).coerceIn(0.08f, 1f)
                    val newStart = (layer.startFrac + dFrac).coerceIn(0f, 1f - span)
                    vm.updateLayer(layer.id) { it.copy(startFrac = newStart, endFrac = (newStart + span).coerceAtMost(1f)) }
                }
            }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
            Text(layer.text.take(18), fontSize = 10.sp, maxLines = 1, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun AudioTimelineBar(
    vm: EditorViewModel,
    track: AudioTrack,
    totalDp: Float,
    dpPerSec: Float,
    tick: () -> Unit,
    onTrimming: (Boolean) -> Unit,
    openAudioTool: () -> Unit
) {
    val wave = vm.waves[track.uri.toString()]
    val xDp = minOf(track.offsetMs / 1000f * dpPerSec, maxOf(totalDp - 40f, 0f))
    val left = maxOf(totalDp - xDp, 56f)
    val len = if (wave != null && wave.isNotEmpty()) (wave.size * 0.1f - track.trimStartMs / 1000f) * dpPerSec else left
    val wDp = maxOf(if (track.loop && track.offsetMs == 0L) left else minOf(len, left), 56f)
    var dragAccumMs by remember(track.id) { mutableFloatStateOf(0f) }

    Box(
        Modifier
            .width(maxOf(totalDp, xDp + wDp + 16f).dp)
            .height(30.dp)
    ) {
        Box(
            Modifier
                .offset(x = xDp.dp)
                .width(wDp.dp)
                .height(30.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (track.isVoiceover) Color(0xFF165B5A) else Color(0xFF144B39))
                .border(0.8.dp, StudioAudioEmerald, RoundedCornerShape(6.dp))
                .clickable { openAudioTool() }
                .pointerInput(track.id, dpPerSec, vm.totalMs) {
                    detectHorizontalDragGestures(
                        onDragStart = {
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
                color = StudioAudioEmerald.copy(alpha = 0.85f),
                modifier = Modifier.fillMaxSize()
            )
            Row(
                Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    if (track.isVoiceover) Icons.Rounded.Mic else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
                Text(track.name.take(18), style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Color.White)
                if (track.muted) {
                    Text("M", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = StudioPipCoral)
                }
                if (track.solo) {
                    Text("S", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = StudioAccentAmber)
                }
                if (track.duckingAmount > 0.05f || track.voiceEnhance || track.noiseReduction > 0.05f || track.echoAmount > 0.05f) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = "DSP active", tint = StudioAccentAmber, modifier = Modifier.size(11.dp))
                }
                Spacer(Modifier.weight(1f))
                Text("${(track.volume * 100).toInt()}%", fontSize = 9.sp, color = Color.White.copy(alpha = 0.85f))
            }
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
