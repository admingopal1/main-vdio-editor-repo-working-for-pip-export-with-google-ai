@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Time window [startMs, endMs] where another track (e.g., voiceover) is active for ducking. */
data class DuckWindow(val startMs: Long, val endMs: Long)

/**
 * Real-time PCM 16-bit Media3 AudioProcessor implementing:
 * - Fade-in and fade-out envelopes
 * - Volume automation keyframes (List<VolumePoint>)
 * - Audio ducking during voiceover/dialogue windows
 * - Adaptive noise gate (noise reduction)
 * - Voice enhancement (85 Hz high-pass rumble removal + presence boost + soft limiter)
 * - 3-band Biquad Equalizer (120 Hz bass shelf, 1 kHz mid peaking, 6 kHz treble shelf)
 */
class StudioAudioProcessor(
    private val totalDurationMs: Long,
    private val baseVolume: Float = 1f,
    private val fadeInMs: Long = 0L,
    private val fadeOutMs: Long = 0L,
    private val noiseReduction: Float = 0f,
    private val voiceEnhance: Boolean = false,
    private val duckingAmount: Float = 0f,
    private val duckWindows: List<DuckWindow> = emptyList(),
    private val eqBassDb: Float = 0f,
    private val eqMidDb: Float = 0f,
    private val eqTrebleDb: Float = 0f,
    private val volumePoints: List<VolumePoint> = emptyList(),
    private val pan: Float = 0f,
    private val echoAmount: Float = 0f
) : BaseAudioProcessor() {

    private var framesProcessed: Long = 0L
    private var sampleRate: Int = 44100
    private var channels: Int = 2
    private var gateEnv: Float = 1f
    private var duckEnv: Float = 1f

    // Per-channel biquad filter states (up to 8 channels)
    private var hpFilters: Array<Biquad> = emptyArray()
    private var bassFilters: Array<Biquad> = emptyArray()
    private var midFilters: Array<Biquad> = emptyArray()
    private var trebleFilters: Array<Biquad> = emptyArray()

    // ~140ms circular delay buffer for lightweight stereo echo/reverb ambience
    private var delayBuffer: FloatArray = FloatArray(0)
    private var delayWriteIdx: Int = 0
    private var delayLenFrames: Int = 0

    private val hasEq: Boolean
        get() = abs(eqBassDb) > 0.1f || abs(eqMidDb) > 0.1f || abs(eqTrebleDb) > 0.1f

    fun isNoOp(): Boolean =
        abs(baseVolume - 1f) < 0.005f &&
            fadeInMs <= 0L && fadeOutMs <= 0L &&
            noiseReduction <= 0.005f && !voiceEnhance &&
            (duckingAmount <= 0.005f || duckWindows.isEmpty()) &&
            !hasEq && volumePoints.isEmpty() &&
            abs(pan) <= 0.02f && echoAmount <= 0.005f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        channels = inputAudioFormat.channelCount.coerceIn(1, 8)
        rebuildFilters()
        return inputAudioFormat
    }

    override fun onFlush() {
        framesProcessed = 0L
        gateEnv = 1f
        duckEnv = 1f
        rebuildFilters()
    }

    private fun rebuildFilters() {
        hpFilters = Array(channels) { Biquad.highPass(sampleRate.toDouble(), 85.0, 0.707) }
        bassFilters = Array(channels) { Biquad.lowShelf(sampleRate.toDouble(), 120.0, eqBassDb.toDouble()) }
        val midBoost = eqMidDb + if (voiceEnhance) 3.5f else 0f
        midFilters = Array(channels) { Biquad.peaking(sampleRate.toDouble(), if (voiceEnhance) 2800.0 else 1000.0, 1.0, midBoost.toDouble()) }
        trebleFilters = Array(channels) { Biquad.highShelf(sampleRate.toDouble(), 6000.0, eqTrebleDb.toDouble()) }
        delayLenFrames = ((sampleRate * 140L) / 1000L).toInt().coerceAtLeast(1)
        delayBuffer = if (echoAmount > 0.005f) FloatArray(delayLenFrames * channels) else FloatArray(0)
        delayWriteIdx = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val totalFrames = (totalDurationMs.coerceAtLeast(1L) * sampleRate) / 1000L
        val fadeInFrames = (fadeInMs * sampleRate) / 1000L
        val fadeOutFrames = (fadeOutMs * sampleRate) / 1000L
        val gateThreshold = noiseReduction * 0.06f
        val clampedPan = pan.coerceIn(-1f, 1f)
        val leftPanGain = if (clampedPan > 0f) 1f - clampedPan else 1f
        val rightPanGain = if (clampedPan < 0f) 1f + clampedPan else 1f
        val wet = echoAmount.coerceIn(0f, 0.85f)

        val bytesPerFrame = channels * 2
        val frameCount = remaining / bytesPerFrame

        for (f in 0 until frameCount) {
            val frameIdx = framesProcessed++
            val timeMs = (frameIdx * 1000L) / sampleRate
            val frac = (frameIdx.toFloat() / totalFrames.coerceAtLeast(1L)).coerceIn(0f, 1f)

            // 1. Envelope: fade-in, fade-out, volume automation
            var gain = interpVolume(volumePoints, frac, baseVolume)
            if (fadeInFrames > 0 && frameIdx < fadeInFrames) {
                gain *= frameIdx.toFloat() / fadeInFrames
            }
            if (fadeOutFrames > 0 && totalFrames > 0 && frameIdx > totalFrames - fadeOutFrames) {
                gain *= ((totalFrames - frameIdx).toFloat() / fadeOutFrames).coerceIn(0f, 1f)
            }

            // 2. Smooth audio ducking during voiceover windows
            if (duckingAmount > 0.005f && duckWindows.isNotEmpty()) {
                val insideDuck = duckWindows.any { timeMs in it.startMs..it.endMs }
                val targetDuck = if (insideDuck) (1f - duckingAmount.coerceIn(0f, 0.85f)) else 1f
                duckEnv += (targetDuck - duckEnv) * 0.003f
                gain *= duckEnv
            }

            // Read frame samples for peak measurement (noise gate)
            var framePeak = 0f
            val samples = FloatArray(channels)
            for (ch in 0 until channels) {
                val s = inputBuffer.short / 32768f
                samples[ch] = s
                val a = abs(s)
                if (a > framePeak) framePeak = a
            }

            // 3. Adaptive noise gate
            if (noiseReduction > 0.005f) {
                val targetGate = if (framePeak < gateThreshold) 1f - noiseReduction * 0.85f else 1f
                val coeff = if (targetGate > gateEnv) 0.02f else 0.0015f
                gateEnv += (targetGate - gateEnv) * coeff
                gain *= gateEnv
            }

            // 4. EQ + Voice Enhance + Echo + Pan + Soft Limiter
            for (ch in 0 until channels) {
                var x = samples[ch]
                if (voiceEnhance) {
                    x = hpFilters[ch].process(x)
                }
                if (abs(eqBassDb) > 0.1f) x = bassFilters[ch].process(x)
                if (abs(eqMidDb) > 0.1f || voiceEnhance) x = midFilters[ch].process(x)
                if (abs(eqTrebleDb) > 0.1f) x = trebleFilters[ch].process(x)
                if (wet > 0.005f && delayBuffer.isNotEmpty()) {
                    val dIdx = delayWriteIdx * channels + ch
                    val delayed = delayBuffer[dIdx]
                    val blended = x + delayed * wet * 0.55f
                    delayBuffer[dIdx] = (x + delayed * (wet * 0.35f)).coerceIn(-1f, 1f)
                    x = blended
                }
                val chPan = when {
                    channels < 2 -> 1f
                    ch == 0 -> leftPanGain
                    ch == 1 -> rightPanGain
                    else -> 1f
                }
                x *= gain * chPan
                if (voiceEnhance || gain > 1f || wet > 0.005f) {
                    x = tanh(x.toDouble()).toFloat()
                }
                val pcm = (x.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                out.putShort(pcm)
            }
            if (wet > 0.005f && delayBuffer.isNotEmpty()) {
                delayWriteIdx = (delayWriteIdx + 1) % delayLenFrames
            }
        }
        out.flip()
    }
}

/** Standard Direct Form II Transposed 2nd-order Biquad IIR filter. */
internal class Biquad(
    private val b0: Double,
    private val b1: Double,
    private val b2: Double,
    private val a1: Double,
    private val a2: Double
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(input: Float): Float {
        val x = input.toDouble()
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y.toFloat()
    }

    companion object {
        fun highPass(fs: Double, fc: Double, q: Double): Biquad {
            val w0 = 2.0 * PI * fc / fs
            val cosW = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            return Biquad(
                b0 = ((1.0 + cosW) / 2.0) / a0,
                b1 = -(1.0 + cosW) / a0,
                b2 = ((1.0 + cosW) / 2.0) / a0,
                a1 = (-2.0 * cosW) / a0,
                a2 = (1.0 - alpha) / a0
            )
        }

        fun peaking(fs: Double, fc: Double, q: Double, gainDb: Double): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cosW = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            return Biquad(
                b0 = (1.0 + alpha * a) / a0,
                b1 = (-2.0 * cosW) / a0,
                b2 = (1.0 - alpha * a) / a0,
                a1 = (-2.0 * cosW) / a0,
                a2 = (1.0 - alpha / a) / a0
            )
        }

        fun lowShelf(fs: Double, fc: Double, gainDb: Double): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cosW = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha
            return Biquad(
                b0 = (a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha)) / a0,
                b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW)) / a0,
                b2 = (a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha)) / a0,
                a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW)) / a0,
                a2 = ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha) / a0
            )
        }

        fun highShelf(fs: Double, fc: Double, gainDb: Double): Biquad {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / fs
            val cosW = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
            return Biquad(
                b0 = (a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)) / a0,
                b1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)) / a0,
                b2 = (a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)) / a0,
                a1 = (2.0 * ((a - 1.0) - (a + 1.0) * cosW)) / a0,
                a2 = ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0
            )
        }
    }
}

/**
 * Pure on-device audio & video analysis utilities (100% offline, zero cloud dependency):
 * - Silence detection from waveform peaks
 * - Highlight / audio energy peak detection
 * - Scene cut detection via frame luminance histogram delta
 * - Smart vertical reframing via horizontal edge-saliency center-of-mass
 */
object MediaAnalyzer {

    /** Detects silent regions longer than [minSilenceMs] where loudness stays below [threshold]. */
    fun detectSilencesFromPeaks(
        peaks: FloatArray,
        bucketMs: Int = 100,
        threshold: Float = 0.14f,
        minSilenceMs: Long = 600L
    ): List<SilenceSegment> {
        if (peaks.isEmpty()) return emptyList()
        val out = mutableListOf<SilenceSegment>()
        var runStart = -1
        for (i in peaks.indices) {
            if (peaks[i] < threshold) {
                if (runStart < 0) runStart = i
            } else if (runStart >= 0) {
                val dur = (i - runStart) * bucketMs.toLong()
                if (dur >= minSilenceMs) {
                    out += SilenceSegment(runStart * bucketMs.toLong(), i * bucketMs.toLong())
                }
                runStart = -1
            }
        }
        if (runStart >= 0) {
            val dur = (peaks.size - runStart) * bucketMs.toLong()
            if (dur >= minSilenceMs) {
                out += SilenceSegment(runStart * bucketMs.toLong(), peaks.size * bucketMs.toLong())
            }
        }
        return out
    }

    /** Finds top [maxCount] high-energy audio moments spaced at least [minSpacingMs] apart. */
    fun detectHighlightsFromPeaks(
        peaks: FloatArray,
        bucketMs: Int = 100,
        maxCount: Int = 5,
        minSpacingMs: Long = 2000L
    ): List<HighlightMoment> {
        if (peaks.size < 3) return emptyList()
        val candidates = mutableListOf<Pair<Long, Float>>()
        for (i in 1 until peaks.size - 1) {
            val v = peaks[i]
            if (v >= peaks[i - 1] && v >= peaks[i + 1] && v > 0.55f) {
                candidates += (i * bucketMs.toLong()) to v
            }
        }
        val selected = mutableListOf<HighlightMoment>()
        for ((t, score) in candidates.sortedByDescending { it.second }) {
            if (selected.size >= maxCount) break
            if (selected.none { abs(it.timeMs - t) < minSpacingMs }) {
                selected += HighlightMoment(t, score, "Peak ${(score * 100).toInt()}%")
            }
        }
        return selected.sortedBy { it.timeMs }
    }

    /** Samples frames every ~750ms and detects abrupt luminance/color cuts. */
    fun detectSceneCuts(ctx: Context, uri: Uri, startMs: Long, endMs: Long, threshold: Float = 0.28f): List<Long> {
        val cuts = mutableListOf<Long>()
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val span = (endMs - startMs).coerceAtLeast(0L)
            val stepMs = maxOf(600L, span / 24L)
            var prevHist: FloatArray? = null
            var t = startMs
            while (t < endMs - 400L) {
                val bmp = r.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 64, 36)
                if (bmp != null) {
                    val hist = luminanceHistogram(bmp)
                    bmp.recycle()
                    prevHist?.let { prev ->
                        var diff = 0f
                        for (i in hist.indices) diff += abs(hist[i] - prev[i])
                        if (diff * 0.5f >= threshold && t > startMs + 500L) {
                            cuts += t
                        }
                    }
                    prevHist = hist
                }
                t += stepMs
            }
        } catch (_: Exception) {
        } finally {
            runCatching { r.release() }
        }
        return cuts
    }

    /**
     * Estimates horizontal subject center-of-mass (returning cropL, cropR for 9:16 vertical reframe)
     * by computing Sobel-like horizontal gradient saliency across sampled frames.
     */
    fun computeSmartVerticalReframe(ctx: Context, uri: Uri, timeMs: Long, srcW: Int, srcH: Int): Pair<Float, Float> {
        if (srcW <= 0 || srcH <= 0) return 0f to 0f
        val targetAspect = 9f / 16f
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        if (srcAspect <= targetAspect + 0.05f) return 0f to 0f

        var centerNorm = 0.5f
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            val bmp = r.getScaledFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 96, 54)
            if (bmp != null) {
                centerNorm = horizontalSaliencyCenter(bmp)
                bmp.recycle()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { r.release() }
        }

        val keepFraction = (targetAspect / srcAspect).coerceIn(0.25f, 1f)
        val totalCrop = (1f - keepFraction).coerceIn(0f, 0.7f)
        val leftCrop = (centerNorm - keepFraction / 2f).coerceIn(0f, totalCrop)
        val rightCrop = (totalCrop - leftCrop).coerceIn(0f, 0.45f)
        return leftCrop.coerceAtMost(0.45f) to rightCrop.coerceAtMost(0.45f)
    }

    internal fun luminanceHistogram(bmp: Bitmap): FloatArray {
        val bins = FloatArray(16)
        val w = bmp.width
        val h = bmp.height
        val total = (w * h).coerceAtLeast(1)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = bmp.getPixel(x, y)
                val lum = (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f
                val b = (lum * 15f).toInt().coerceIn(0, 15)
                bins[b] += 1f / total
            }
        }
        return bins
    }

    internal fun horizontalSaliencyCenter(bmp: Bitmap): Float {
        val w = bmp.width
        val h = bmp.height
        if (w < 3 || h < 2) return 0.5f
        var weightedSum = 0.0
        var weightTotal = 0.0
        for (y in 0 until h) {
            var prevLum = 0f
            for (x in 0 until w) {
                val p = bmp.getPixel(x, y)
                val lum = 0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)
                if (x > 0) {
                    val edge = abs(lum - prevLum).toDouble()
                    weightedSum += edge * (x.toDouble() / (w - 1))
                    weightTotal += edge
                }
                prevLum = lum
            }
        }
        return if (weightTotal > 1.0) (weightedSum / weightTotal).toFloat().coerceIn(0.2f, 0.8f) else 0.5f
    }
}
