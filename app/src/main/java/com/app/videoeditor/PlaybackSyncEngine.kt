@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure deterministic visual state for live clip transitions and fade in/out in preview,
 * mathematically aligned with [transitionAndFadeEffects] in Export.kt.
 */
data class TransitionPreviewState(
    val alpha: Float = 1f,
    val flashWhiteAlpha: Float = 0f,
    val translationXFrac: Float = 0f,
    val translationYFrac: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDeg: Float = 0f
)

/**
 * Combined live preview transform state for a clip at [localOutputMs] (incorporating
 * Ken Burns [Anim], [Keyframe] interpolation, and [TransitionPreviewState]).
 */
data class ClipPreviewTransform(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationXFrac: Float = 0f,
    val translationYFrac: Float = 0f,
    val rotationDeg: Float = 0f,
    val alpha: Float = 1f,
    val flashWhiteAlpha: Float = 0f
)

/** Resolved position inside a mixed photo + video project timeline. */
data class ResolvedTimelineCursor(
    val clipIndex: Int,
    val clip: Clip,
    val clipStartTimelineMs: Long,
    val localOutputMs: Long,
    val localSourceMs: Long
)

/**
 * Pure deterministic evaluators shared across live preview, mixed-media playback,
 * multi-track audio mixing, and unit tests.
 */
object PlaybackSyncEngine {

    /**
     * Resolves a global [timelineMs] onto the exact clip (photo or video) and local timestamps.
     */
    fun resolveTimelineCursor(clips: List<Clip>, timelineMs: Long): ResolvedTimelineCursor? {
        if (clips.isEmpty()) return null
        val clamped = timelineMs.coerceAtLeast(0L)
        var acc = 0L
        for ((idx, clip) in clips.withIndex()) {
            val dur = clip.outputMs.coerceAtLeast(1L)
            if (clamped < acc + dur || idx == clips.lastIndex) {
                val localOut = (clamped - acc).coerceIn(0L, dur)
                val localSrc = if (clip.isImage) localOut else (localOut * clip.speed).toLong().coerceIn(0L, clip.trimmedMs.coerceAtLeast(1L))
                return ResolvedTimelineCursor(
                    clipIndex = idx,
                    clip = clip,
                    clipStartTimelineMs = acc,
                    localOutputMs = localOut,
                    localSourceMs = localSrc
                )
            }
            acc += dur
        }
        return null
    }

    /**
     * Evaluates clip fade-in/out and exit transition visual state at [localOutputMs],
     * matching Export.kt's [transitionAndFadeEffects] formulas 1:1.
     */
    fun evaluateTransitionPreview(clip: Clip, localOutputMs: Long): TransitionPreviewState {
        val totalMs = clip.outputMs.coerceAtLeast(1L)
        val t = localOutputMs.coerceIn(0L, totalMs)
        val inMs = clip.fadeInMs.coerceAtLeast(0L)
        val outMs = maxOf(clip.fadeOutMs, clip.transitionMs).coerceAtLeast(0L)

        var alpha = 1f
        var flashWhite = 0f
        if (inMs > 0L && t < inMs) {
            alpha = (t.toFloat() / inMs).coerceIn(0f, 1f)
        }
        if (outMs > 0L && t > totalMs - outMs) {
            val outProg = ((totalMs - t).toFloat() / outMs).coerceIn(0f, 1f)
            if (clip.transitionType == TransitionType.FlashWhite && clip.transitionMs > 0L) {
                flashWhite = (1f - outProg).coerceIn(0f, 1f)
            } else {
                alpha = minOf(alpha, outProg)
            }
        }

        var tx = 0f
        var ty = 0f
        var sx = 1f
        var sy = 1f
        var rot = 0f

        val trMs = clip.transitionMs.coerceAtLeast(0L)
        if (trMs > 0L && t > totalMs - trMs && clip.transitionType != TransitionType.None &&
            clip.transitionType != TransitionType.Crossfade &&
            clip.transitionType != TransitionType.DipBlack &&
            clip.transitionType != TransitionType.FlashWhite
        ) {
            val p = ((t - (totalMs - trMs)).toFloat() / trMs).coerceIn(0f, 1f)
            val eased = p * p
            when (clip.transitionType) {
                TransitionType.SlideLeft -> tx = -eased
                TransitionType.ZoomBlur -> {
                    val s = 1f + 0.6f * eased
                    sx = s; sy = s
                }
                TransitionType.WipeLeft -> {
                    tx = -0.7f * eased
                    sx = (1f - 0.35f * eased).coerceAtLeast(0.05f)
                }
                TransitionType.WipeUp -> {
                    ty = -0.75f * eased
                    sy = (1f - 0.35f * eased).coerceAtLeast(0.05f)
                }
                TransitionType.SpinIn -> {
                    rot = -180f * eased
                    val s = (1f - 0.7f * eased).coerceAtLeast(0.15f)
                    sx = s; sy = s
                }
                TransitionType.Reveal -> {
                    val s = (1f - 0.85f * eased).coerceAtLeast(0.05f)
                    sx = s; sy = s
                }
                TransitionType.GlitchCut -> {
                    tx = sin(p * 48.0).toFloat() * 0.07f * p
                    ty = -sin(p * 31.0).toFloat() * 0.03f * p
                    val s = 1f + 0.22f * eased
                    sx = s; sy = s
                }
                TransitionType.CircleMask -> {
                    val s = (1f - 0.92f * eased).coerceAtLeast(0.04f)
                    sx = s; sy = s
                }
                else -> {}
            }
        }
        return TransitionPreviewState(
            alpha = alpha,
            flashWhiteAlpha = flashWhite,
            translationXFrac = tx,
            translationYFrac = ty,
            scaleX = sx,
            scaleY = sy,
            rotationDeg = rot
        )
    }

    /**
     * Evaluates combined live preview transform for a photo clip (base zoom/flip/rotation +
     * Ken Burns [Anim] + [Keyframe] + [TransitionPreviewState]) matching Export.kt.
     */
    fun evaluatePhotoPreviewTransform(clip: Clip, localOutputMs: Long): ClipPreviewTransform {
        val totalMs = clip.outputMs.coerceAtLeast(1L)
        val frac = (localOutputMs.toFloat() / totalMs).coerceIn(0f, 1f)
        val tr = evaluateTransitionPreview(clip, localOutputMs)

        var sx = clip.zoom * (if (clip.flipH) -1f else 1f)
        var sy = clip.zoom * (if (clip.flipV) -1f else 1f)
        var tx = 0f
        var ty = 0f
        var rot = clip.rotation.toFloat()
        var alpha = tr.alpha

        // Ken Burns Anim parity with Export.kt::animEffect
        when (clip.anim) {
            Anim.ZoomIn -> { val s = 1f + 0.25f * frac; sx *= s; sy *= s }
            Anim.ZoomOut -> { val s = 1.25f - 0.25f * frac; sx *= s; sy *= s }
            Anim.PanLeft -> { sx *= 1.2f; sy *= 1.2f; tx += 0.09f * (1f - 2f * frac) }
            Anim.PanRight -> { sx *= 1.2f; sy *= 1.2f; tx -= 0.09f * (1f - 2f * frac) }
            Anim.Pulse -> {
                val sec = localOutputMs / 1000f
                val s = 1f + 0.05f * sin(2.0 * PI * sec).toFloat()
                sx *= s; sy *= s
            }
            Anim.None -> {}
        }

        // Keyframe interpolation parity with Export.kt::kfEffects via shared KeyframeGraphEngine
        if (clip.keyframes.isNotEmpty()) {
            val kf = KeyframeGraphEngine.evaluate(clip.keyframes, frac)
            sx *= kf.scale
            sy *= kf.scale
            rot -= kf.rotation // OpenGL CCW -> Android View CW
            tx += kf.x * 0.5f
            ty -= kf.y * 0.5f // OpenGL +Y up -> Android +Y down
            alpha *= kf.opacity.coerceIn(0f, 1f)
        }

        return ClipPreviewTransform(
            scaleX = sx * tr.scaleX,
            scaleY = sy * tr.scaleY,
            translationXFrac = tx + tr.translationXFrac,
            translationYFrac = ty + tr.translationYFrac,
            rotationDeg = rot + tr.rotationDeg,
            alpha = alpha.coerceIn(0f, 1f),
            flashWhiteAlpha = tr.flashWhiteAlpha
        )
    }

    /**
     * Computes live preview gain for an [AudioTrack] at [timelineMs], matching [StudioAudioProcessor]
     * in Export.kt (base volume, volume automation curve, fade-in/out envelopes, and voice ducking).
     */
    fun evaluateAudioTrackPreviewGain(
        track: AudioTrack,
        timelineMs: Long,
        projectTotalMs: Long,
        duckWindows: List<DuckWindow>
    ): Float {
        if (track.muted) return 0f
        val trackStart = (track.offsetMs + track.delayMs).coerceAtLeast(0L)
        val effectiveDur = effectiveAudioTrackDurationMs(track, projectTotalMs)
        val localMs = timelineMs - trackStart
        if (localMs < 0L || localMs >= effectiveDur) return 0f

        val frac = (localMs.toFloat() / effectiveDur.coerceAtLeast(1L)).coerceIn(0f, 1f)
        var gain = interpVolume(track.volumePoints, frac, track.volume)

        if (track.fadeInMs > 0L && localMs < track.fadeInMs) {
            gain *= (localMs.toFloat() / track.fadeInMs).coerceIn(0f, 1f)
        }
        if (track.fadeOutMs > 0L && effectiveDur > track.fadeOutMs && localMs > effectiveDur - track.fadeOutMs) {
            gain *= ((effectiveDur - localMs).toFloat() / track.fadeOutMs).coerceIn(0f, 1f)
        }
        if (track.duckingAmount > 0.01f && !track.isVoiceover && duckWindows.isNotEmpty()) {
            val isDucked = duckWindows.any { timelineMs in it.startMs..it.endMs }
            if (isDucked) {
                gain *= (1f - track.duckingAmount.coerceIn(0f, 0.85f))
            }
        }
        return gain.coerceIn(0f, 1f)
    }

    /** Computes active playback duration for an [AudioTrack] accounting for trim, speed, and loop. */
    fun effectiveAudioTrackDurationMs(track: AudioTrack, projectTotalMs: Long, waveLenMs: Long = 0L): Long {
        if (track.loop) {
            val start = (track.offsetMs + track.delayMs).coerceAtLeast(0L)
            return (projectTotalMs - start).coerceAtLeast(500L)
        }
        val rawSpan = when {
            track.trimEndMs > track.trimStartMs -> track.trimEndMs - track.trimStartMs
            track.durationMs > 0L -> (track.durationMs - track.trimStartMs).coerceAtLeast(200L)
            waveLenMs > 0L -> (waveLenMs - track.trimStartMs).coerceAtLeast(200L)
            else -> projectTotalMs.coerceAtLeast(3_000L)
        }
        return (rawSpan / track.speed.coerceIn(0.25f, 4f)).toLong().coerceAtLeast(200L)
    }

    /** Builds timeline ducking windows from active voiceovers and unmuted dialogue video clips. */
    fun buildDuckWindows(clips: List<Clip>, audioTracks: List<AudioTrack>, projectTotalMs: Long): List<DuckWindow> {
        val windows = mutableListOf<DuckWindow>()
        audioTracks.filter { it.isVoiceover && !it.muted }.forEach { vo ->
            val s = (vo.offsetMs + vo.delayMs).coerceAtLeast(0L)
            val d = effectiveAudioTrackDurationMs(vo, projectTotalMs)
            windows += DuckWindow(s, s + d)
        }
        var acc = 0L
        clips.forEach { c ->
            val dur = c.outputMs.coerceAtLeast(1L)
            if (!c.isImage && !c.muted && c.volume > 0.1f) {
                windows += DuckWindow(acc, acc + dur)
            }
            acc += dur
        }
        return windows
    }

    /**
     * Selects up to [maxSlots] overlapping visible video PiPs to play simultaneously at [timelineMs],
     * prioritizing the selected PiP (if active) and highest [PipClip.zIndex] layers.
     */
    fun selectActiveVideoPips(
        pipClips: List<PipClip>,
        timelineMs: Long,
        selectedPipId: Long?,
        maxSlots: Int = MAX_LIVE_PIP_PLAYERS
    ): List<PipClip> {
        val overlapping = pipClips
            .filter { it.visible && !it.isImage && timelineMs in it.offsetMs until it.timelineEndMs }
            .sortedWith(
                compareByDescending<PipClip> { it.id == selectedPipId }
                    .thenByDescending { it.zIndex }
            )
            .take(maxSlots)
        if (overlapping.isNotEmpty()) return overlapping
        // When paused outside active windows, keep the selected video PiP pre-bound for instant scrub/preview
        val sel = pipClips.firstOrNull { it.id == selectedPipId && it.visible && !it.isImage }
        return if (sel != null) listOf(sel) else emptyList()
    }

    /**
     * Selects all active unmuted Audio Studio tracks at [timelineMs] respecting Solo/Mute rules,
     * capped at [maxSlots] simultaneous preview streams.
     */
    fun selectActiveAudioTracks(
        tracks: List<AudioTrack>,
        timelineMs: Long,
        projectTotalMs: Long,
        waveDurationsMs: Map<String, Long> = emptyMap(),
        maxSlots: Int = MAX_AUDIO_PREVIEW_PLAYERS
    ): List<AudioTrack> {
        val anySolo = tracks.any { it.solo && !it.muted }
        return tracks
            .filter { t ->
                if (t.muted || (anySolo && !t.solo)) return@filter false
                val start = (t.offsetMs + t.delayMs).coerceAtLeast(0L)
                val dur = effectiveAudioTrackDurationMs(t, projectTotalMs, waveDurationsMs[t.uri.toString()] ?: 0L)
                timelineMs in start until (start + dur)
            }
            .take(maxSlots)
    }

    const val MAX_LIVE_PIP_PLAYERS = 3
    const val MAX_AUDIO_PREVIEW_PLAYERS = 4
}

/**
 * Software photo preview parity renderer applying crop, color grading, filter looks,
 * vignette, chroma key, and geometric/gradient masks to photo clip bitmaps so photo preview
 * matches the OpenGL export shader ([CinematicGradeGlEffect] + [buildVideoEffects]).
 */
object PhotoParityRenderer {

    fun visualSignature(clip: Clip, bypassGrading: Boolean): String = buildString {
        append(clip.id).append('|').append(bypassGrading).append('|')
        append(clip.cropL).append(',').append(clip.cropR).append(',').append(clip.cropT).append(',').append(clip.cropB).append('|')
        if (!bypassGrading) {
            append(clip.brightness).append(',').append(clip.contrast).append(',').append(clip.saturation).append(',')
            append(clip.warmth).append(',').append(clip.exposure).append(',').append(clip.tint).append(',')
            append(clip.redGain).append(',').append(clip.greenGain).append(',').append(clip.blueGain).append(',')
            append(clip.vignette).append(',').append(clip.colorFade).append(',').append(clip.filter.ordinal).append('|')
            append(clip.chromaKeyEnabled).append(',').append(clip.chromaKeyColor).append(',').append(clip.chromaKeyTolerance).append('|')
            append(clip.maskShape.ordinal).append(',').append(clip.maskFeather).append(',').append(clip.maskInverted).append(',').append(clip.maskExpansion)
        }
    }

    fun render(source: Bitmap, clip: Clip, bypassGrading: Boolean): Bitmap {
        if (source.isRecycled || source.width <= 0 || source.height <= 0) return source
        val cropLeftPx = (source.width * clip.cropL.coerceIn(0f, 0.8f)).roundToInt()
        val cropRightPx = (source.width * (1f - clip.cropR.coerceIn(0f, 0.8f))).roundToInt()
            .coerceAtLeast(cropLeftPx + 4)
        val cropTopPx = (source.height * clip.cropT.coerceIn(0f, 0.8f)).roundToInt()
        val cropBottomPx = (source.height * (1f - clip.cropB.coerceIn(0f, 0.8f))).roundToInt()
            .coerceAtLeast(cropTopPx + 4)
        val srcRect = Rect(cropLeftPx, cropTopPx, cropRightPx, cropBottomPx)

        // Cap preview work bitmap to <= 1280px max edge for crisp quality & fast rendering
        val rawW = srcRect.width().coerceAtLeast(4)
        val rawH = srcRect.height().coerceAtLeast(4)
        val scale = if (maxOf(rawW, rawH) > 1280) 1280f / maxOf(rawW, rawH) else 1f
        val outW = (rawW * scale).roundToInt().coerceAtLeast(4)
        val outH = (rawH * scale).roundToInt().coerceAtLeast(4)

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (!bypassGrading) {
            paint.colorFilter = ColorMatrixColorFilter(buildParityColorMatrix(clip))
        }
        canvas.drawBitmap(source, srcRect, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), paint)

        if (!bypassGrading) {
            // Vignette parity
            if (clip.vignette > 0.01f) {
                val radius = hypot(outW * 0.5f, outH * 0.5f).coerceAtLeast(1f)
                val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        outW * 0.5f, outH * 0.5f, radius,
                        intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((clip.vignette.coerceIn(0f, 1f) * 215f).roundToInt(), 0, 0, 0)),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vigPaint)
            }

            // Mask + Chroma Key pixel pass (only executed when enabled)
            if (clip.maskShape != MaskShape.None || clip.chromaKeyEnabled) {
                applyMaskAndChromaPass(out, clip)
            }
        }
        return out
    }

    private fun buildParityColorMatrix(c: Clip): ColorMatrix {
        val combined = ColorMatrix()

        // 1. Saturation
        val satBoost = when (c.filter) {
            Filter.Gray, Filter.Noir -> -1f
            Filter.Vintage -> -0.30f
            Filter.Cinema -> 0.10f
            Filter.Vivid -> 0.40f
            Filter.Fade -> -0.20f
            Filter.Pop -> 0.60f
            Filter.TealOrange -> 0.18f
            Filter.Moody -> -0.28f
            else -> 0f
        }
        val sat = (1f + c.saturation + satBoost).coerceAtLeast(0f)
        val satM = ColorMatrix().apply { setSaturation(sat) }
        combined.postConcat(satM)

        // 2. Sepia / Invert look matrices
        when (c.filter) {
            Filter.Sepia -> combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.393f, 0.769f, 0.189f, 0f, 0f,
                        0.349f, 0.686f, 0.168f, 0f, 0f,
                        0.272f, 0.534f, 0.131f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            Filter.Invert -> combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
            else -> {}
        }

        // 3. RGB channel gains (warmth + tint + filter tint + explicit RGB gains)
        var rScale = c.redGain * (1f + 0.30f * c.warmth)
        var gScale = c.greenGain * (1f - 0.18f * c.tint)
        var bScale = c.blueGain * (1f - 0.30f * c.warmth) * (1f + 0.15f * c.tint)
        when (c.filter) {
            Filter.Vintage -> { rScale *= 1.10f; bScale *= 0.85f }
            Filter.Cinema -> { rScale *= 1.08f; gScale *= 0.97f; bScale *= 1.05f }
            Filter.Warm -> { rScale *= 1.15f; bScale *= 0.88f }
            Filter.Cool -> { rScale *= 0.88f; bScale *= 1.15f }
            Filter.TealOrange -> { rScale *= 1.14f; gScale *= 1.01f; bScale *= 0.92f }
            Filter.Kodak -> { rScale *= 1.08f; gScale *= 1.02f; bScale *= 0.94f }
            else -> {}
        }
        val exposureScale = Math.pow(2.0, c.exposure.toDouble()).toFloat().coerceIn(0.25f, 4f)
        val filterContrast = when (c.filter) {
            Filter.Noir -> 0.30f
            Filter.Cinema -> 0.20f
            Filter.Vivid -> 0.15f
            Filter.Fade -> -0.25f
            Filter.Pop -> 0.20f
            Filter.TealOrange -> 0.18f
            Filter.Kodak -> 0.22f
            Filter.Moody -> 0.25f
            else -> 0f
        }
        val contrastScale = (1f + c.contrast + filterContrast).coerceIn(0.2f, 2.5f)
        val filterBright = when (c.filter) {
            Filter.Fade -> 0.08f
            Filter.Kodak -> 0.03f
            Filter.Moody -> -0.06f
            else -> 0f
        }
        val fadeLift = c.colorFade.coerceIn(0f, 1f) * 28f
        val offset = 128f * (1f - contrastScale) + (c.brightness + filterBright) * 255f + fadeLift

        combined.postConcat(
            ColorMatrix(
                floatArrayOf(
                    rScale * exposureScale * contrastScale, 0f, 0f, 0f, offset,
                    0f, gScale * exposureScale * contrastScale, 0f, 0f, offset,
                    0f, 0f, bScale * exposureScale * contrastScale, 0f, offset,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
        return combined
    }

    private fun applyMaskAndChromaPass(bmp: Bitmap, clip: Clip) {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val kr = Color.red(clip.chromaKeyColor) / 255f
        val kg = Color.green(clip.chromaKeyColor) / 255f
        val kb = Color.blue(clip.chromaKeyColor) / 255f
        val chromaLow = (clip.chromaKeyTolerance - 0.08f).coerceAtLeast(0.01f)
        val chromaHigh = (clip.chromaKeyTolerance + 0.08f).coerceAtLeast(chromaLow + 0.02f)
        val chromaSpan = (chromaHigh - chromaLow).coerceAtLeast(0.01f)

        val feather = clip.maskFeather.coerceIn(0.005f, 0.45f)
        val exp = clip.maskExpansion.coerceIn(-0.35f, 0.35f)
        val invW = 1f / w.coerceAtLeast(1)
        val invH = 1f / h.coerceAtLeast(1)

        for (y in 0 until h) {
            val v = y * invH
            val rowOff = y * w
            for (x in 0 until w) {
                val u = x * invW
                val idx = rowOff + x
                val c = pixels[idx]
                var a = Color.alpha(c) / 255f
                if (a <= 0f) continue

                if (clip.chromaKeyEnabled) {
                    val dr = Color.red(c) / 255f - kr
                    val dg = Color.green(c) / 255f - kg
                    val db = Color.blue(c) / 255f - kb
                    val dist = sqrt(dr * dr + dg * dg + db * db)
                    if (dist <= chromaLow) {
                        a = 0f
                    } else if (dist < chromaHigh) {
                        val t = ((dist - chromaLow) / chromaSpan).coerceIn(0f, 1f)
                        a *= t * t * (3f - 2f * t)
                    }
                }

                if (a > 0f && clip.maskShape != MaskShape.None) {
                    val mAlpha = evaluateMaskAlpha(clip.maskShape, u, v, feather, exp, clip.maskInverted)
                    a *= mAlpha
                }

                pixels[idx] = Color.argb((a * 255f).roundToInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    /** Matches GlEffects.kt fragment shader mask geometry & feathering 1:1. */
    fun evaluateMaskAlpha(
        shape: MaskShape,
        u: Float,
        v: Float,
        feather: Float,
        expansion: Float,
        inverted: Boolean
    ): Float {
        val f = feather.coerceIn(0.005f, 0.45f)
        // GLSL vTexSamplingCoord.y is bottom-to-top (uvY = 1 - v)
        val uvY = 1f - v
        val dx = u - 0.5f
        val dy = uvY - 0.5f
        fun smoothstep(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0).coerceAtLeast(1e-4f)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
        var m = when (shape) {
            MaskShape.None -> 1f
            MaskShape.Circle -> {
                val r = (0.42f + expansion).coerceIn(0.05f, 0.72f)
                1f - smoothstep(r - f, r + f, hypot(dx, dy))
            }
            MaskShape.RoundedRect -> {
                val half = (0.36f + expansion).coerceIn(0.06f, 0.49f)
                val qx = (abs(dx) - half).coerceAtLeast(0f)
                val qy = (abs(dy) - half).coerceAtLeast(0f)
                val sd = hypot(qx, qy) - 0.1f
                1f - smoothstep(-f, f, sd)
            }
            MaskShape.SplitH -> {
                val edge = (0.5f - expansion).coerceIn(0.05f, 0.95f)
                smoothstep(edge - f, edge + f, uvY)
            }
            MaskShape.SplitV -> {
                val edge = (0.5f - expansion).coerceIn(0.05f, 0.95f)
                smoothstep(edge - f, edge + f, u)
            }
            MaskShape.LinearGrad -> {
                val center = (0.5f + expansion).coerceIn(0.1f, 0.9f)
                smoothstep(center - 0.35f - f, center + 0.35f + f, uvY)
            }
            MaskShape.RadialGrad -> {
                val r = (0.48f + expansion).coerceIn(0.1f, 0.85f)
                1f - smoothstep(0.08f, r + f, hypot(dx, dy))
            }
        }
        if (inverted) m = 1f - m
        return m.coerceIn(0f, 1f)
    }
}

/**
 * Bounded pool of up to [PlaybackSyncEngine.MAX_LIVE_PIP_PLAYERS] ExoPlayer instances
 * enabling simultaneous live playback of overlapping video PiP layers.
 * Slot 0 wraps the primary [primaryPipPlayer] for full backward compatibility.
 */
class MultiPipPlaybackController(
    private val ctx: Context,
    private val primaryPipPlayer: ExoPlayer
) {
    private data class Slot(
        val player: ExoPlayer,
        var boundPipId: Long? = null,
        var mediaKey: Triple<Long, Long, Long>? = null,
        var chromaKeySig: String? = null
    )

    private val slots = mutableListOf(Slot(primaryPipPlayer))

    private fun ensureSlots(needed: Int) {
        val target = needed.coerceIn(1, PlaybackSyncEngine.MAX_LIVE_PIP_PLAYERS)
        while (slots.size < target) {
            slots += Slot(ExoPlayer.Builder(ctx).build())
        }
    }

    /** Returns the [ExoPlayer] currently assigned to [pipId], or null if not live-bound. */
    fun playerFor(pipId: Long): ExoPlayer? = slots.firstOrNull { it.boundPipId == pipId }?.player

    /** Returns IDs of all video PiP layers currently assigned a live player slot. */
    fun activeBoundPipIds(): Set<Long> = slots.mapNotNull { it.boundPipId }.toSet()

    /**
     * Synchronizes up to 3 overlapping video PiP tracks to [timelineMs], applying clipping,
     * speed, volume/mute, optional live GL chroma key, and play/pause drift correction.
     */
    fun syncAll(
        pipClips: List<PipClip>,
        timelineMs: Long,
        selectedPipId: Long?,
        mainIsPlaying: Boolean
    ) {
        val targets = PlaybackSyncEngine.selectActiveVideoPips(pipClips, timelineMs, selectedPipId)
        if (targets.isEmpty()) {
            pauseAll()
            slots.forEach { it.boundPipId = null }
            return
        }
        ensureSlots(targets.size)

        // Preserve existing slot assignments to avoid unnecessary decoder re-preparation
        val assigned = LinkedHashMap<Long, Slot>()
        val targetIds = targets.map { it.id }.toSet()

        // First keep any slot already bound to a still-active target
        for (slot in slots) {
            val id = slot.boundPipId
            if (id != null && id in targetIds && id !in assigned) {
                assigned[id] = slot
            }
        }
        // Assign remaining targets to free slots
        val freeSlots = slots.filter { it !in assigned.values }.toMutableList()
        for (pip in targets) {
            if (pip.id !in assigned && freeSlots.isNotEmpty()) {
                val slot = freeSlots.removeAt(0)
                slot.boundPipId = pip.id
                assigned[pip.id] = slot
            }
        }
        // Pause & unbind unused slots
        for (slot in slots) {
            if (slot !in assigned.values) {
                if (slot.player.isPlaying) slot.player.pause()
                slot.boundPipId = null
            }
        }

        // Configure and synchronize each assigned slot
        for (pip in targets) {
            val slot = assigned[pip.id] ?: continue
            val p = slot.player
            val key = Triple(pip.id, pip.startMs, pip.endMs)
            if (key != slot.mediaKey) {
                slot.mediaKey = key
                val mi = MediaItem.Builder()
                    .setUri(pip.uri)
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(pip.startMs)
                            .setEndPositionMs(pip.endMs)
                            .build()
                    ).build()
                p.setMediaItem(mi)
                p.prepare()
            }

            // Live GPU chroma key + blend mode parity on video PiP stream
            val needsGlFx = pip.chromaKeyEnabled || pip.blendMode != BlendModeType.Normal
            val fxSig = if (needsGlFx) "${pip.chromaKeyEnabled}|${pip.chromaKeyColor}|${pip.chromaKeyTolerance}|${pip.blendMode.ordinal}" else "none"
            if (fxSig != slot.chromaKeySig) {
                slot.chromaKeySig = fxSig
                runCatching {
                    if (needsGlFx) {
                        p.setVideoEffects(
                            listOf(
                                CinematicGradeGlEffect(
                                    chromaKeyEnabled = pip.chromaKeyEnabled,
                                    chromaKeyColor = pip.chromaKeyColor,
                                    chromaKeyTolerance = pip.chromaKeyTolerance,
                                    blendMode = pip.blendMode
                                )
                            )
                        )
                    } else {
                        p.setVideoEffects(emptyList())
                    }
                }
            }

            p.volume = if (pip.muted) 0f else pip.volume.coerceIn(0f, 1f)
            p.setPlaybackParameters(PlaybackParameters(pip.speed))

            val inWindow = timelineMs in pip.offsetMs until pip.timelineEndMs
            if (!inWindow) {
                if (p.isPlaying) p.pause()
                continue
            }
            val expectedLocalMs = ((timelineMs - pip.offsetMs) * pip.speed).toLong()
                .coerceIn(0L, pip.trimmedMs.coerceAtLeast(1L))
            val drift = abs(p.currentPosition - expectedLocalMs)
            if (!mainIsPlaying) {
                if (p.isPlaying) p.pause()
                if (drift > 90L) p.seekTo(expectedLocalMs)
            } else {
                if (p.playbackState == Player.STATE_ENDED || drift > 280L) {
                    p.seekTo(expectedLocalMs)
                }
                if (!p.isPlaying) p.play()
            }
        }
    }

    fun pauseAll() {
        slots.forEach { if (it.player.isPlaying) it.player.pause() }
    }

    fun clearAll() {
        slots.forEach {
            it.player.pause()
            it.player.clearMediaItems()
            it.boundPipId = null
            it.mediaKey = null
            it.chromaKeySig = null
        }
    }

    fun releaseExtraPlayers() {
        // Release slots 1..N (slot 0 is primaryPipPlayer owned by EditorViewModel)
        for (i in 1 until slots.size) {
            runCatching { slots[i].player.release() }
        }
        if (slots.size > 1) {
            val primary = slots.first()
            slots.clear()
            slots.add(primary)
        }
    }
}

/**
 * Bounded pool of up to [PlaybackSyncEngine.MAX_AUDIO_PREVIEW_PLAYERS] ExoPlayer instances
 * enabling simultaneous live multi-track audio preview (BGM + Voiceover + SFX) with real-time
 * fade-in/out, volume automation, voice ducking, solo/mute, pitch, and speed synchronization.
 */
class MultiTrackAudioPreviewEngine(
    private val ctx: Context,
    private val primaryAudioPlayer: ExoPlayer
) {
    private data class Slot(
        val player: ExoPlayer,
        var boundTrackId: Long? = null,
        var mediaKey: Triple<Long, Long, Long>? = null
    )

    private val slots = mutableListOf(Slot(primaryAudioPlayer))

    private fun ensureSlots(needed: Int) {
        val target = needed.coerceIn(1, PlaybackSyncEngine.MAX_AUDIO_PREVIEW_PLAYERS)
        while (slots.size < target) {
            slots += Slot(ExoPlayer.Builder(ctx).build())
        }
    }

    fun activeBoundTrackIds(): Set<Long> = slots.mapNotNull { it.boundTrackId }.toSet()

    fun syncAll(
        clips: List<Clip>,
        tracks: List<AudioTrack>,
        timelineMs: Long,
        projectTotalMs: Long,
        waveDurationsMs: Map<String, Long>,
        mainIsPlaying: Boolean
    ) {
        val activeTracks = PlaybackSyncEngine.selectActiveAudioTracks(
            tracks = tracks,
            timelineMs = timelineMs,
            projectTotalMs = projectTotalMs,
            waveDurationsMs = waveDurationsMs
        )
        if (activeTracks.isEmpty()) {
            pauseAll()
            slots.forEach { it.boundTrackId = null }
            return
        }
        ensureSlots(activeTracks.size)
        val duckWindows = PlaybackSyncEngine.buildDuckWindows(clips, tracks, projectTotalMs)

        val assigned = LinkedHashMap<Long, Slot>()
        val activeIds = activeTracks.map { it.id }.toSet()
        for (slot in slots) {
            val id = slot.boundTrackId
            if (id != null && id in activeIds && id !in assigned) {
                assigned[id] = slot
            }
        }
        val freeSlots = slots.filter { it !in assigned.values }.toMutableList()
        for (t in activeTracks) {
            if (t.id !in assigned && freeSlots.isNotEmpty()) {
                val slot = freeSlots.removeAt(0)
                slot.boundTrackId = t.id
                assigned[t.id] = slot
            }
        }
        for (slot in slots) {
            if (slot !in assigned.values) {
                if (slot.player.isPlaying) slot.player.pause()
                slot.boundTrackId = null
            }
        }

        for (track in activeTracks) {
            val slot = assigned[track.id] ?: continue
            val p = slot.player
            val key = Triple(track.id, track.trimStartMs, track.trimEndMs)
            if (key != slot.mediaKey) {
                slot.mediaKey = key
                val clipBuilder = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(track.trimStartMs)
                if (track.trimEndMs > track.trimStartMs) clipBuilder.setEndPositionMs(track.trimEndMs)
                val mi = MediaItem.Builder()
                    .setUri(track.uri)
                    .setClippingConfiguration(clipBuilder.build())
                    .build()
                p.setMediaItem(mi)
                p.repeatMode = if (track.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                p.prepare()
            } else {
                val desiredRepeat = if (track.loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                if (p.repeatMode != desiredRepeat) p.repeatMode = desiredRepeat
            }

            val liveGain = PlaybackSyncEngine.evaluateAudioTrackPreviewGain(
                track = track,
                timelineMs = timelineMs,
                projectTotalMs = projectTotalMs,
                duckWindows = duckWindows
            )
            p.volume = liveGain
            p.setPlaybackParameters(PlaybackParameters(track.speed, track.pitch))

            val trackStart = (track.offsetMs + track.delayMs).coerceAtLeast(0L)
            val rawPos = ((timelineMs - trackStart).coerceAtLeast(0L) * track.speed).toLong()
            val clipDur = when {
                track.trimEndMs > track.trimStartMs -> track.trimEndMs - track.trimStartMs
                track.durationMs > 200L -> track.durationMs
                else -> (waveDurationsMs[track.uri.toString()] ?: 0L)
            }
            val targetPos = if (track.loop && clipDur > 200L) rawPos % clipDur else rawPos
            val drift = abs(p.currentPosition - targetPos)
            if (!mainIsPlaying) {
                if (p.isPlaying) p.pause()
                if (drift > 140L) p.seekTo(targetPos)
            } else {
                if (p.playbackState == Player.STATE_ENDED || drift > 360L) {
                    p.seekTo(targetPos)
                }
                if (!p.isPlaying) p.play()
            }
        }
    }

    fun pauseAll() {
        slots.forEach { if (it.player.isPlaying) it.player.pause() }
    }

    fun clearAll() {
        slots.forEach {
            it.player.pause()
            it.player.clearMediaItems()
            it.boundTrackId = null
            it.mediaKey = null
        }
    }

    fun releaseExtraPlayers() {
        for (i in 1 until slots.size) {
            runCatching { slots[i].player.release() }
        }
        if (slots.size > 1) {
            val primary = slots.first()
            slots.clear()
            slots.add(primary)
        }
    }
}
