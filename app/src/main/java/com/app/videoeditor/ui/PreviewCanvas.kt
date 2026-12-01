@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Filter
import com.app.videoeditor.PipClip
import com.app.videoeditor.fmt
import com.app.videoeditor.interpKeyframes
import com.app.videoeditor.ui.theme.StudioBg
import com.app.videoeditor.ui.theme.StudioBorder
import com.app.videoeditor.ui.theme.StudioPipCoral
import com.app.videoeditor.ui.theme.StudioPrimary
import com.app.videoeditor.ui.theme.StudioSurfaceElevated
import com.app.videoeditor.ui.theme.StudioTextSecondary
import kotlin.math.roundToInt

@Composable
fun PreviewCanvas(
    vm: EditorViewModel,
    clip: Clip?,
    pos: Long,
    projPos: Long,
    modifier: Modifier = Modifier,
    onAddMedia: () -> Unit,
    onSelectPip: (Long) -> Unit
) {
    val density = LocalDensity.current
    val timelineMs = if (vm.previewAll) projPos else vm.currentProjectCursorMs()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(StudioBg, Color(0xFF06070B)))
            ),
        contentAlignment = Alignment.Center
    ) {
        val ratio = vm.aspect.ratio
        val canvasW = if (ratio == null) maxWidth else if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
        val canvasH = if (ratio == null) maxHeight else if (maxWidth / maxHeight > ratio) maxHeight else maxWidth / ratio
        val canvasWPx = with(density) { canvasW.toPx() }.coerceAtLeast(1f)
        val canvasHPx = with(density) { canvasH.toPx() }.coerceAtLeast(1f)

        Box(
            Modifier
                .size(canvasW, canvasH)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black)
                .border(1.dp, StudioBorder.copy(alpha = 0.6f), RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            // 1. Primary video player
            AndroidView(
                factory = { c -> PlayerView(c).apply { useController = false; player = vm.player } },
                update = { it.resizeMode = if (vm.fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
                modifier = Modifier.fillMaxSize()
            )

            // 2. Primary photo preview
            if (clip != null && clip.isImage && !vm.previewAll) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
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
                            colorFilter = imageFilter(clip)
                        )
                    }
                }
            }

            // 3. Live Picture-in-Picture overlay layers (sorted bottom-to-top by zIndex, interactive drag!)
            val activePips = vm.pipClips
                .filter { timelineMs in it.offsetMs..it.timelineEndMs || it.id == vm.selectedPipId }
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
                            .background(StudioSurfaceElevated)
                            .border(1.dp, StudioBorder, RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.MovieCreation,
                            contentDescription = "New video project",
                            tint = StudioPrimary,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Text("Start a Pro Edit", color = Color.White, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import videos & photos for multi-track PiP, effects, captions, audio mastering & MP4 export.",
                        color = StudioTextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = onAddMedia,
                        shape = RoundedCornerShape(24.dp),
                        modifier = Modifier.testTag("empty_add_media_button")
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Import Media")
                    }
                }
            }

            // 5. Reels/Shorts safe-zone guides
            if (vm.safeZone) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.2f).background(Color(0x33FF3B30)))
                Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.12f).background(Color(0x33FF3B30)))
            }

            // 6. Crisp HUD timecode & PiP count badge
            if (clip != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .background(Color(0xB3090A0F), RoundedCornerShape(8.dp))
                        .border(0.5.dp, StudioBorder, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val label = if (vm.previewAll) {
                        "ALL ${fmt(projPos)} / ${fmt(vm.playlistTotalMs())}"
                    } else {
                        "${fmt(pos)} / ${fmt(clip.trimmedMs)}"
                    }
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Color.White)
                    if (vm.pipClips.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, tint = StudioPipCoral, modifier = Modifier.size(12.dp))
                            Text("${vm.pipClips.size} PiP", style = MaterialTheme.typography.labelSmall, color = StudioPipCoral)
                        }
                    }
                }
            }
        }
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
            if (isSelected) Modifier.border(BorderStroke(2.dp, StudioPipCoral), shape)
            else Modifier
        )
        .pointerInput(pip.id) {
            detectTapGestures { onSelect() }
        }
        .pointerInput(pip.id, canvasWPx, canvasHPx) {
            detectDragGestures(
                onDragStart = { onSelect() }
            ) { change, dragAmount ->
                change.consume()
                val dxNorm = (dragAmount.x / (canvasWPx * 0.5f))
                val dyNorm = (-dragAmount.y / (canvasHPx * 0.5f))
                vm.updatePip(pip.id) {
                    it.copy(
                        x = (it.x + dxNorm).coerceIn(-0.95f, 0.95f),
                        y = (it.y + dyNorm).coerceIn(-0.95f, 0.95f)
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
