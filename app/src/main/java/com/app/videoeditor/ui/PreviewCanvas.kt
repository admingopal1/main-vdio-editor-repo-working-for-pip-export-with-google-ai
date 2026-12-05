@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.app.videoeditor.BlendModeType
import com.app.videoeditor.CanvasBackgroundMode
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Filter
import com.app.videoeditor.PipClip
import com.app.videoeditor.fmt
import com.app.videoeditor.interpKeyframes
import com.app.videoeditor.ui.theme.LocalStudioColors
import kotlin.math.roundToInt

@Composable
fun PreviewCanvas(
    vm: EditorViewModel,
    clip: Clip?,
    modifier: Modifier = Modifier,
    onAddMedia: () -> Unit,
    onSelectPip: (Long) -> Unit
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.stage),
        contentAlignment = Alignment.Center
    ) {
        val ratio = vm.aspect.ratio
        val canvasW = if (ratio == null) maxWidth else if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val canvasH = if (ratio == null) maxHeight else if (maxWidth / maxHeight > ratio) maxHeight else maxWidth / ratio
        val canvasWPx = with(density) { canvasW.toPx() }.coerceAtLeast(1f)
        val canvasHPx = with(density) { canvasH.toPx() }.coerceAtLeast(1f)

        val bgBrush = when (vm.canvasBackground.mode) {
            CanvasBackgroundMode.Black -> Brush.verticalGradient(listOf(Color.Black, Color.Black))
            CanvasBackgroundMode.Solid -> {
                val c = Color(vm.canvasBackground.primaryColor)
                Brush.verticalGradient(listOf(c, c))
            }
            CanvasBackgroundMode.Gradient -> Brush.verticalGradient(
                listOf(Color(vm.canvasBackground.primaryColor), Color(vm.canvasBackground.secondaryColor))
            )
        }

        Box(
            Modifier
                .size(canvasW, canvasH)
                .clip(RoundedCornerShape(8.dp))
                .background(bgBrush)
                .border(1.dp, colors.border.copy(alpha = 0.7f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            // 1. Primary video player (isolated from playhead ticks)
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        player = vm.player
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    }
                },
                update = { it.resizeMode = if (vm.fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                modifier = Modifier.fillMaxSize()
            )

            // 2. Primary photo preview
            if (clip != null && clip.isImage && !vm.previewAll) {
                Box(Modifier.fillMaxSize().background(bgBrush), contentAlignment = Alignment.Center) {
                    vm.previewBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Selected image clip preview",
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    rotationZ = clip.rotation.toFloat()
                                    scaleX = clip.zoom * (if (clip.flipH) -1f else 1f)
                                    scaleY = clip.zoom * (if (clip.flipV) -1f else 1f)
                                },
                            contentScale = if (vm.fill) ContentScale.Crop else ContentScale.Fit,
                            colorFilter = if (vm.bypassGrading) null else imageFilter(clip)
                        )
                    }
                }
            }

            // 3. Live Picture-in-Picture overlay layers (leaf read of playbackClock)
            if (vm.pipClips.isNotEmpty()) {
                PipPreviewLayerHost(
                    vm = vm,
                    canvasWPx = canvasWPx,
                    canvasHPx = canvasHPx,
                    onSelectPip = onSelectPip
                )
            }

            // 4. Empty state onboarding
            if (vm.clips.isEmpty()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.panel)
                            .border(1.dp, colors.border, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.MovieCreation,
                            contentDescription = "New video project",
                            tint = colors.tallyAccent,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Obsidian Frame Studio", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import videos & photos for multi-track PiP, LUT color grading, captions, audio mastering & MP4 export.",
                        color = colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onAddMedia,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("empty_add_media_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Import Media")
                    }
                }
            }

            // 5. Reels/Shorts safe-zone guides
            if (vm.safeZone) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.2f).background(colors.safeZone))
                Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.12f).background(colors.safeZone))
            }

            // 6. Top-right HUD: accessible 1-frame steppers + Before/After grade toggle
            if (clip != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!clip.isImage) {
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.hudScrim)
                                .border(0.6.dp, colors.border, RoundedCornerShape(10.dp)),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .widthIn(min = 38.dp)
                                    .heightIn(min = 38.dp)
                                    .clickable { vm.stepFrame(-1) }
                                    .testTag("step_back_frame_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.ChevronLeft,
                                    contentDescription = "Previous frame",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Text("1f", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
                            Box(
                                Modifier
                                    .widthIn(min = 38.dp)
                                    .heightIn(min = 38.dp)
                                    .clickable { vm.stepFrame(1) }
                                    .testTag("step_forward_frame_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.ChevronRight,
                                    contentDescription = "Next frame",
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    Row(
                        Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (vm.bypassGrading) colors.keyframeAccent else colors.hudScrim)
                            .border(0.6.dp, if (vm.bypassGrading) colors.keyframeAccent else colors.border, RoundedCornerShape(10.dp))
                            .clickable { vm.bypassGrading = !vm.bypassGrading }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("compare_grade_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Compare,
                            contentDescription = "Before and after grade toggle",
                            tint = if (vm.bypassGrading) Color.Black else colors.textPrimary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            if (vm.bypassGrading) "Orig" else "Grade",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (vm.bypassGrading) Color.Black else colors.textPrimary
                        )
                    }
                }

                // 7. Bottom-left leaf timecode HUD (only this pill recomposes during playback)
                PreviewHudTimecode(
                    vm = vm,
                    clip = clip,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                )
            }
        }
    }
}

@Composable
private fun PreviewHudTimecode(
    vm: EditorViewModel,
    clip: Clip,
    modifier: Modifier = Modifier
) {
    val colors = LocalStudioColors.current
    val pos = vm.playbackClock.positionMs
    val projPos = vm.playbackClock.projectPositionMs

    Row(
        modifier = modifier
            .background(colors.hudScrim, RoundedCornerShape(8.dp))
            .border(0.6.dp, colors.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val label = if (vm.previewAll) {
            "ALL ${fmt(projPos)} / ${fmt(vm.playlistTotalMs())}"
        } else {
            "${fmt(pos)} / ${fmt(clip.trimmedMs)}"
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.textPrimary)
        if (vm.pipClips.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, tint = colors.pipTrack, modifier = Modifier.size(12.dp))
                Text("${vm.pipClips.size} PiP", style = MaterialTheme.typography.labelSmall, color = colors.pipTrack)
            }
        }
        if (vm.reversingClip) {
            Text(
                "Reversing ${(vm.reverseProgress * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = colors.tallyAccent
            )
        }
    }
}

@Composable
private fun PipPreviewLayerHost(
    vm: EditorViewModel,
    canvasWPx: Float,
    canvasHPx: Float,
    onSelectPip: (Long) -> Unit
) {
    val timelineMs = vm.playbackClock.projectPositionMs
    val activePips = vm.pipClips
        .filter { it.visible && (timelineMs in it.offsetMs..it.timelineEndMs || it.id == vm.selectedPipId) }
        .sortedBy { it.zIndex }
    val activeVideoPipId = vm.activeVideoPip(timelineMs)?.id

    activePips.forEach { pip ->
        PipPreviewTile(
            vm = vm,
            pip = pip,
            timelineMs = timelineMs,
            canvasWPx = canvasWPx,
            canvasHPx = canvasHPx,
            isSelected = pip.id == vm.selectedPipId,
            isPlayingVideoPip = !pip.isImage && pip.id == activeVideoPipId,
            onSelect = { onSelectPip(pip.id) }
        )
    }
}

@Composable
private fun PipPreviewTile(
    vm: EditorViewModel,
    pip: PipClip,
    timelineMs: Long,
    canvasWPx: Float,
    canvasHPx: Float,
    isSelected: Boolean,
    isPlayingVideoPip: Boolean,
    onSelect: () -> Unit
) {
    val colors = LocalStudioColors.current
    val density = LocalDensity.current
    val frac = if (pip.outputMs > 0L) ((timelineMs - pip.offsetMs).toFloat() / pip.outputMs).coerceIn(0f, 1f) else 0f
    val kf = if (pip.keyframes.isNotEmpty()) interpKeyframes(pip.keyframes, frac) else null
    val normX = (pip.x + (kf?.x ?: 0f)).coerceIn(-1f, 1f)
    val normY = (pip.y + (kf?.y ?: 0f)).coerceIn(-1f, 1f)
    val scale = (pip.scale * (kf?.scale ?: 1f)).coerceIn(0.12f, 1.4f)
    val rot = pip.rotation + (kf?.rotation ?: 0f)
    val opacity = (pip.opacity * (kf?.opacity ?: 1f)).coerceIn(0f, 1f)

    val pipAspect = (pip.width.toFloat() / pip.height.coerceAtLeast(1).toFloat()).coerceIn(0.35f, 2.5f)
    val pipWPx = canvasWPx * scale
    val pipHPx = (pipWPx / pipAspect).coerceAtMost(canvasHPx * scale)
    val offsetXPx = (normX * canvasWPx * 0.5f).roundToInt()
    val offsetYPx = (-normY * canvasHPx * 0.5f).roundToInt() // +Y is up in OpenGL NDC
    val cornerDp = with(density) { (minOf(pipWPx, pipHPx) * pip.cornerRadius * 0.5f).toDp() }
    val borderDp = with(density) { (minOf(pipWPx, pipHPx) * pip.borderWidth).toDp() }

    val shape = RoundedCornerShape(cornerDp)
    val boxMod = Modifier
        .offset { IntOffset(offsetXPx, offsetYPx) }
        .size(with(density) { pipWPx.toDp() }, with(density) { pipHPx.toDp() })
        .graphicsLayer { rotationZ = rot }
        .alpha(opacity)
        .then(if (pip.shadowEnabled) Modifier.shadow(10.dp, shape) else Modifier)
        .clip(shape)
        .background(Color.Black)
        .then(
            if (borderDp > 0.5.dp) Modifier.border(BorderStroke(borderDp, Color(pip.borderColor)), shape)
            else Modifier
        )
        .then(
            if (isSelected) Modifier.border(BorderStroke(2.dp, colors.pipTrack), shape)
            else Modifier
        )
        .pointerInput(pip.id) {
            detectTapGestures { onSelect() }
        }
        .pointerInput(pip.id, canvasWPx, canvasHPx) {
            detectTransformGestures { _, pan, zoom, rotationChange ->
                onSelect()
                val dxNorm = (pan.x / (canvasWPx * 0.5f))
                val dyNorm = (-pan.y / (canvasHPx * 0.5f))
                vm.updatePip(pip.id) {
                    it.copy(
                        x = (it.x + dxNorm).coerceIn(-0.95f, 0.95f),
                        y = (it.y + dyNorm).coerceIn(-0.95f, 0.95f),
                        scale = (it.scale * zoom).coerceIn(0.15f, 1.2f),
                        rotation = ((it.rotation + rotationChange + 180f) % 360f + 360f) % 360f - 180f
                    )
                }
            }
        }

    Box(boxMod, contentAlignment = Alignment.Center) {
        if (!pip.isImage && isPlayingVideoPip) {
            AndroidView(
                factory = { c -> PlayerView(c).apply { useController = false; player = vm.pipPlayer } },
                update = {
                    it.player = vm.pipPlayer
                    it.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            vm.pipThumbs[pip.id]?.let { bmp ->
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "PiP overlay ${pip.label}",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
        }
        if (isSelected && pip.blendMode != BlendModeType.Normal) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
                    .background(colors.hudScrim, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp)
            ) {
                Text(pip.blendMode.label, style = MaterialTheme.typography.labelSmall, color = colors.keyframeAccent)
            }
        }
    }
}

/** Approximate color look for the photo preview (export uses the full GL + Media3 chain). */
fun imageFilter(c: Clip): ColorFilter? {
    val m = ColorMatrix()
    m.setToSaturation((1f + c.saturation).coerceAtLeast(0f))
    val v = m.values
    when (c.filter) {
        Filter.Gray, Filter.Noir -> ColorMatrix().also { it.setToSaturation(0f) }.values.copyInto(v)
        Filter.Sepia, Filter.Vintage -> floatArrayOf(
            0.393f, 0.769f, 0.189f, 0f, 0f,
            0.349f, 0.686f, 0.168f, 0f, 0f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        ).copyInto(v)
        Filter.Invert -> floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f
        ).copyInto(v)
        else -> {}
    }
    val b = 255f * c.brightness
    v[4] += b; v[9] += b; v[14] += b
    return ColorFilter.colorMatrix(m)
}
