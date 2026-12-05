@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor.ui

import android.graphics.Bitmap
import android.view.TextureView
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.app.videoeditor.BlendModeType
import com.app.videoeditor.CanvasBackgroundMode
import com.app.videoeditor.CaptionBitmapFactory
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Filter
import com.app.videoeditor.PhotoParityRenderer
import com.app.videoeditor.PipClip
import com.app.videoeditor.PlaybackSyncEngine
import com.app.videoeditor.TextLayer
import com.app.videoeditor.TransitionType
import com.app.videoeditor.evaluateCaptionState
import com.app.videoeditor.fmt
import com.app.videoeditor.interpKeyframes
import com.app.videoeditor.renderStyledPipBitmap
import com.app.videoeditor.ui.theme.LocalStudioColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Bounded LRU cache for caption preview bitmaps so active playback with karaoke highlighting
 * and timed subtitles never allocates per-frame bitmaps or leaks memory.
 */
private class CaptionPreviewBitmapCache(private val maxEntries: Int = 20) {
    private val map = object : LinkedHashMap<String, Bitmap>(maxEntries + 4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    fun get(key: String): Bitmap? = map[key]?.takeIf { !it.isRecycled }

    @Synchronized
    fun put(key: String, bmp: Bitmap) {
        map[key] = bmp
    }
}

private fun captionVisualSignature(layer: TextLayer, activeWordIndex: Int): String = buildString {
    append(layer.id).append('|')
    append(layer.text).append('|')
    append(layer.color).append('|')
    append(layer.outlineColor).append('|')
    append(layer.outlineWidth).append('|')
    append(layer.backgroundColor).append('|')
    append(layer.gradientEndColor).append('|')
    append(layer.bold).append('|')
    append(layer.background).append('|')
    append(layer.shadowEnabled).append('|')
    append(layer.glowEnabled).append('|')
    append(layer.font).append('|')
    append(layer.customFontPath).append('|')
    append(layer.template.ordinal).append('|')
    append(layer.alignment).append('|')
    append(layer.letterSpacing).append('|')
    append(layer.lineSpacing).append('|')
    append(activeWordIndex)
}

@Composable
fun PreviewCanvas(
    vm: EditorViewModel,
    clip: Clip?,
    modifier: Modifier = Modifier,
    onAddMedia: () -> Unit,
    onSelectPip: (Long) -> Unit,
    onSelectCaption: (Long) -> Unit = {}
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
            // 1. Primary video player (kept mounted for seamless mixed photo/video playAll transitions)
            AndroidView(
                factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        player = vm.player
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    }
                },
                update = {
                    it.resizeMode = if (vm.fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (clip != null && clip.isImage) 0f else 1f)
            )

            // 1b. Video FlashWhite transition overlay (isolated leaf read)
            if (clip != null && !clip.isImage && clip.transitionType == TransitionType.FlashWhite && clip.transitionMs > 0L) {
                VideoTransitionFlashOverlay(vm = vm, clip = clip)
            }

            // 2. Primary photo preview with full export parity (crop, grading, filters, masks, chroma,
            //    Ken Burns Anim, keyframes & transitions) — works in BOTH single-clip & playAll modes!
            if (clip != null && clip.isImage) {
                val rawBmp = vm.previewBitmap ?: vm.thumbs[clip.id]
                val visualSig = remember(clip, vm.bypassGrading) {
                    PhotoParityRenderer.visualSignature(clip, vm.bypassGrading)
                }
                val renderedBmp by produceState(initialValue = rawBmp, key1 = rawBmp, key2 = visualSig) {
                    if (rawBmp == null || rawBmp.isRecycled) {
                        value = null
                    } else {
                        value = withContext(Dispatchers.Default) {
                            runCatching { PhotoParityRenderer.render(rawBmp, clip, vm.bypassGrading) }
                                .getOrDefault(rawBmp)
                        }
                    }
                }
                PhotoParityStage(
                    vm = vm,
                    clip = clip,
                    bitmap = renderedBmp ?: rawBmp,
                    bgBrush = bgBrush,
                    fill = vm.fill
                )
            }

            // 3. Simultaneous Multi-PiP overlay layers (up to 3 live video PiPs + export-parity blend/chroma)
            if (vm.pipClips.isNotEmpty()) {
                PipPreviewLayerHost(
                    vm = vm,
                    canvasWPx = canvasWPx,
                    canvasHPx = canvasHPx,
                    onSelectPip = onSelectPip
                )
            }

            // 4. Global synchronized caption & text overlay host (1:1 parity with Export.kt)
            if (vm.clips.isNotEmpty()) {
                GlobalCaptionOverlayHost(
                    vm = vm,
                    selectedClip = clip,
                    canvasWPx = canvasWPx,
                    canvasHPx = canvasHPx,
                    onSelectCaption = onSelectCaption
                )
            }

            // 5. Empty state onboarding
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

            // 6. Reels/Shorts safe-zone guides
            if (vm.safeZone) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.2f).background(colors.safeZone))
                Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(0.12f).background(colors.safeZone))
            }

            // 7. Top-right HUD: accessible 1-frame steppers (photo + video) + Before/After grade toggle
            if (clip != null) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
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

                // 8. Bottom-left leaf timecode HUD (only this pill recomposes during playback)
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
private fun PhotoParityStage(
    vm: EditorViewModel,
    clip: Clip,
    bitmap: Bitmap?,
    bgBrush: Brush,
    fill: Boolean
) {
    val localMs = vm.playbackClock.positionMs.coerceIn(0L, clip.outputMs.coerceAtLeast(1L))
    val xf = PlaybackSyncEngine.evaluatePhotoPreviewTransform(clip, localMs)

    Box(
        Modifier
            .fillMaxSize()
            .background(bgBrush),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null && !bitmap.isRecycled) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "Selected image clip preview",
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = xf.scaleX
                        scaleY = xf.scaleY
                        translationX = xf.translationXFrac * size.width
                        translationY = xf.translationYFrac * size.height
                        rotationZ = xf.rotationDeg
                        alpha = xf.alpha
                    },
                contentScale = if (fill) ContentScale.Crop else ContentScale.Fit
            )
        }
        if (xf.flashWhiteAlpha > 0.01f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = xf.flashWhiteAlpha.coerceIn(0f, 1f)))
            )
        }
    }
}

@Composable
private fun VideoTransitionFlashOverlay(
    vm: EditorViewModel,
    clip: Clip
) {
    val localSrcMs = vm.playbackClock.positionMs.coerceAtLeast(0L)
    val localOutMs = (localSrcMs / clip.speed.coerceAtLeast(0.25f)).toLong()
    val tr = PlaybackSyncEngine.evaluateTransitionPreview(clip, localOutMs)
    if (tr.flashWhiteAlpha > 0.01f) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.White.copy(alpha = tr.flashWhiteAlpha.coerceIn(0f, 1f)))
        )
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
        val clipDur = if (clip.isImage) clip.outputMs else clip.trimmedMs
        val label = if (vm.previewAll) {
            "ALL ${fmt(projPos)} / ${fmt(vm.playlistTotalMs())}"
        } else {
            "${fmt(pos)} / ${fmt(clipDur)}"
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = colors.textPrimary)
        if (vm.pipClips.isNotEmpty()) {
            val liveCount = vm.multiPipController.activeBoundPipIds().size
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(Icons.Rounded.PictureInPictureAlt, contentDescription = null, tint = colors.pipTrack, modifier = Modifier.size(12.dp))
                Text(
                    if (liveCount > 1) "${vm.pipClips.size} PiP · ${liveCount} live" else "${vm.pipClips.size} PiP",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.pipTrack
                )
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
    val isPlaying = vm.playbackClock.isPlaying
    val activePips = vm.pipClips
        .filter { pip ->
            pip.visible && (timelineMs in pip.offsetMs until pip.timelineEndMs ||
                (!isPlaying && pip.id == vm.selectedPipId))
        }
        .sortedBy { it.zIndex }

    activePips.forEach { pip ->
        key(pip.id) {
            val livePlayer = if (!pip.isImage) vm.pipPlayerFor(pip.id) else null
            PipPreviewTile(
                vm = vm,
                pip = pip,
                timelineMs = timelineMs,
                canvasWPx = canvasWPx,
                canvasHPx = canvasHPx,
                isSelected = pip.id == vm.selectedPipId,
                livePlayer = livePlayer,
                onSelect = { onSelectPip(pip.id) }
            )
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
    livePlayer: ExoPlayer?,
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
    val needsAlphaThrough = pip.chromaKeyEnabled || pip.blendMode != BlendModeType.Normal

    val shape = RoundedCornerShape(cornerDp)
    val boxMod = Modifier
        .offset { IntOffset(offsetXPx, offsetYPx) }
        .size(with(density) { pipWPx.toDp() }, with(density) { pipHPx.toDp() })
        .graphicsLayer { rotationZ = rot }
        .alpha(opacity)
        .then(if (pip.shadowEnabled && !needsAlphaThrough) Modifier.shadow(10.dp, shape) else Modifier)
        .clip(shape)
        .background(if (needsAlphaThrough) Color.Transparent else Color.Black)
        .then(
            if (borderDp > 0.5.dp && !needsAlphaThrough) Modifier.border(BorderStroke(borderDp, Color(pip.borderColor)), shape)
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
        if (!pip.isImage && livePlayer != null) {
            // Alpha-capable TextureView lets GPU chroma key + blend modes composite live over main video!
            AndroidView(
                factory = { c ->
                    TextureView(c).apply {
                        isOpaque = false
                        tag = livePlayer
                        livePlayer.setVideoTextureView(this)
                    }
                },
                update = { tv ->
                    tv.isOpaque = !needsAlphaThrough
                    val prev = tv.tag as? ExoPlayer
                    if (prev !== livePlayer) {
                        prev?.let { runCatching { it.clearVideoTextureView(tv) } }
                        tv.tag = livePlayer
                        livePlayer.setVideoTextureView(tv)
                    }
                },
                onRelease = { tv ->
                    val bound = tv.tag as? ExoPlayer
                    bound?.let { runCatching { it.clearVideoTextureView(tv) } }
                    tv.tag = null
                },
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Photo PiP (or overflow video PiP): render via Export.kt's renderStyledPipBitmap for 100% pixel parity
            val rawThumb = vm.pipThumbs[pip.id]
            val styledSig = remember(
                pip.id, pip.chromaKeyEnabled, pip.chromaKeyColor, pip.chromaKeyTolerance,
                pip.blendMode, pip.cornerRadius, pip.borderWidth, pip.borderColor, pip.shadowEnabled
            ) {
                "${pip.id}|${pip.chromaKeyEnabled}|${pip.chromaKeyColor}|${pip.chromaKeyTolerance}|" +
                    "${pip.blendMode.ordinal}|${pip.cornerRadius}|${pip.borderWidth}|${pip.borderColor}|${pip.shadowEnabled}"
            }
            val styledBmp by produceState(initialValue = rawThumb, key1 = rawThumb, key2 = styledSig) {
                if (rawThumb == null || rawThumb.isRecycled) {
                    value = null
                } else if (!needsAlphaThrough) {
                    value = rawThumb
                } else {
                    value = withContext(Dispatchers.Default) {
                        runCatching {
                            val w = rawThumb.width.coerceIn(64, 512)
                            val h = rawThumb.height.coerceIn(64, 512)
                            renderStyledPipBitmap(rawThumb, pip.copy(borderWidth = 0f, shadowEnabled = false), w, h)
                        }.getOrDefault(rawThumb)
                    }
                }
            }
            (styledBmp ?: rawThumb)?.let { bmp ->
                if (!bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "PiP overlay ${pip.label}",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                }
            }
        }
        if (isSelected && (pip.blendMode != BlendModeType.Normal || pip.chromaKeyEnabled)) {
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
                    .background(colors.hudScrim, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (pip.blendMode != BlendModeType.Normal) {
                    Text(pip.blendMode.label, style = MaterialTheme.typography.labelSmall, color = colors.keyframeAccent)
                }
                if (pip.chromaKeyEnabled) {
                    Text("Key", style = MaterialTheme.typography.labelSmall, color = colors.audioTrack)
                }
            }
        }
    }
}

/**
 * Global caption & text overlay host synchronized with [EditorViewModel.playbackClock].
 * Evaluates timing windows, animations, keyframes, and karaoke word highlighting via the
 * exact [evaluateCaptionState] + [CaptionBitmapFactory] pipeline used during MP4 export.
 */
@Composable
private fun GlobalCaptionOverlayHost(
    vm: EditorViewModel,
    selectedClip: Clip?,
    canvasWPx: Float,
    canvasHPx: Float,
    onSelectCaption: (Long) -> Unit
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val colors = LocalStudioColors.current
    val bitmapCache = remember { CaptionPreviewBitmapCache(20) }

    val timelineMs = vm.playbackClock.projectPositionMs
    val localPosMs = vm.playbackClock.positionMs
    val isPlaying = vm.playbackClock.isPlaying

    val activeTarget = if (vm.previewAll) {
        PlaybackSyncEngine.resolveTimelineCursor(vm.clips, timelineMs)?.let { it.clip to it.localOutputMs }
    } else {
        selectedClip?.let { c ->
            val localOut = if (c.isImage) localPosMs else (localPosMs / c.speed.coerceAtLeast(0.25f)).toLong()
            c to localOut.coerceIn(0L, c.outputMs.coerceAtLeast(1L))
        }
    } ?: return

    val (activeClip, localOutMs) = activeTarget
    val nonBlankLayers = activeClip.layers.filter { it.text.isNotBlank() }
    if (nonBlankLayers.isEmpty()) return

    nonBlankLayers.forEach { layer ->
        key(activeClip.id, layer.id) {
            val state = evaluateCaptionState(layer, activeClip.outputMs, localOutMs)
            val isSelectedLayer = !vm.previewAll && layer.id == vm.selectedLayerId
            if (state.visible || (isSelectedLayer && !isPlaying)) {
                val renderAlpha = if (state.visible) state.alpha else 0.45f
                val sig = captionVisualSignature(layer, state.activeWordIndex)
                val bmp = remember(sig) {
                    bitmapCache.get(sig) ?: CaptionBitmapFactory.render(ctx, layer, state.activeWordIndex).also {
                        bitmapCache.put(sig, it)
                    }
                }
                if (!bmp.isRecycled) {
                    // Proportional sizing aligned with Export.kt (1080px reference frame width)
                    val widthRatio = (bmp.width.toFloat() / 1080f).coerceIn(0.12f, 0.94f)
                    val baseWPx = (canvasWPx * widthRatio).coerceAtLeast(48f)
                    val baseHPx = (baseWPx * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1))).coerceAtLeast(24f)
                    val offsetXPx = (state.x * canvasWPx * 0.5f).roundToInt()
                    val offsetYPx = (-state.y * canvasHPx * 0.5f).roundToInt()

                    Box(
                        Modifier
                            .offset { IntOffset(offsetXPx, offsetYPx) }
                            .size(with(density) { baseWPx.toDp() }, with(density) { baseHPx.toDp() })
                            .graphicsLayer {
                                scaleX = state.scale
                                scaleY = state.scale
                                rotationZ = -state.rotation // GL CCW -> Android CW
                                alpha = renderAlpha
                            }
                            .then(
                                if (isSelectedLayer && !isPlaying) {
                                    Modifier.border(1.2.dp, colors.textTrack, RoundedCornerShape(6.dp))
                                } else Modifier
                            )
                            .pointerInput(layer.id) {
                                detectTapGestures { onSelectCaption(layer.id) }
                            }
                            .pointerInput(layer.id, canvasWPx, canvasHPx) {
                                detectTransformGestures { _, pan, zoom, rotationChange ->
                                    onSelectCaption(layer.id)
                                    val dxNorm = (pan.x / (canvasWPx * 0.5f))
                                    val dyNorm = (-pan.y / (canvasHPx * 0.5f))
                                    vm.updateLayer(layer.id) {
                                        it.copy(
                                            x = (it.x + dxNorm).coerceIn(-0.95f, 0.95f),
                                            y = (it.y + dyNorm).coerceIn(-0.95f, 0.95f),
                                            scale = (it.scale * zoom).coerceIn(0.35f, 2.6f),
                                            rotation = ((it.rotation - rotationChange + 180f) % 360f + 360f) % 360f - 180f
                                        )
                                    }
                                }
                            }
                            .testTag("caption_overlay_${layer.id}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Caption overlay: ${layer.text}",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    }
                }
            }
        }
    }
}

/** Approximate color look retained for backward compatibility with existing callers/tests. */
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
