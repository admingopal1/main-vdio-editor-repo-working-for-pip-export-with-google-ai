@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.effect.VideoCompositorSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.sin

private val sepiaMatrix = object : RgbMatrix {
    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = floatArrayOf(
        0.393f, 0.349f, 0.272f, 0f,
        0.769f, 0.686f, 0.534f, 0f,
        0.189f, 0.168f, 0.131f, 0f,
        0f, 0f, 0f, 1f
    )
}

/** Remembers the first timestamp it sees so effects work whether timestamps are per-clip or absolute. */
private class TimeBase {
    private var base = -1L
    fun rel(t: Long): Long {
        if (base < 0) base = t
        return (t - base).coerceAtLeast(0L)
    }
}

/** Creates a tiny 16x16 fully transparent PNG used to pad PiP sequences before/after their active window. */
fun makeTransparentPng(ctx: Context): File {
    val f = File(ctx.cacheDir, "pip_transparent_spacer.png")
    if (f.exists() && f.length() > 32) return f
    val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
    bmp.eraseColor(0x00000000)
    FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    return f
}

private fun animEffect(c: Clip): Effect? {
    if (c.anim == Anim.None) return null
    val total = (c.outputMs * 1000L).coerceAtLeast(1L)
    val tb = TimeBase()
    return object : MatrixTransformation {
        override fun getMatrix(presentationTimeUs: Long): Matrix {
            val r = tb.rel(presentationTimeUs)
            val f = (r.toFloat() / total).coerceIn(0f, 1f)
            val m = Matrix()
            when (c.anim) {
                Anim.ZoomIn -> { val s = 1f + 0.25f * f; m.postScale(s, s) }
                Anim.ZoomOut -> { val s = 1.25f - 0.25f * f; m.postScale(s, s) }
                Anim.PanLeft -> { m.postScale(1.2f, 1.2f); m.postTranslate(0.18f * (1f - 2f * f), 0f) }
                Anim.PanRight -> { m.postScale(1.2f, 1.2f); m.postTranslate(-0.18f * (1f - 2f * f), 0f) }
                Anim.Pulse -> {
                    val sec = r / 1_000_000f
                    val s = 1f + 0.05f * sin(2.0 * PI * sec).toFloat()
                    m.postScale(s, s)
                }
                Anim.None -> {}
            }
            return m
        }
    }
}

private fun diagMatrix(o: Float): FloatArray {
    val f = o.coerceIn(0f, 1f)
    return floatArrayOf(
        f, 0f, 0f, 0f,
        0f, f, 0f, 0f,
        0f, 0f, f, 0f,
        0f, 0f, 0f, 1f
    )
}

private fun frameAspect(c: Clip): Float {
    var w = c.width * (1f - c.cropL - c.cropR)
    var h = c.height * (1f - c.cropT - c.cropB)
    if (c.rotation == 90 || c.rotation == 270) { val t = w; w = h; h = t }
    return (w / h.coerceAtLeast(1f)).coerceIn(0.2f, 5f)
}

private fun kfMatrix(c: Clip, k: Keyframe): Matrix {
    val a = frameAspect(c)
    val m = Matrix()
    m.postScale(k.scale, k.scale)
    if (k.rotation != 0f) {
        m.postScale(a, 1f); m.postRotate(k.rotation); m.postScale(1f / a, 1f)
    }
    m.postTranslate(k.x, k.y)
    return m
}

/** Keyframe animation. Export animates over time; preview shows the values at the playhead. */
private fun kfEffects(c: Clip, previewFrac: Float, forExport: Boolean): List<Effect> {
    if (c.keyframes.isEmpty()) return emptyList()
    val kfs = c.keyframes.sortedBy { it.t }
    val out = mutableListOf<Effect>()
    if (forExport) {
        val total = (c.outputMs * 1000L).coerceAtLeast(1L)
        val tb = TimeBase()
        out += object : MatrixTransformation {
            override fun getMatrix(presentationTimeUs: Long): Matrix {
                val f = (tb.rel(presentationTimeUs).toFloat() / total).coerceIn(0f, 1f)
                return kfMatrix(c, interpKeyframes(kfs, f))
            }
        }
        if (kfs.any { it.opacity != 1f }) {
            val tb2 = TimeBase()
            out += object : RgbMatrix {
                override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
                    val f = (tb2.rel(presentationTimeUs).toFloat() / total).coerceIn(0f, 1f)
                    return diagMatrix(interpKeyframes(kfs, f).opacity)
                }
            }
        }
    } else if (previewFrac >= 0f) {
        val k = interpKeyframes(kfs, previewFrac)
        out += object : MatrixTransformation {
            override fun getMatrix(presentationTimeUs: Long): Matrix = kfMatrix(c, k)
        }
        if (k.opacity != 1f) {
            out += object : RgbMatrix {
                override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray = diagMatrix(k.opacity)
            }
        }
    }
    return out
}

private fun transitionAndFadeEffects(c: Clip): List<Effect> {
    val out = mutableListOf<Effect>()
    val total = (c.outputMs * 1000L).coerceAtLeast(1L)
    val inUs = c.fadeInMs * 1000L
    val outUs = maxOf(c.fadeOutMs, c.transitionMs) * 1000L

    if (inUs > 0L || outUs > 0L) {
        val flashWhite = c.transitionType == TransitionType.FlashWhite && c.transitionMs > 0L
        val tb = TimeBase()
        out += object : RgbMatrix {
            override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
                val t = tb.rel(presentationTimeUs)
                var f = 1f
                if (inUs > 0 && t < inUs) f = t.toFloat() / inUs
                if (outUs > 0 && t > total - outUs) {
                    val outProg = ((total - t).toFloat() / outUs).coerceIn(0f, 1f)
                    if (flashWhite) {
                        val boost = 1f + (1f - outProg) * 2.5f
                        return floatArrayOf(
                            boost, 0f, 0f, 0f,
                            0f, boost, 0f, 0f,
                            0f, 0f, boost, 0f,
                            0f, 0f, 0f, 1f
                        )
                    }
                    f = minOf(f, outProg)
                }
                return diagMatrix(f)
            }
        }
    }

    if (c.transitionMs > 0L && (c.transitionType == TransitionType.SlideLeft || c.transitionType == TransitionType.ZoomBlur)) {
        val trUs = c.transitionMs * 1000L
        val tb = TimeBase()
        out += object : MatrixTransformation {
            override fun getMatrix(presentationTimeUs: Long): Matrix {
                val t = tb.rel(presentationTimeUs)
                val m = Matrix()
                if (t > total - trUs) {
                    val p = ((t - (total - trUs)).toFloat() / trUs).coerceIn(0f, 1f)
                    val eased = p * p
                    when (c.transitionType) {
                        TransitionType.SlideLeft -> m.postTranslate(-2f * eased, 0f)
                        TransitionType.ZoomBlur -> {
                            val s = 1f + 0.6f * eased
                            m.postScale(s, s)
                        }
                        else -> {}
                    }
                }
                return m
            }
        }
    }
    return out
}

private fun textOverlays(ctx: Context, c: Clip, forExport: Boolean): List<TextureOverlay> =
    c.layers.filter { it.text.isNotBlank() }.map { layer ->
        createRichTextOverlay(ctx, c, layer, forExport)
    }

/** Visual effects for one clip. Time-based effects (animation, fade, transitions) and speed are export-only. */
fun buildVideoEffects(
    ctx: Context,
    c: Clip,
    presentation: Presentation?,
    forExport: Boolean,
    fps: Int = 0,
    kfFrac: Float = -1f
): List<Effect> {
    val l = mutableListOf<Effect>()
    if (forExport && c.speed != 1f && !c.isImage) l += SpeedChangeEffect(c.speed)

    if (c.cropL > 0f || c.cropR > 0f || c.cropT > 0f || c.cropB > 0f) {
        l += Crop(-1f + 2f * c.cropL, 1f - 2f * c.cropR, -1f + 2f * c.cropB, 1f - 2f * c.cropT)
    }
    if (c.rotation != 0 || c.flipH || c.flipV || c.zoom != 1f) {
        val sx = if (c.flipH) -c.zoom else c.zoom
        val sy = if (c.flipV) -c.zoom else c.zoom
        l += ScaleAndRotateTransformation.Builder()
            .setRotationDegrees(c.rotation.toFloat())
            .setScale(sx, sy)
            .build()
    }
    if (forExport) animEffect(c)?.let { l += it }
    l += kfEffects(c, kfFrac, forExport)

    if (c.brightness != 0f) l += Brightness(c.brightness)
    if (c.contrast != 0f) l += Contrast(c.contrast)
    if (c.saturation != 0f || c.hue != 0f) {
        l += HslAdjustment.Builder().adjustHue(c.hue * 180f).adjustSaturation(c.saturation * 100f).build()
    }
    if (c.warmth != 0f) {
        l += RgbAdjustment.Builder()
            .setRedScale(1f + 0.3f * c.warmth)
            .setBlueScale(1f - 0.3f * c.warmth)
            .build()
    }
    when (c.filter) {
        Filter.None -> {}
        Filter.Gray -> l += RgbFilter.createGrayscaleFilter()
        Filter.Noir -> { l += RgbFilter.createGrayscaleFilter(); l += Contrast(0.3f) }
        Filter.Invert -> l += RgbFilter.createInvertedFilter()
        Filter.Sepia -> l += sepiaMatrix
        Filter.Vintage -> {
            l += HslAdjustment.Builder().adjustSaturation(-30f).build()
            l += RgbAdjustment.Builder().setRedScale(1.1f).setBlueScale(0.85f).build()
        }
        Filter.Cinema -> {
            l += RgbAdjustment.Builder().setRedScale(1.08f).setGreenScale(0.97f).setBlueScale(1.05f).build()
            l += Contrast(0.2f)
            l += HslAdjustment.Builder().adjustSaturation(10f).build()
        }
        Filter.Warm -> l += RgbAdjustment.Builder().setRedScale(1.15f).setBlueScale(0.88f).build()
        Filter.Cool -> l += RgbAdjustment.Builder().setRedScale(0.88f).setBlueScale(1.15f).build()
        Filter.Vivid -> {
            l += HslAdjustment.Builder().adjustSaturation(40f).build()
            l += Contrast(0.15f)
        }
        Filter.Fade -> {
            l += Contrast(-0.25f)
            l += Brightness(0.08f)
            l += HslAdjustment.Builder().adjustSaturation(-20f).build()
        }
        Filter.Pop -> {
            l += HslAdjustment.Builder().adjustSaturation(60f).build()
            l += Contrast(0.2f)
        }
        Filter.TealOrange -> {
            l += RgbAdjustment.Builder().setRedScale(1.14f).setGreenScale(1.01f).setBlueScale(0.92f).build()
            l += Contrast(0.18f)
            l += HslAdjustment.Builder().adjustSaturation(18f).build()
        }
        Filter.Kodak -> {
            l += RgbAdjustment.Builder().setRedScale(1.08f).setGreenScale(1.02f).setBlueScale(0.94f).build()
            l += Contrast(0.22f)
            l += Brightness(0.03f)
        }
        Filter.Moody -> {
            l += HslAdjustment.Builder().adjustSaturation(-28f).build()
            l += Contrast(0.25f)
            l += Brightness(-0.06f)
        }
    }

    val parsedLut = c.lutPath?.let { LutParser.parseCubeFile(it, c.lutName) }
    val glGrade = CinematicGradeGlEffect(
        blur = c.blur,
        sharpen = c.sharpen,
        glow = c.glow,
        vignette = c.vignette,
        shadows = c.shadows,
        highlights = c.highlights,
        chromaKeyEnabled = c.chromaKeyEnabled,
        chromaKeyColor = c.chromaKeyColor,
        chromaKeyTolerance = c.chromaKeyTolerance,
        maskShape = c.maskShape,
        maskFeather = c.maskFeather,
        lut = parsedLut,
        lutIntensity = c.lutIntensity
    )
    if (!glGrade.isNoOp(c.width, c.height)) {
        l += glGrade
    }

    if (forExport) l += transitionAndFadeEffects(c)
    if (forExport && fps > 0) l += FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat())
    if (presentation != null) l += presentation

    val overlays = textOverlays(ctx, c, forExport)
    if (overlays.isNotEmpty()) l += OverlayEffect(ImmutableList.copyOf<TextureOverlay>(overlays))
    return l
}

fun buildAudioProcessors(c: Clip): List<AudioProcessor> {
    val l = mutableListOf<AudioProcessor>()
    if (c.speed != 1f && !c.isImage) l += SonicAudioProcessor().apply { setSpeed(c.speed) }
    if (!c.muted && (c.volume != 1f || c.fadeInMs > 0L || c.fadeOutMs > 0L)) {
        if (c.fadeInMs > 0L || c.fadeOutMs > 0L) {
            l += StudioAudioProcessor(
                totalDurationMs = c.outputMs,
                baseVolume = c.volume,
                fadeInMs = c.fadeInMs,
                fadeOutMs = c.fadeOutMs
            )
        } else {
            l += volumeProcessor(c.volume)
        }
    }
    return l
}

fun volumeProcessor(v: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
    putChannelMixingMatrix(ChannelMixingMatrix.create(1, 2).scaleBy(v))
    putChannelMixingMatrix(ChannelMixingMatrix.create(2, 2).scaleBy(v))
}

/**
 * Evaluates a PiP track's active OverlaySettings at [presentationTimeUs] (timeline clock).
 * Exposed as internal/public so unit tests can assert exact PiP position, scale, rotation,
 * keyframe interpolation, and visibility windows.
 */
fun evaluatePipOverlaySettings(pip: PipClip, presentationTimeUs: Long): OverlaySettings {
    val startUs = pip.offsetMs * 1000L
    val durUs = (pip.outputMs * 1000L).coerceAtLeast(1L)
    val endUs = startUs + durUs
    if (presentationTimeUs < startUs || presentationTimeUs > endUs) {
        return OverlaySettings.Builder()
            .setAlphaScale(0f)
            .setScale(0.001f, 0.001f)
            .build()
    }
    val frac = ((presentationTimeUs - startUs).toFloat() / durUs).coerceIn(0f, 1f)
    val kf = if (pip.keyframes.isNotEmpty()) interpKeyframes(pip.keyframes, frac) else null
    val x = (pip.x + (kf?.x ?: 0f)).coerceIn(-1.2f, 1.2f)
    val y = (pip.y + (kf?.y ?: 0f)).coerceIn(-1.2f, 1.2f)
    val scale = (pip.scale * (kf?.scale ?: 1f)).coerceIn(0.05f, 2f)
    val rot = pip.rotation + (kf?.rotation ?: 0f)
    val alpha = (pip.opacity * (kf?.opacity ?: 1f)).coerceIn(0f, 1f)

    return OverlaySettings.Builder()
        .setOverlayFrameAnchor(0f, 0f)
        .setBackgroundFrameAnchor(x, y)
        .setScale(scale, scale)
        .setRotationDegrees(rot)
        .setAlphaScale(alpha)
        .build()
}

/**
 * Builds the complete Media3 Composition for export:
 * - Supports multi-track Picture-in-Picture overlays via VideoCompositorSettings (topmost zIndex
 *   first as inputId 0..K-1, main video sequence at inputId K, with transparent spacer PNGs so
 *   every PiP sequence aligns accurately to [offsetMs] and matches [totalMs] without stalling).
 * - Supports multiple independent Audio Studio tracks with fades, EQ, ducking, noise reduction,
 *   voice enhancement, and volume automation.
 */
fun buildComposition(
    ctx: Context,
    clips: List<Clip>,
    presentation: Presentation,
    outputWidth: Int,
    outputHeight: Int,
    tracks: List<AudioTrack>,
    pipClips: List<PipClip> = emptyList(),
    fps: Int = 0
): Composition {
    val totalMs = clips.sumOf { it.outputMs }.coerceAtLeast(100L)
    val mainItems = clips.map { c ->
        val builder = if (c.isImage) {
            EditedMediaItem.Builder(MediaItem.fromUri(c.uri))
                .setDurationUs(c.trimmedMs * 1000L)
                .setFrameRate(if (fps > 0) fps else 30)
                .setRemoveAudio(true)
        } else {
            val mi = MediaItem.Builder()
                .setUri(c.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(c.startMs)
                        .setEndPositionMs(c.endMs)
                        .build()
                ).build()
            EditedMediaItem.Builder(mi).setRemoveAudio(c.muted)
        }
        builder.setEffects(Effects(buildAudioProcessors(c), buildVideoEffects(ctx, c, presentation, true, fps))).build()
    }
    val mainSequence = EditedMediaItemSequence(mainItems)

    // Filter PiP tracks that overlap the main timeline and sort topmost zIndex first
    // (DefaultVideoCompositor draws inputId descending so inputId=0 renders ON TOP).
    val activePips = pipClips
        .filter { it.offsetMs < totalMs && it.outputMs > 0L }
        .sortedByDescending { it.zIndex }

    val sequences = mutableListOf<EditedMediaItemSequence>()
    val spacerUri by lazy { Uri.fromFile(makeTransparentPng(ctx)) }
    val targetFps = if (fps > 0) fps else 30

    for (pip in activePips) {
        val pipSeqItems = mutableListOf<EditedMediaItem>()
        if (pip.offsetMs > 0L) {
            pipSeqItems += EditedMediaItem.Builder(MediaItem.fromUri(spacerUri))
                .setDurationUs(pip.offsetMs * 1000L)
                .setFrameRate(targetFps)
                .setRemoveAudio(true)
                .build()
        }

        val maxAllowedMs = (totalMs - pip.offsetMs).coerceAtLeast(100L)
        val clampedEndMs = if (pip.isImage) {
            minOf(pip.trimmedMs, maxAllowedMs)
        } else {
            minOf(pip.endMs, pip.startMs + (maxAllowedMs * pip.speed).toLong())
        }

        val pipVideoEffects = mutableListOf<Effect>()
        if (!pip.isImage && pip.speed != 1f) pipVideoEffects += SpeedChangeEffect(pip.speed)
        val pipFrameEffect = PipFrameGlEffect(
            cornerRadius = pip.cornerRadius,
            borderWidth = pip.borderWidth,
            borderColor = pip.borderColor,
            shadowEnabled = pip.shadowEnabled,
            chromaKeyEnabled = pip.chromaKeyEnabled,
            chromaKeyColor = pip.chromaKeyColor,
            chromaKeyTolerance = pip.chromaKeyTolerance
        )
        if (!pipFrameEffect.isNoOp(pip.width, pip.height)) {
            pipVideoEffects += pipFrameEffect
        }
        if (fps > 0) pipVideoEffects += FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat())
        pipVideoEffects += Presentation.createForWidthAndHeight(
            outputWidth,
            outputHeight,
            Presentation.LAYOUT_SCALE_TO_FIT
        )

        val pipAudioProcs = mutableListOf<AudioProcessor>()
        if (!pip.isImage && !pip.muted) {
            if (pip.speed != 1f) pipAudioProcs += SonicAudioProcessor().apply { setSpeed(pip.speed) }
            if (pip.volume != 1f) pipAudioProcs += volumeProcessor(pip.volume)
        }

        val pipItemBuilder = if (pip.isImage) {
            EditedMediaItem.Builder(MediaItem.fromUri(pip.uri))
                .setDurationUs(clampedEndMs * 1000L)
                .setFrameRate(targetFps)
                .setRemoveAudio(true)
        } else {
            val mi = MediaItem.Builder()
                .setUri(pip.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(pip.startMs)
                        .setEndPositionMs(clampedEndMs.coerceAtLeast(pip.startMs + 100L))
                        .build()
                ).build()
            EditedMediaItem.Builder(mi).setRemoveAudio(pip.muted)
        }
        pipSeqItems += pipItemBuilder
            .setEffects(Effects(pipAudioProcs, pipVideoEffects))
            .build()

        val actualPipOutMs = if (pip.isImage) clampedEndMs else ((clampedEndMs - pip.startMs) / pip.speed).toLong()
        val trailingMs = totalMs - (pip.offsetMs + actualPipOutMs)
        if (trailingMs > 50L) {
            pipSeqItems += EditedMediaItem.Builder(MediaItem.fromUri(spacerUri))
                .setDurationUs(trailingMs * 1000L)
                .setFrameRate(targetFps)
                .setRemoveAudio(true)
                .build()
        }
        sequences += EditedMediaItemSequence(pipSeqItems)
    }

    // Main video sequence placed after PiP sequences so PiP renders ON TOP in DefaultVideoCompositor
    sequences += mainSequence

    // Collect voiceover windows for automatic audio ducking on music tracks
    val duckWindows = tracks
        .filter { it.isVoiceover }
        .map { vo ->
            val len = if (vo.durationMs > 0L) vo.durationMs else totalMs
            DuckWindow(vo.offsetMs, (vo.offsetMs + len).coerceAtMost(totalMs))
        }

    var loopUsed = false
    for (t in tracks) {
        if (t.offsetMs >= totalMs) continue
        val audioItems = mutableListOf<EditedMediaItem>()
        if (t.offsetMs > 0L) {
            audioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(makeSilence(ctx, t.offsetMs))))
                .setRemoveVideo(true)
                .build()
        }
        val loop = t.loop && t.offsetMs == 0L && !loopUsed
        if (loop) loopUsed = true

        val availableWindow = (totalMs - t.offsetMs).coerceAtLeast(100L)
        val explicitEnd = if (t.trimEndMs > t.trimStartMs) minOf(t.trimEndMs, t.trimStartMs + availableWindow) else t.trimStartMs + availableWindow
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(t.trimStartMs)
        if (!loop) clipping.setEndPositionMs(explicitEnd)
        val mi = MediaItem.Builder().setUri(t.uri).setClippingConfiguration(clipping.build()).build()

        val trackDurMs = if (loop) totalMs else (explicitEnd - t.trimStartMs).coerceAtLeast(100L)
        val studioProc = StudioAudioProcessor(
            totalDurationMs = trackDurMs,
            baseVolume = t.volume,
            fadeInMs = t.fadeInMs,
            fadeOutMs = t.fadeOutMs + t.crossfadeMs,
            noiseReduction = t.noiseReduction,
            voiceEnhance = t.voiceEnhance,
            duckingAmount = if (t.isVoiceover) 0f else t.duckingAmount,
            duckWindows = if (t.isVoiceover) emptyList() else duckWindows,
            eqBassDb = t.eqBassDb,
            eqMidDb = t.eqMidDb,
            eqTrebleDb = t.eqTrebleDb,
            volumePoints = t.volumePoints
        )
        val procs: List<AudioProcessor> = when {
            !studioProc.isNoOp() -> listOf(studioProc)
            t.volume != 1f -> listOf(volumeProcessor(t.volume))
            else -> emptyList()
        }
        audioItems += EditedMediaItem.Builder(mi)
            .setRemoveVideo(true)
            .setEffects(Effects(procs, emptyList()))
            .build()
        sequences += EditedMediaItemSequence(audioItems, loop)
    }

    val compBuilder = Composition.Builder(sequences)
        .experimentalSetForceAudioTrack(true)

    if (activePips.isNotEmpty()) {
        compBuilder.setVideoCompositorSettings(object : VideoCompositorSettings {
            override fun getOutputSize(inputSizes: List<Size>): Size = Size(outputWidth, outputHeight)

            override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
                return if (inputId in activePips.indices) {
                    evaluatePipOverlaySettings(activePips[inputId], presentationTimeUs)
                } else {
                    OverlaySettings.Builder().build()
                }
            }
        })
    }

    return compBuilder.build()
}
