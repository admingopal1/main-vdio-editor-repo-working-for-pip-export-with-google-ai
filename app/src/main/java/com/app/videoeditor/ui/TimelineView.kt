package com.app.videoeditor.ui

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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Tool
import com.app.videoeditor.TransitionType
import com.app.videoeditor.fmt
import com.app.videoeditor.ui.theme.StudioAccentAmber
import com.app.videoeditor.ui.theme.StudioAudioEmerald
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
 * Multi-track magnetic timeline:
 * - Time ruler with second ticks
 * - Main video/photo track (drag reorder, trim handles, transition badges, group badges, keyframes)
 * - PiP overlay track lanes (offset-accurate, color-coded coral)
 * - Text & Caption lanes (indigo)
 * - Audio Studio waveform lanes (emerald)
 */
@Composable
fun TimelineView(
    vm: EditorViewModel,
    pos: Long,
    dpPerSec: Float,
    tick: () -> Unit,
    onAdd: () -> Unit,
    openTool: (Tool) -> Unit
) {
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    var expected by remember { mutableIntStateOf(-1) }
    var trimming by remember { mutableStateOf(false) }

    val widths = vm.clips.map { maxOf((it.outputMs / 1000f) * dpPerSec, 56f) }
    val starts = ArrayList<Float>().also { l ->
        var x = 0f
        widths.forEach { w -> l.add(x); x += w + 4f }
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

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .background(StudioSurface)
            .border(0.5.dp, StudioBorder)
    ) {
        val half = maxWidth / 2
        Box(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(vertical = 6.dp)) {
            Column(Modifier.padding(start = half, end = half), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                // Time ruler ticks
                val totalSec = ((vm.totalMs / 1000L) + 2L).coerceAtLeast(4L).toInt()
                val rulerWidthDp = maxOf(totalDp, totalSec * dpPerSec)
                TimeRuler(rulerWidthDp.dp, dpPerSec, totalSec)

                // 1. Main video & photo track
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    vm.clips.forEachIndexed { i, c ->
                        key(c.id) {
                            ClipTile(vm, c, widths[i].dp, dpPerSec, tick) { trimming = it }
                        }
                    }
                    Box(
                        Modifier
                            .size(48.dp, 58.dp)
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

                // 2. Picture-in-Picture overlay lanes
                if (vm.pipClips.isNotEmpty()) {
                    vm.pipClips.sortedByDescending { it.zIndex }.forEach { pip ->
                        val isSel = pip.id == vm.selectedPipId
                        val x = (pip.offsetMs / 1000f) * dpPerSec
                        val w = maxOf((pip.outputMs / 1000f) * dpPerSec, 52f)
                        Box(
                            Modifier
                                .width(maxOf(totalDp, x + w).dp)
                                .height(26.dp)
                        ) {
                            Row(
                                Modifier
                                    .offset(x = x.dp)
                                    .width(w.dp)
                                    .height(26.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSel) StudioPipCoral else StudioPipCoral.copy(alpha = 0.72f))
                                    .border(
                                        if (isSel) 1.5.dp else 0.5.dp,
                                        if (isSel) Color.White else StudioPipCoral,
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable {
                                        vm.selectedPipId = pip.id
                                        openTool(Tool.Pip)
                                    }
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                                Text(
                                    "L${pip.zIndex} ${pip.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // 3. Text & Caption track
                if (vm.clips.any { it.layers.isNotEmpty() }) {
                    val rows = vm.clips.maxOf { minOf(it.layers.size, 3) }.coerceAtLeast(1)
                    Box(Modifier.width(totalDp.dp).height((rows * 24).dp)) {
                        vm.clips.forEachIndexed { i, c ->
                            c.layers.forEachIndexed { li, l ->
                                val x = starts[i] + widths[i] * l.startFrac
                                val w = maxOf(widths[i] * (l.endFrac - l.startFrac), 36f)
                                Row(
                                    Modifier
                                        .offset(x = x.dp, y = ((li % 3) * 24).dp)
                                        .width(w.dp)
                                        .height(22.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(StudioTextIndigo)
                                        .clickable {
                                            vm.selectedId = c.id
                                            vm.selectedLayerId = l.id
                                            openTool(Tool.Text)
                                        }
                                        .padding(horizontal = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(Icons.Rounded.Subtitles, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                                    Text(l.text.take(14), fontSize = 10.sp, maxLines = 1, color = Color.White)
                                }
                            }
                        }
                    }
                }

                // 4. Audio Studio waveform lanes
                vm.audioTracks.forEach { t ->
                    val wave = vm.waves[t.uri.toString()]
                    val x = minOf(t.offsetMs / 1000f * dpPerSec, maxOf(totalDp - 40f, 0f))
                    val left = maxOf(totalDp - x, 48f)
                    val len = if (wave != null && wave.isNotEmpty()) (wave.size * 0.1f - t.trimStartMs / 1000f) * dpPerSec else left
                    val w = maxOf(if (t.loop && t.offsetMs == 0L) left else minOf(len, left), 48f)
                    Box(
                        Modifier
                            .offset(x = x.dp)
                            .width(w.dp)
                            .height(28.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (t.isVoiceover) Color(0xFF1A7F7D) else StudioAudioEmerald)
                            .clickable { openTool(Tool.Audio) },
                        contentAlignment = Alignment.CenterStart
                    ) {
                        WaveBars(wave, t.trimStartMs, t.trimStartMs + (w / dpPerSec * 1000f).toLong(), Color(0x99FFFFFF), Modifier.fillMaxSize())
                        Row(
                            Modifier.padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                            Text(t.name.take(22), style = MaterialTheme.typography.labelSmall, maxLines = 1, color = Color.White)
                        }
                    }
                }
            }
        }

        // Fixed center playhead with amber diamond cap
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxHeight()) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(Color.White))
                Box(Modifier.width(2.dp).fillMaxHeight().background(Color.White))
            }
        }
    }
}

@Composable
private fun TimeRuler(widthDp: Dp, dpPerSec: Float, totalSec: Int) {
    Canvas(Modifier.width(widthDp).height(14.dp)) {
        val stepSec = when {
            dpPerSec < 22f -> 5
            dpPerSec < 45f -> 2
            else -> 1
        }
        for (s in 0..totalSec step stepSec) {
            val x = (s * dpPerSec).dp.toPx()
            if (x > size.width) break
            drawLine(
                color = StudioTextSecondary.copy(alpha = 0.55f),
                start = Offset(x, size.height * 0.3f),
                end = Offset(x, size.height),
                strokeWidth = 1.5f
            )
        }
    }
}

@Composable
private fun ClipTile(
    vm: EditorViewModel,
    c: Clip,
    w: Dp,
    dpPerSec: Float,
    tick: () -> Unit,
    onTrimming: (Boolean) -> Unit
) {
    val sel = c.id == vm.selectedId
    var dragging by remember { mutableStateOf(false) }

    Box(
        Modifier
            .size(w, 58.dp)
            .alpha(if (dragging) 0.6f else 1f)
            .clip(RoundedCornerShape(8.dp))
            .background(StudioSurfaceElevated)
            .border(
                BorderStroke(if (sel) 2.dp else 1.dp, if (sel) StudioPrimary else StudioBorder),
                RoundedCornerShape(8.dp)
            )
            .pointerInput(c.id, sel, c.trimmedMs) {
                detectTapGestures { off ->
                    if (!sel) { vm.selectedId = c.id; vm.stopPlayAll() }
                    else if (!c.isImage) vm.scrubTo(c, ((off.x / size.width) * c.trimmedMs).toLong())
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
        vm.thumbs[c.id]?.let {
            Image(it.asImageBitmap(), contentDescription = "Clip thumbnail", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        if (!c.isImage && !c.muted) {
            WaveBars(vm.waves[c.uri.toString()], c.startMs, c.endMs, Color(0xBBFFFFFF), Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(18.dp))
        }

        // Top badges (group / transition)
        Row(
            Modifier.align(Alignment.TopStart).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (c.groupId != null) {
                Box(Modifier.background(Color(0xCC5B8CFF), RoundedCornerShape(4.dp)).padding(2.dp)) {
                    Icon(Icons.Rounded.Link, contentDescription = "Grouped clip", tint = Color.White, modifier = Modifier.size(10.dp))
                }
            }
            if (c.transitionType != TransitionType.None && c.transitionMs > 0L) {
                Box(Modifier.background(Color(0xCCFFB84D), RoundedCornerShape(4.dp)).padding(horizontal = 3.dp, vertical = 1.dp)) {
                    Text(c.transitionType.label.take(4), fontSize = 8.sp, color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
        }

        // Bottom right metadata pill
        Row(
            Modifier
                .align(Alignment.BottomEnd)
                .background(Color(0xB3090A0F), RoundedCornerShape(topStart = 5.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (c.muted) Icon(Icons.Rounded.VolumeOff, contentDescription = "Muted", tint = Color.White, modifier = Modifier.size(10.dp))
            if (c.speed != 1f) Text(String.format(Locale.US, "%.1fx", c.speed), fontSize = 9.sp, color = StudioAccentAmber)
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
