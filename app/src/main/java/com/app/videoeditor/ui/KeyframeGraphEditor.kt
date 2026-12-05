package com.app.videoeditor.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.app.videoeditor.BEZIER_CURVE_PRESETS
import com.app.videoeditor.Clip
import com.app.videoeditor.Ease
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Keyframe
import com.app.videoeditor.KeyframeGraphEngine
import com.app.videoeditor.KeyframeProperty
import com.app.videoeditor.KeyframeTargetKind
import com.app.videoeditor.R
import com.app.videoeditor.ui.theme.LocalStudioColors
import com.app.videoeditor.ui.theme.StudioColors
import java.util.Locale
import kotlin.math.hypot

/**
 * Phase 3A Professional Keyframe Graph Editor built on the Obsidian Frame design system.
 * Supports Main Clip (video & photo), PiP layers, and Text/Caption layers with live timeline sync.
 */
@Composable
fun KeyframeGraphEditor(
    vm: EditorViewModel,
    clip: Clip,
    selIndex: Int,
    onSelIndex: (Int) -> Unit,
    targetKind: KeyframeTargetKind = KeyframeTargetKind.Clip,
    onTargetKindChange: (KeyframeTargetKind) -> Unit = {}
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current

    val activePip = vm.selectedPip ?: vm.pipClips.firstOrNull()
    val activeLayer = clip.layers.firstOrNull { it.id == vm.selectedLayerId } ?: clip.layers.firstOrNull()
    val resolvedTarget = when (targetKind) {
        KeyframeTargetKind.Pip -> if (activePip != null) KeyframeTargetKind.Pip else KeyframeTargetKind.Clip
        KeyframeTargetKind.Caption -> if (activeLayer != null) KeyframeTargetKind.Caption else KeyframeTargetKind.Clip
        KeyframeTargetKind.Clip -> KeyframeTargetKind.Clip
    }

    var activeProp by remember { mutableStateOf(KeyframeProperty.Scale) }
    var showGhostCurves by remember { mutableStateOf(true) }
    var showAllSliders by remember { mutableStateOf(false) }
    var showTimestampDialog by remember { mutableStateOf(false) }

    // Resolve target keyframes, duration, and live normalized playhead position
    val keyframes: List<Keyframe> = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> clip.keyframes.sortedBy { it.t }
        KeyframeTargetKind.Pip -> activePip?.keyframes?.sortedBy { it.t }.orEmpty()
        KeyframeTargetKind.Caption -> activeLayer?.keyframes?.sortedBy { it.t }.orEmpty()
    }
    val durationMs: Long = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> clip.outputMs.coerceAtLeast(100L)
        KeyframeTargetKind.Pip -> (activePip?.outputMs ?: 1000L).coerceAtLeast(100L)
        KeyframeTargetKind.Caption -> {
            val span = ((activeLayer?.endFrac ?: 1f) - (activeLayer?.startFrac ?: 0f)).coerceAtLeast(0.05f)
            (clip.outputMs * span).toLong().coerceAtLeast(100L)
        }
    }
    val playheadFrac: Float = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> {
            val dur = (if (clip.isImage) clip.outputMs else clip.trimmedMs).coerceAtLeast(1L)
            (vm.playbackClock.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
        }
        KeyframeTargetKind.Pip -> {
            val p = activePip
            if (p != null && p.outputMs > 0L) {
                ((vm.playbackClock.projectPositionMs - p.offsetMs).toFloat() / p.outputMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
        }
        KeyframeTargetKind.Caption -> {
            val l = activeLayer
            if (l != null) {
                val dur = (if (clip.isImage) clip.outputMs else clip.trimmedMs).coerceAtLeast(1L)
                val clipFrac = (vm.playbackClock.positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                val span = (l.endFrac - l.startFrac).coerceAtLeast(0.01f)
                ((clipFrac - l.startFrac) / span).coerceIn(0f, 1f)
            } else 0f
        }
    }

    fun seekToFrac(frac: Float) {
        when (resolvedTarget) {
            KeyframeTargetKind.Clip -> vm.seekToClipFrac(clip, frac)
            KeyframeTargetKind.Pip -> activePip?.let { vm.seekToPipFrac(it, frac) }
            KeyframeTargetKind.Caption -> activeLayer?.let { vm.seekToCaptionFrac(clip, it, frac) }
        }
    }

    fun upsertAt(frac: Float): Int = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> vm.upsertClipKeyframe(frac)
        KeyframeTargetKind.Pip -> activePip?.let { vm.upsertPipKeyframe(it.id, frac) } ?: 0
        KeyframeTargetKind.Caption -> activeLayer?.let { vm.upsertTextKeyframe(it.id, frac) } ?: 0
    }

    fun updateTracked(index: Int, transform: (Keyframe) -> Keyframe): Int = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> vm.updateClipKeyframeTracked(index, transform)
        KeyframeTargetKind.Pip -> activePip?.let { vm.updatePipKeyframeTracked(it.id, index, transform) } ?: 0
        KeyframeTargetKind.Caption -> activeLayer?.let { vm.updateTextKeyframeTracked(it.id, index, transform) } ?: 0
    }

    fun duplicateTracked(index: Int): Int = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> vm.duplicateClipKeyframeTracked(index)
        KeyframeTargetKind.Pip -> activePip?.let { vm.duplicatePipKeyframe(it.id, index) } ?: 0
        KeyframeTargetKind.Caption -> activeLayer?.let { vm.duplicateTextKeyframe(it.id, index) } ?: 0
    }

    fun deleteTracked(index: Int): Int = when (resolvedTarget) {
        KeyframeTargetKind.Clip -> vm.deleteClipKeyframeTracked(index)
        KeyframeTargetKind.Pip -> activePip?.let { vm.deletePipKeyframeTracked(it.id, index) } ?: 0
        KeyframeTargetKind.Caption -> activeLayer?.let { vm.deleteTextKeyframeTracked(it.id, index) } ?: 0
    }

    val safeSel = if (keyframes.isEmpty()) 0 else selIndex.coerceIn(0, keyframes.lastIndex)
    val selectedKf = keyframes.getOrNull(safeSel)
    val prevIdx = KeyframeGraphEngine.findPreviousIndex(keyframes, playheadFrac)
    val nextIdx = KeyframeGraphEngine.findNextIndex(keyframes, playheadFrac)
    val atPlayheadIdx = KeyframeGraphEngine.findIndexAtPlayhead(keyframes, playheadFrac)
    val activeAccent = propertyAccentColor(activeProp, colors)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("keyframe_graph_editor")) {
        // 1. Target Switcher (shown whenever PiP or Caption layers exist)
        if (activePip != null || activeLayer != null) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = resolvedTarget == KeyframeTargetKind.Clip,
                    onClick = { onTargetKindChange(KeyframeTargetKind.Clip); onSelIndex(0) },
                    label = { Text("Main Clip") },
                    modifier = Modifier.testTag("kf_target_clip")
                )
                if (activePip != null) {
                    FilterChip(
                        selected = resolvedTarget == KeyframeTargetKind.Pip,
                        onClick = { onTargetKindChange(KeyframeTargetKind.Pip); onSelIndex(0) },
                        label = { Text("PiP: ${activePip.label.take(12)}") },
                        modifier = Modifier.testTag("kf_target_pip")
                    )
                }
                if (activeLayer != null) {
                    FilterChip(
                        selected = resolvedTarget == KeyframeTargetKind.Caption,
                        onClick = { onTargetKindChange(KeyframeTargetKind.Caption); onSelIndex(0) },
                        label = { Text("Text: ${activeLayer.text.take(10)}") },
                        modifier = Modifier.testTag("kf_target_caption")
                    )
                }
            }
        }

        // 2. Animation Transport & Keyframe Bar (Prev / Add / Next / Duplicate / Delete)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.bg)
                .border(0.8.dp, colors.border, RoundedCornerShape(10.dp))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    val idx = prevIdx ?: if (keyframes.isNotEmpty()) 0 else return@IconButton
                    onSelIndex(idx)
                    seekToFrac(keyframes[idx].t)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                enabled = prevIdx != null,
                modifier = Modifier.testTag("kf_prev_button")
            ) {
                Icon(
                    Icons.Rounded.SkipPrevious,
                    contentDescription = stringResource(R.string.kf_prev),
                    tint = if (prevIdx != null) colors.keyframeAccent else colors.textSecondary.copy(alpha = 0.35f)
                )
            }
            IconButton(
                onClick = {
                    val newIdx = upsertAt(playheadFrac)
                    onSelIndex(newIdx)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                modifier = Modifier.testTag("kf_add_button")
            ) {
                Icon(
                    Icons.Rounded.Add,
                    contentDescription = stringResource(R.string.kf_add),
                    tint = if (atPlayheadIdx != null) colors.tallyAccent else colors.keyframeAccent
                )
            }
            IconButton(
                onClick = {
                    val idx = nextIdx ?: return@IconButton
                    onSelIndex(idx)
                    seekToFrac(keyframes[idx].t)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                enabled = nextIdx != null,
                modifier = Modifier.testTag("kf_next_button")
            ) {
                Icon(
                    Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.kf_next),
                    tint = if (nextIdx != null) colors.keyframeAccent else colors.textSecondary.copy(alpha = 0.35f)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = selectedKf != null) { showTimestampDialog = true }
                    .padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val playMs = KeyframeGraphEngine.fracToTimestampMs(playheadFrac, durationMs)
                val statusTop = if (selectedKf != null) {
                    "KF ${safeSel + 1}/${keyframes.size} · ${activeProp.format(activeProp.read(selectedKf))}"
                } else {
                    "No keyframes · tap +"
                }
                Text(
                    statusTop,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selectedKf != null) activeAccent else colors.textSecondary,
                    maxLines = 1
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        KeyframeGraphEngine.formatTimestampPrecise(
                            selectedKf?.let { KeyframeGraphEngine.fracToTimestampMs(it.t, durationMs) } ?: playMs
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary
                    )
                    if (selectedKf != null) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(11.dp), tint = colors.textSecondary)
                    }
                }
            }
            IconButton(
                onClick = {
                    val newIdx = duplicateTracked(safeSel)
                    onSelIndex(newIdx)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                },
                enabled = selectedKf != null,
                modifier = Modifier.testTag("kf_duplicate_button")
            ) {
                Icon(
                    Icons.Rounded.ContentCopy,
                    contentDescription = stringResource(R.string.kf_duplicate),
                    tint = if (selectedKf != null) colors.textPrimary else colors.textSecondary.copy(alpha = 0.35f)
                )
            }
            IconButton(
                onClick = {
                    val nextSel = deleteTracked(safeSel)
                    onSelIndex(nextSel)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                },
                enabled = selectedKf != null,
                modifier = Modifier.testTag("kf_delete_button")
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = stringResource(R.string.kf_delete),
                    tint = if (selectedKf != null) colors.danger else colors.textSecondary.copy(alpha = 0.35f)
                )
            }
        }

        // 3. Property Channel Selector Pills
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KeyframeProperty.values().forEach { prop ->
                val accent = propertyAccentColor(prop, colors)
                FilterChip(
                    selected = activeProp == prop,
                    onClick = { activeProp = prop },
                    label = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(7.dp).background(accent, CircleShape))
                            Text(prop.shortLabel)
                        }
                    },
                    modifier = Modifier.testTag("kf_prop_${prop.name}")
                )
            }
            FilterChip(
                selected = showGhostCurves,
                onClick = { showGhostCurves = !showGhostCurves },
                label = { Text("Ghost") },
                modifier = Modifier.testTag("kf_ghost_toggle")
            )
        }

        // 4. Interactive Value Graph & Keyframe Timeline Canvas
        KeyframeValueGraphCanvas(
            keyframes = keyframes,
            selectedIndex = safeSel,
            activeProperty = activeProp,
            playheadFrac = playheadFrac,
            durationMs = durationMs,
            showGhostCurves = showGhostCurves,
            accentColor = activeAccent,
            onSelectAndSeek = { idx ->
                onSelIndex(idx)
                keyframes.getOrNull(idx)?.let { seekToFrac(it.t) }
            },
            onDragKeyframe = { idx, newT, newVal ->
                val trackedIdx = updateTracked(idx) { kf ->
                    activeProp.write(kf.copy(t = newT), newVal)
                }
                onSelIndex(trackedIdx)
                seekToFrac(newT)
                trackedIdx
            },
            onScrubPlayhead = { frac ->
                seekToFrac(frac)
                KeyframeGraphEngine.findIndexAtPlayhead(keyframes, frac)?.let { onSelIndex(it) }
            },
            onDoubleTapAdd = { frac, value ->
                val insertedIdx = upsertAt(frac)
                val trackedIdx = updateTracked(insertedIdx) { kf -> activeProp.write(kf, value) }
                onSelIndex(trackedIdx)
                seekToFrac(frac)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
        )

        // 5. Keyframe Diamond Rail & Quick Utilities
        if (keyframes.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                keyframes.forEachIndexed { idx, kf ->
                    val kfMs = KeyframeGraphEngine.fracToTimestampMs(kf.t, durationMs)
                    FilterChip(
                        selected = idx == safeSel,
                        onClick = {
                            onSelIndex(idx)
                            seekToFrac(kf.t)
                        },
                        label = { Text("◆ ${KeyframeGraphEngine.formatTimestampShort(kfMs)}") },
                        modifier = Modifier.testTag("kf_node_chip_$idx")
                    )
                }
            }
        }

        // 6. Selected Keyframe Precision Controls (Timestamp Nudge, Active Property, Easing & Bézier)
        if (selectedKf != null) {
            val selectedMs = KeyframeGraphEngine.fracToTimestampMs(selectedKf.t, durationMs)
            // Precision timestamp nudge strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.panel)
                    .border(0.6.dp, colors.border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = {
                        val nextMs = (selectedMs - 100L).coerceAtLeast(0L)
                        val newFrac = KeyframeGraphEngine.timestampMsToFrac(nextMs, durationMs)
                        val idx = updateTracked(safeSel) { it.copy(t = newFrac) }
                        onSelIndex(idx); seekToFrac(newFrac)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("kf_nudge_minus_100")
                ) { Text("-0.1s", style = MaterialTheme.typography.labelSmall) }
                TextButton(
                    onClick = {
                        val nextMs = (selectedMs - 33L).coerceAtLeast(0L)
                        val newFrac = KeyframeGraphEngine.timestampMsToFrac(nextMs, durationMs)
                        val idx = updateTracked(safeSel) { it.copy(t = newFrac) }
                        onSelIndex(idx); seekToFrac(newFrac)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("kf_nudge_minus_frame")
                ) { Text("-1f", style = MaterialTheme.typography.labelSmall) }
                TextButton(
                    onClick = { showTimestampDialog = true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("kf_edit_timestamp_button")
                ) {
                    Text(
                        KeyframeGraphEngine.formatTimestampPrecise(selectedMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.keyframeAccent,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                TextButton(
                    onClick = {
                        val nextMs = (selectedMs + 33L).coerceAtMost(durationMs)
                        val newFrac = KeyframeGraphEngine.timestampMsToFrac(nextMs, durationMs)
                        val idx = updateTracked(safeSel) { it.copy(t = newFrac) }
                        onSelIndex(idx); seekToFrac(newFrac)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("kf_nudge_plus_frame")
                ) { Text("+1f", style = MaterialTheme.typography.labelSmall) }
                TextButton(
                    onClick = {
                        val nextMs = (selectedMs + 100L).coerceAtMost(durationMs)
                        val newFrac = KeyframeGraphEngine.timestampMsToFrac(nextMs, durationMs)
                        val idx = updateTracked(safeSel) { it.copy(t = newFrac) }
                        onSelIndex(idx); seekToFrac(newFrac)
                    },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("kf_nudge_plus_100")
                ) { Text("+0.1s", style = MaterialTheme.typography.labelSmall) }
            }

            // Active channel precision slider
            StudioPrecisionSlider(
                label = activeProp.label,
                value = activeProp.read(selectedKf),
                range = activeProp.minValue..activeProp.maxValue,
                shown = activeProp.format(activeProp.read(selectedKf)),
                defaultValue = activeProp.defaultValue
            ) { v ->
                val idx = updateTracked(safeSel) { activeProp.write(it, v) }
                onSelIndex(idx)
            }

            // Interpolation curve selector (Linear, Ease In-Out, Ease In, Ease Out, Bézier)
            Text("Interpolation Curve", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Ease.values().forEach { e ->
                    FilterChip(
                        selected = selectedKf.ease == e,
                        onClick = {
                            val idx = updateTracked(safeSel) { it.copy(ease = e) }
                            onSelIndex(idx)
                        },
                        label = { Text(e.label) },
                        modifier = Modifier.testTag("kf_ease_${e.name}")
                    )
                }
            }

            // Interactive Cubic Bézier handle canvas & presets
            if (selectedKf.ease == Ease.Bezier) {
                InteractiveBezierHandleEditor(
                    cx1 = selectedKf.cx1,
                    cy1 = selectedKf.cy1,
                    cx2 = selectedKf.cx2,
                    cy2 = selectedKf.cy2,
                    accentColor = activeAccent,
                    onUpdateHandles = { x1, y1, x2, y2 ->
                        val idx = updateTracked(safeSel) {
                            it.copy(cx1 = x1, cy1 = y1, cx2 = x2, cy2 = y2)
                        }
                        onSelIndex(idx)
                    }
                )
            }

            // Expandable All Properties Sliders
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showAllSliders = !showAllSliders }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "All Keyframe Channels",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textSecondary
                )
                Icon(
                    if (showAllSliders) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (showAllSliders) "Collapse all channels" else "Expand all channels",
                    tint = colors.textSecondary
                )
            }
            if (showAllSliders) {
                KeyframeProperty.values().filter { it != activeProp }.forEach { prop ->
                    StudioPrecisionSlider(
                        label = prop.label,
                        value = prop.read(selectedKf),
                        range = prop.minValue..prop.maxValue,
                        shown = prop.format(prop.read(selectedKf)),
                        defaultValue = prop.defaultValue
                    ) { v ->
                        val idx = updateTracked(safeSel) { prop.write(it, v) }
                        onSelIndex(idx)
                    }
                }
            }
        }

        // 7. Batch Actions & Quick Motion Presets
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AssistChip(
                onClick = {
                    when (resolvedTarget) {
                        KeyframeTargetKind.Clip -> vm.copyClipKeyframes()
                        KeyframeTargetKind.Pip -> activePip?.let { vm.copyPipKeyframes(it.id) }
                        KeyframeTargetKind.Caption -> activeLayer?.let { vm.copyTextKeyframes(it.id) }
                    }
                },
                enabled = keyframes.isNotEmpty(),
                label = { Text("Copy") },
                modifier = Modifier.testTag("kf_copy_button")
            )
            AssistChip(
                onClick = {
                    when (resolvedTarget) {
                        KeyframeTargetKind.Clip -> vm.pasteClipKeyframes()
                        KeyframeTargetKind.Pip -> activePip?.let { vm.pastePipKeyframes(it.id) }
                        KeyframeTargetKind.Caption -> activeLayer?.let { vm.pasteTextKeyframes(it.id) }
                    }
                    onSelIndex(0)
                },
                enabled = vm.copiedKeyframes.isNotEmpty(),
                label = { Text("Paste") },
                modifier = Modifier.testTag("kf_paste_button")
            )
            AssistChip(
                onClick = {
                    when (resolvedTarget) {
                        KeyframeTargetKind.Clip -> vm.reverseKeyframes()
                        KeyframeTargetKind.Pip -> activePip?.let { vm.reversePipKeyframes(it.id) }
                        KeyframeTargetKind.Caption -> activeLayer?.let { vm.reverseTextKeyframes(it.id) }
                    }
                    onSelIndex(0)
                },
                enabled = keyframes.size >= 2,
                label = { Text("Reverse") },
                modifier = Modifier.testTag("kf_reverse_button")
            )
            OutlinedButton(
                onClick = {
                    when (resolvedTarget) {
                        KeyframeTargetKind.Clip -> vm.clearKeyframes()
                        KeyframeTargetKind.Pip -> activePip?.let { vm.clearPipKeyframes(it.id) }
                        KeyframeTargetKind.Caption -> activeLayer?.let { vm.clearTextKeyframes(it.id) }
                    }
                    onSelIndex(0)
                },
                enabled = keyframes.isNotEmpty(),
                modifier = Modifier.testTag("kf_clear_button")
            ) { Text("Clear") }
        }

        if (resolvedTarget == KeyframeTargetKind.Clip) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Pop in", "Slide in", "Spin in", "Slow zoom").forEachIndexed { idx, name ->
                    AssistChip(
                        onClick = { vm.applyKfPreset(idx); onSelIndex(0); seekToFrac(0f) },
                        label = { Text(name) },
                        modifier = Modifier.testTag("kf_preset_$idx")
                    )
                }
            }
        }
    }

    // Exact Timestamp Entry Dialog
    if (showTimestampDialog && selectedKf != null) {
        TimestampEditDialog(
            initialMs = KeyframeGraphEngine.fracToTimestampMs(selectedKf.t, durationMs),
            durationMs = durationMs,
            onDismiss = { showTimestampDialog = false },
            onConfirmMs = { targetMs ->
                val newFrac = KeyframeGraphEngine.timestampMsToFrac(targetMs, durationMs)
                val tracked = updateTracked(safeSel) { it.copy(t = newFrac) }
                onSelIndex(tracked)
                seekToFrac(newFrac)
                showTimestampDialog = false
            }
        )
    }
}

@Composable
private fun KeyframeValueGraphCanvas(
    keyframes: List<Keyframe>,
    selectedIndex: Int,
    activeProperty: KeyframeProperty,
    playheadFrac: Float,
    durationMs: Long,
    showGhostCurves: Boolean,
    accentColor: Color,
    onSelectAndSeek: (Int) -> Unit,
    onDragKeyframe: (Int, Float, Float) -> Int,
    onScrubPlayhead: (Float) -> Unit,
    onDoubleTapAdd: (Float, Float) -> Unit
) {
    val colors = LocalStudioColors.current
    val currentKfs by rememberUpdatedState(keyframes)
    val currentProp by rememberUpdatedState(activeProperty)
    val currentOnDrag by rememberUpdatedState(onDragKeyframe)
    val currentOnScrub by rememberUpdatedState(onScrubPlayhead)
    val currentOnSelect by rememberUpdatedState(onSelectAndSeek)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTapAdd)

    var draggedIdx by remember { mutableIntStateOf(-1) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.stage)
            .border(1.dp, colors.border, RoundedCornerShape(12.dp))
            .padding(8.dp)
            .testTag("kf_graph_canvas_card")
    ) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "${activeProperty.label} (${activeProperty.format(activeProperty.maxValue)})",
                style = MaterialTheme.typography.labelSmall,
                color = accentColor
            )
            Text(
                "Drag ◆ · Double-tap to add",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.bg.copy(alpha = 0.65f))
                .pointerInput(activeProperty) {
                    detectTapGestures(
                        onTap = { pos ->
                            val padX = 16.dp.toPx()
                            val padY = 14.dp.toPx()
                            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val hitR = 26.dp.toPx()
                            val hit = currentKfs.indexOfFirst { kf ->
                                val nx = padX + kf.t.coerceIn(0f, 1f) * plotW
                                val ny = padY + (1f - currentProp.toNormalized(currentProp.read(kf))) * plotH
                                hypot(pos.x - nx, pos.y - ny) <= hitR
                            }
                            if (hit >= 0) {
                                currentOnSelect(hit)
                            } else {
                                val frac = ((pos.x - padX) / plotW).coerceIn(0f, 1f)
                                currentOnScrub(frac)
                            }
                        },
                        onDoubleTap = { pos ->
                            val padX = 16.dp.toPx()
                            val padY = 14.dp.toPx()
                            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val frac = ((pos.x - padX) / plotW).coerceIn(0f, 1f)
                            val normY = (1f - ((pos.y - padY) / plotH)).coerceIn(0f, 1f)
                            currentOnDoubleTap(frac, currentProp.fromNormalized(normY))
                        }
                    )
                }
                .pointerInput(activeProperty) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val padX = 16.dp.toPx()
                            val padY = 14.dp.toPx()
                            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val hitR = 30.dp.toPx()
                            var best = -1
                            var bestD = hitR
                            currentKfs.forEachIndexed { idx, kf ->
                                val nx = padX + kf.t.coerceIn(0f, 1f) * plotW
                                val ny = padY + (1f - currentProp.toNormalized(currentProp.read(kf))) * plotH
                                val d = hypot(start.x - nx, start.y - ny)
                                if (d < bestD) {
                                    bestD = d
                                    best = idx
                                }
                            }
                            draggedIdx = best
                            if (best >= 0) {
                                currentOnSelect(best)
                            } else {
                                currentOnScrub(((start.x - padX) / plotW).coerceIn(0f, 1f))
                            }
                        },
                        onDragEnd = { draggedIdx = -1 },
                        onDragCancel = { draggedIdx = -1 },
                        onDrag = { change, _ ->
                            change.consume()
                            val padX = 16.dp.toPx()
                            val padY = 14.dp.toPx()
                            val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                            val plotH = (size.height - padY * 2f).coerceAtLeast(1f)
                            val frac = ((change.position.x - padX) / plotW).coerceIn(0f, 1f)
                            if (draggedIdx >= 0) {
                                val normY = (1f - ((change.position.y - padY) / plotH)).coerceIn(0f, 1f)
                                draggedIdx = currentOnDrag(draggedIdx, frac, currentProp.fromNormalized(normY))
                            } else {
                                currentOnScrub(frac)
                            }
                        }
                    )
                }
                .testTag("kf_graph_canvas")
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val padX = 16.dp.toPx()
                val padY = 14.dp.toPx()
                val plotW = (size.width - padX * 2f).coerceAtLeast(1f)
                val plotH = (size.height - padY * 2f).coerceAtLeast(1f)

                fun toX(t: Float) = padX + t.coerceIn(0f, 1f) * plotW
                fun toY(prop: KeyframeProperty, v: Float) = padY + (1f - prop.toNormalized(v)) * plotH

                // Calibrated gridlines (4 horizontal + 4 vertical divisions)
                for (i in 0..4) {
                    val y = padY + plotH * (i / 4f)
                    drawLine(colors.border.copy(alpha = 0.55f), Offset(padX, y), Offset(padX + plotW, y), 1f)
                    val x = padX + plotW * (i / 4f)
                    drawLine(colors.border.copy(alpha = 0.45f), Offset(x, padY), Offset(x, padY + plotH), 1f)
                }

                // Default baseline dashed line
                val defY = toY(activeProperty, activeProperty.defaultValue)
                drawLine(
                    color = colors.textSecondary.copy(alpha = 0.45f),
                    start = Offset(padX, defY),
                    end = Offset(padX + plotW, defY),
                    strokeWidth = 1.4f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                )

                // Optional subtle ghost curves for other animated properties
                if (showGhostCurves && keyframes.size >= 2) {
                    KeyframeProperty.values().filter { it != activeProperty }.forEach { ghostProp ->
                        val gSamples = KeyframeGraphEngine.sampleCurve(keyframes, ghostProp, sampleCount = 48)
                        val gPath = Path()
                        gSamples.forEachIndexed { idx, (t, v) ->
                            val px = toX(t); val py = toY(ghostProp, v)
                            if (idx == 0) gPath.moveTo(px, py) else gPath.lineTo(px, py)
                        }
                        drawPath(
                            path = gPath,
                            color = propertyAccentColor(ghostProp, colors).copy(alpha = 0.22f),
                            style = Stroke(width = 1.6f, cap = StrokeCap.Round)
                        )
                    }
                }

                // Active property curve + translucent fill
                val samples = KeyframeGraphEngine.sampleCurve(keyframes, activeProperty, sampleCount = 96)
                if (samples.size >= 2) {
                    val curvePath = Path()
                    val fillPath = Path()
                    samples.forEachIndexed { idx, (t, v) ->
                        val px = toX(t); val py = toY(activeProperty, v)
                        if (idx == 0) {
                            curvePath.moveTo(px, py)
                            fillPath.moveTo(px, padY + plotH)
                            fillPath.lineTo(px, py)
                        } else {
                            curvePath.lineTo(px, py)
                            fillPath.lineTo(px, py)
                        }
                    }
                    fillPath.lineTo(toX(samples.last().first), padY + plotH)
                    fillPath.close()
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(accentColor.copy(alpha = 0.24f), Color.Transparent),
                            startY = padY,
                            endY = padY + plotH
                        )
                    )
                    drawPath(
                        path = curvePath,
                        color = accentColor,
                        style = Stroke(width = 3.2f, cap = StrokeCap.Round)
                    )
                }

                // Vertical playhead line + top indicator cap
                val phX = toX(playheadFrac)
                drawLine(colors.tallyAccent, Offset(phX, 2f), Offset(phX, size.height - 2f), strokeWidth = 2.2f)
                drawCircle(colors.tallyAccent, radius = 4.5.dp.toPx(), center = Offset(phX, padY * 0.55f))

                // Diamond keyframe nodes
                keyframes.forEachIndexed { idx, kf ->
                    val cx = toX(kf.t)
                    val cy = toY(activeProperty, activeProperty.read(kf))
                    val isSel = idx == selectedIndex
                    val r = (if (isSel) 8.5.dp else 6.5.dp).toPx()
                    if (isSel) {
                        drawCircle(accentColor.copy(alpha = 0.28f), radius = r * 1.9f, center = Offset(cx, cy))
                    }
                    val diamond = Path().apply {
                        moveTo(cx, cy - r)
                        lineTo(cx + r, cy)
                        lineTo(cx, cy + r)
                        lineTo(cx - r, cy)
                        close()
                    }
                    drawPath(diamond, color = if (isSel) Color.White else accentColor)
                    drawPath(diamond, color = if (isSel) accentColor else colors.stage, style = Stroke(width = 2.2f))
                }
            }
        }

        // Bottom time & value min axis labels
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(activeProperty.format(activeProperty.minValue), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
            Text(KeyframeGraphEngine.formatTimestampShort(0L), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
            Text(KeyframeGraphEngine.formatTimestampShort(durationMs / 2L), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
            Text(KeyframeGraphEngine.formatTimestampShort(durationMs), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
        }
    }
}

@Composable
private fun InteractiveBezierHandleEditor(
    cx1: Float,
    cy1: Float,
    cx2: Float,
    cy2: Float,
    accentColor: Color,
    onUpdateHandles: (Float, Float, Float, Float) -> Unit
) {
    val colors = LocalStudioColors.current
    val curX1 by rememberUpdatedState(cx1)
    val curY1 by rememberUpdatedState(cy1)
    val curX2 by rememberUpdatedState(cx2)
    val curY2 by rememberUpdatedState(cy2)
    val curUpdate by rememberUpdatedState(onUpdateHandles)
    var activeHandle by remember { mutableIntStateOf(0) } // 1 = P1, 2 = P2

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.stage)
            .border(0.8.dp, colors.border, RoundedCornerShape(10.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Cubic Bézier Handles", style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
            Text(
                String.format(Locale.US, "(%.2f, %.2f) · (%.2f, %.2f)", cx1, cy1, cx2, cy2),
                style = MaterialTheme.typography.labelSmall,
                color = colors.keyframeAccent
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.bg)
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val pad = 20.dp.toPx()
                            val w = (size.width - pad * 2f).coerceAtLeast(1f)
                            val h = (size.height - pad * 2f).coerceAtLeast(1f)
                            val p1 = Offset(pad + curX1 * w, pad + (1f - curY1.coerceIn(-0.4f, 1.4f)) * h)
                            val p2 = Offset(pad + curX2 * w, pad + (1f - curY2.coerceIn(-0.4f, 1.4f)) * h)
                            val d1 = hypot(start.x - p1.x, start.y - p1.y)
                            val d2 = hypot(start.x - p2.x, start.y - p2.y)
                            activeHandle = if (d1 <= d2) 1 else 2
                        },
                        onDragEnd = { activeHandle = 0 },
                        onDragCancel = { activeHandle = 0 },
                        onDrag = { change, _ ->
                            change.consume()
                            val pad = 20.dp.toPx()
                            val w = (size.width - pad * 2f).coerceAtLeast(1f)
                            val h = (size.height - pad * 2f).coerceAtLeast(1f)
                            val nx = ((change.position.x - pad) / w).coerceIn(0f, 1f)
                            val ny = (1f - ((change.position.y - pad) / h)).coerceIn(-0.5f, 1.5f)
                            if (activeHandle == 1) curUpdate(nx, ny, curX2, curY2)
                            else if (activeHandle == 2) curUpdate(curX1, curY1, nx, ny)
                        }
                    )
                }
                .testTag("kf_bezier_pad")
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val pad = 20.dp.toPx()
                val w = (size.width - pad * 2f).coerceAtLeast(1f)
                val h = (size.height - pad * 2f).coerceAtLeast(1f)
                fun pt(x: Float, y: Float) = Offset(pad + x * w, pad + (1f - y) * h)

                val p0 = pt(0f, 0f)
                val p3 = pt(1f, 1f)
                val p1 = pt(cx1, cy1)
                val p2 = pt(cx2, cy2)

                // Bounding box + diagonal linear guide
                drawRect(colors.border, topLeft = Offset(pad, pad), size = androidx.compose.ui.geometry.Size(w, h), style = Stroke(1f))
                drawLine(colors.border.copy(alpha = 0.7f), p0, p3, 1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))

                // Tangent handle arms
                drawLine(colors.tallyAccent.copy(alpha = 0.85f), p0, p1, 2f)
                drawLine(colors.keyframeAccent.copy(alpha = 0.85f), p3, p2, 2f)

                // Sampled cubic Bézier curve
                val samples = KeyframeGraphEngine.sampleSegmentEasing(Ease.Bezier, cx1, cy1, cx2, cy2, steps = 48)
                val path = Path()
                samples.forEachIndexed { idx, (u, v) ->
                    val o = pt(u, v)
                    if (idx == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
                }
                drawPath(path, color = accentColor, style = Stroke(width = 3.2f, cap = StrokeCap.Round))

                // Draggable P1 and P2 handles
                drawCircle(colors.tallyAccent, radius = 8.dp.toPx(), center = p1)
                drawCircle(Color.White, radius = 3.dp.toPx(), center = p1)
                drawCircle(colors.keyframeAccent, radius = 8.dp.toPx(), center = p2)
                drawCircle(Color.White, radius = 3.dp.toPx(), center = p2)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BEZIER_CURVE_PRESETS.forEach { preset ->
                AssistChip(
                    onClick = { onUpdateHandles(preset.cx1, preset.cy1, preset.cx2, preset.cy2) },
                    label = { Text(preset.label) },
                    modifier = Modifier.testTag("kf_bezier_preset_${preset.id}")
                )
            }
        }
    }
}

@Composable
private fun TimestampEditDialog(
    initialMs: Long,
    durationMs: Long,
    onDismiss: () -> Unit,
    onConfirmMs: (Long) -> Unit
) {
    val colors = LocalStudioColors.current
    var text by remember(initialMs) { mutableStateOf(KeyframeGraphEngine.formatTimestampPrecise(initialMs)) }
    val parsed = KeyframeGraphEngine.parseTimestampMs(text)
    val clamped = parsed?.coerceIn(0L, durationMs)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kf_timestamp_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enter timestamp as MM:SS.mmm, seconds (e.g. 1.25s), or ms (e.g. 1250ms). Range: 00:00.000 – ${KeyframeGraphEngine.formatTimestampPrecise(durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("Timestamp") },
                    isError = parsed == null,
                    modifier = Modifier.fillMaxWidth().testTag("kf_timestamp_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { clamped?.let(onConfirmMs) },
                enabled = clamped != null,
                modifier = Modifier.testTag("kf_timestamp_confirm")
            ) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun propertyAccentColor(prop: KeyframeProperty, colors: StudioColors): Color = when (prop) {
    KeyframeProperty.PosX -> colors.tallyAccent
    KeyframeProperty.PosY -> colors.audioTrack
    KeyframeProperty.Scale -> colors.keyframeAccent
    KeyframeProperty.Rotation -> colors.pipTrack
    KeyframeProperty.Opacity -> colors.textTrack
}
