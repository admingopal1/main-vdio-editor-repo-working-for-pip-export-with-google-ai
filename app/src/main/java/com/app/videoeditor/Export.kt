@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.effect.BitmapOverlay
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
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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

/** Creates a tiny 16x16 fully transparent PNG utility file. */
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

/**
 * Keyframe animation.
 * - Export (`forExport = true`): animates over `c.outputMs` from `t = 0` via Media3 Transformer timestamps.
 * - Live preview (`!forExport && liveAnimate && previewFrac < 0f`): animates over `c.trimmedMs` starting
 *   from [liveStartFrac] so resuming playback mid-clip never visually jumps back to t=0.
 * - Paused scrub preview (`previewFrac >= 0f`): freezes exact evaluated keyframe transform at [previewFrac].
 */
private fun kfEffects(
    c: Clip,
    previewFrac: Float,
    forExport: Boolean,
    liveAnimate: Boolean = false,
    liveStartFrac: Float = 0f
): List<Effect> {
    if (c.keyframes.isEmpty()) return emptyList()
    val kfs = c.keyframes.sortedBy { it.t }
    val out = mutableListOf<Effect>()
    if (forExport || (liveAnimate && previewFrac < 0f)) {
        val totalUs = if (forExport) {
            (c.outputMs * 1000L).coerceAtLeast(1L)
        } else {
            (c.trimmedMs * 1000L).coerceAtLeast(1L)
        }
        val startOffsetUs = if (forExport) 0L else (liveStartFrac.coerceIn(0f, 1f) * totalUs).toLong()
        val tb = TimeBase()
        out += object : MatrixTransformation {
            override fun getMatrix(presentationTimeUs: Long): Matrix {
                val f = ((startOffsetUs + tb.rel(presentationTimeUs)).toFloat() / totalUs).coerceIn(0f, 1f)
                return kfMatrix(c, KeyframeGraphEngine.evaluate(kfs, f))
            }
        }
        if (kfs.any { it.opacity != 1f }) {
            val tb2 = TimeBase()
            out += object : RgbMatrix {
                override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
                    val f = ((startOffsetUs + tb2.rel(presentationTimeUs)).toFloat() / totalUs).coerceIn(0f, 1f)
                    return diagMatrix(KeyframeGraphEngine.evaluate(kfs, f).opacity)
                }
            }
        }
    } else if (previewFrac >= 0f) {
        val k = KeyframeGraphEngine.evaluate(kfs, previewFrac)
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

    val isMatrixTransition = c.transitionMs > 0L && (
        c.transitionType == TransitionType.SlideLeft ||
            c.transitionType == TransitionType.ZoomBlur ||
            c.transitionType == TransitionType.WipeLeft ||
            c.transitionType == TransitionType.WipeUp ||
            c.transitionType == TransitionType.SpinIn ||
            c.transitionType == TransitionType.Reveal ||
            c.transitionType == TransitionType.GlitchCut ||
            c.transitionType == TransitionType.CircleMask
        )
    if (isMatrixTransition) {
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
                        TransitionType.WipeLeft -> {
                            m.postTranslate(-1.4f * eased, 0f)
                            m.postScale(1f - 0.35f * eased, 1f)
                        }
                        TransitionType.WipeUp -> {
                            m.postTranslate(0f, 1.5f * eased)
                            m.postScale(1f, 1f - 0.35f * eased)
                        }
                        TransitionType.SpinIn -> {
                            val a = frameAspect(c)
                            m.postScale(a, 1f)
                            m.postRotate(180f * eased)
                            m.postScale(1f / a, 1f)
                            val s = (1f - 0.7f * eased).coerceAtLeast(0.15f)
                            m.postScale(s, s)
                        }
                        TransitionType.Reveal -> {
                            val s = (1f - 0.85f * eased).coerceAtLeast(0.05f)
                            m.postScale(s, s)
                        }
                        TransitionType.GlitchCut -> {
                            val jitterX = sin(p * 48.0).toFloat() * 0.14f * p
                            val jitterY = sin(p * 31.0).toFloat() * 0.06f * p
                            val s = 1f + 0.22f * eased
                            m.postScale(s, s)
                            m.postTranslate(jitterX, jitterY)
                        }
                        TransitionType.CircleMask -> {
                            val s = (1f - 0.92f * eased).coerceAtLeast(0.04f)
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

/**
 * Renders a solid or gradient outer matte frame around letterboxed/pillarboxed video areas
 * when [CanvasBackground.mode] != [CanvasBackgroundMode.Black] and fill-crop is disabled.
 */
fun createCanvasBackgroundOverlay(
    clip: Clip,
    outputWidth: Int,
    outputHeight: Int,
    bg: CanvasBackground
): TextureOverlay? {
    if (bg.mode == CanvasBackgroundMode.Black) return null
    val w = outputWidth.coerceIn(64, 1920)
    val h = outputHeight.coerceIn(64, 1920)
    val outAspect = w.toFloat() / h.toFloat()
    val clipAspect = frameAspect(clip)
    if (kotlin.math.abs(outAspect - clipAspect) < 0.02f) return null

    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (bg.mode == CanvasBackgroundMode.Gradient) {
        canvas.drawColor(bg.primaryColor)
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            bg.primaryColor, bg.secondaryColor,
            Shader.TileMode.CLAMP
        )
    } else {
        paint.color = bg.primaryColor
    }
    canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)

    // Carve transparent window for the inner scaled video region
    val clearPaint = Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    }
    if (clipAspect > outAspect) {
        val innerH = (w / clipAspect).coerceIn(1f, h.toFloat())
        val top = (h - innerH) * 0.5f
        canvas.drawRect(0f, top, w.toFloat(), top + innerH, clearPaint)
    } else {
        val innerW = (h * clipAspect).coerceIn(1f, w.toFloat())
        val left = (w - innerW) * 0.5f
        canvas.drawRect(left, 0f, left + innerW, h.toFloat(), clearPaint)
    }
    return object : BitmapOverlay() {
        override fun getBitmap(presentationTimeUs: Long): Bitmap = bmp
        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
            OverlaySettings.Builder().setOverlayFrameAnchor(0f, 0f).setBackgroundFrameAnchor(0f, 0f).build()
        override fun release() {
            super.release()
            runCatching { if (!bmp.isRecycled) bmp.recycle() }
        }
    }
}

private fun textOverlays(ctx: Context, c: Clip, forExport: Boolean): List<TextureOverlay> =
    c.layers.filter { it.text.isNotBlank() }.map { layer ->
        createRichTextOverlay(ctx, c, layer, forExport)
    }

/**
 * Renders a single PiP video/photo frame into [targetBitmap] (reusable ARGB_8888 buffer)
 * using hardware-accelerated Canvas clipping/border/shadow and optional chroma key + blend pass.
 * Safe against recycled, null, or HARDWARE-config source bitmaps.
 */
fun renderStyledPipBitmapInto(
    sourceBitmap: Bitmap?,
    pip: PipClip,
    targetBitmap: Bitmap,
    reusablePixels: IntArray? = null
): Bitmap {
    val w = targetBitmap.width.coerceAtLeast(16)
    val h = targetBitmap.height.coerceAtLeast(16)
    targetBitmap.eraseColor(Color.TRANSPARENT)

    val canvas = Canvas(targetBitmap)
    val minSide = minOf(w, h).toFloat()
    val pad = if (pip.shadowEnabled) (minSide * 0.045f).coerceAtLeast(4f) else 1f
    val cardRect = RectF(pad, pad, (w - pad).coerceAtLeast(pad + 1f), (h - pad).coerceAtLeast(pad + 1f))
    val innerMin = minOf(cardRect.width(), cardRect.height()).coerceAtLeast(1f)
    val cornerPx = (innerMin * pip.cornerRadius.coerceIn(0f, 0.48f) * 0.5f)
        .coerceAtMost(minOf(cardRect.width(), cardRect.height()) * 0.5f)
    val borderPx = if (pip.borderWidth > 0.001f) (innerMin * pip.borderWidth).coerceIn(1.5f, innerMin * 0.15f) else 0f

    // 1. Optional soft drop shadow behind rounded card
    if (pip.shadowEnabled) {
        val shadowOffsetX = (minSide * 0.01f).coerceAtLeast(1.5f)
        val shadowOffsetY = (minSide * 0.02f).coerceAtLeast(2.5f)
        val shadowRect = RectF(cardRect).apply { offset(shadowOffsetX, shadowOffsetY) }
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 0, 0, 0)
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(shadowRect, cornerPx, cornerPx, shadowPaint)
    }

    // 2. Obtain a software-safe source bitmap (never crash on HARDWARE config or recycled bitmaps)
    var tempCopy: Bitmap? = null
    val safeSrc: Bitmap? = try {
        if (sourceBitmap != null && !sourceBitmap.isRecycled && sourceBitmap.width > 0 && sourceBitmap.height > 0) {
            if (Build.VERSION.SDK_INT >= 26 && sourceBitmap.config == Bitmap.Config.HARDWARE) {
                sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)?.also { tempCopy = it }
            } else {
                sourceBitmap
            }
        } else null
    } catch (_: Throwable) {
        null
    }

    // 3. Draw center-cropped video/photo frame with smooth anti-aliased rounded corners
    if (safeSrc != null && !safeSrc.isRecycled) {
        val srcW = safeSrc.width
        val srcH = safeSrc.height
        val dstAspect = cardRect.width() / cardRect.height().coerceAtLeast(1f)
        val srcAspect = srcW.toFloat() / srcH.toFloat().coerceAtLeast(1f)
        if (cornerPx > 0.5f) {
            val scale = if (srcAspect > dstAspect) {
                cardRect.height() / srcH.toFloat().coerceAtLeast(1f)
            } else {
                cardRect.width() / srcW.toFloat().coerceAtLeast(1f)
            }
            val dx = cardRect.left + (cardRect.width() - srcW * scale) * 0.5f
            val dy = cardRect.top + (cardRect.height() - srcH * scale) * 0.5f
            val shaderMatrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(safeSrc, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    setLocalMatrix(shaderMatrix)
                }
            }
            canvas.drawRoundRect(cardRect, cornerPx, cornerPx, shaderPaint)
        } else {
            val srcRect = if (srcAspect > dstAspect) {
                val cropW = (srcH * dstAspect).roundToInt().coerceIn(1, srcW)
                val left = (srcW - cropW) / 2
                android.graphics.Rect(left, 0, left + cropW, srcH)
            } else {
                val cropH = (srcW / dstAspect).roundToInt().coerceIn(1, srcH)
                val top = (srcH - cropH) / 2
                android.graphics.Rect(0, top, srcW, top + cropH)
            }
            val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(safeSrc, srcRect, cardRect, bmpPaint)
        }
    } else {
        val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 24, 28, 42)
        }
        if (cornerPx > 0.5f) {
            canvas.drawRoundRect(cardRect, cornerPx, cornerPx, fallbackPaint)
        } else {
            canvas.drawRect(cardRect, fallbackPaint)
        }
    }
    tempCopy?.let { runCatching { if (!it.isRecycled) it.recycle() } }

    // 4. Optional pixel pass ONLY when chroma key or non-Normal blend mode is enabled
    val needsPixelPass = pip.chromaKeyEnabled || pip.blendMode != BlendModeType.Normal
    if (needsPixelPass && safeSrc != null) {
        val count = w * h
        val pixels = if (reusablePixels != null && reusablePixels.size >= count) reusablePixels else IntArray(count)
        targetBitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        val kr = Color.red(pip.chromaKeyColor) / 255f
        val kg = Color.green(pip.chromaKeyColor) / 255f
        val kb = Color.blue(pip.chromaKeyColor) / 255f
        val chromaLow = (pip.chromaKeyTolerance - 0.08f).coerceAtLeast(0.01f)
        val chromaHigh = (pip.chromaKeyTolerance + 0.08f).coerceAtLeast(chromaLow + 0.02f)
        val chromaSpan = (chromaHigh - chromaLow).coerceAtLeast(0.01f)

        for (idx in 0 until count) {
            val c = pixels[idx]
            val origA = Color.alpha(c)
            if (origA == 0) continue
            var r = Color.red(c)
            var g = Color.green(c)
            var b = Color.blue(c)
            var a = origA / 255f

            if (pip.chromaKeyEnabled) {
                val dr = (r / 255f) - kr
                val dg = (g / 255f) - kg
                val db = (b / 255f) - kb
                val dist = sqrt(dr * dr + dg * dg + db * db)
                if (dist <= chromaLow) {
                    a = 0f
                } else if (dist < chromaHigh) {
                    val ct = ((dist - chromaLow) / chromaSpan).coerceIn(0f, 1f)
                    a *= ct * ct * (3f - 2f * ct)
                }
            }

            if (a > 0f) {
                when (pip.blendMode) {
                    BlendModeType.Normal -> {}
                    BlendModeType.Screen -> {
                        val lum = maxOf(r, maxOf(g, b)) / 255f
                        a *= lum
                        r = (r + (255 - r) * 0.25f).roundToInt().coerceIn(0, 255)
                        g = (g + (255 - g) * 0.25f).roundToInt().coerceIn(0, 255)
                        b = (b + (255 - b) * 0.25f).roundToInt().coerceIn(0, 255)
                    }
                    BlendModeType.Add -> {
                        val lum = ((r * 0.299f + g * 0.587f + b * 0.114f) / 255f).coerceIn(0f, 1f)
                        a *= (lum * 1.15f).coerceIn(0f, 1f)
                        r = (r * 1.25f).roundToInt().coerceIn(0, 255)
                        g = (g * 1.25f).roundToInt().coerceIn(0, 255)
                        b = (b * 1.25f).roundToInt().coerceIn(0, 255)
                    }
                    BlendModeType.Multiply -> {
                        val lum = (r * 0.299f + g * 0.587f + b * 0.114f) / 255f
                        a *= (1f - lum * 0.72f).coerceIn(0.12f, 1f)
                        r = (r * 0.78f).roundToInt().coerceIn(0, 255)
                        g = (g * 0.78f).roundToInt().coerceIn(0, 255)
                        b = (b * 0.78f).roundToInt().coerceIn(0, 255)
                    }
                    BlendModeType.Overlay -> {
                        val lum = (r * 0.299f + g * 0.587f + b * 0.114f) / 255f
                        val contrast = kotlin.math.abs(lum - 0.5f) * 2f
                        a *= (0.35f + 0.65f * contrast).coerceIn(0.2f, 1f)
                        r = (((r / 255f - 0.5f) * 1.35f + 0.5f) * 255f).roundToInt().coerceIn(0, 255)
                        g = (((g / 255f - 0.5f) * 1.35f + 0.5f) * 255f).roundToInt().coerceIn(0, 255)
                        b = (((b / 255f - 0.5f) * 1.35f + 0.5f) * 255f).roundToInt().coerceIn(0, 255)
                    }
                }
            }
            pixels[idx] = Color.argb((a * 255f).roundToInt().coerceIn(0, 255), r, g, b)
        }
        targetBitmap.setPixels(pixels, 0, w, 0, 0, w, h)
    }

    // 5. Crisp border stroke on top of rounded card
    if (borderPx > 0f) {
        val halfBorder = borderPx * 0.5f
        val borderRect = RectF(
            cardRect.left + halfBorder,
            cardRect.top + halfBorder,
            cardRect.right - halfBorder,
            cardRect.bottom - halfBorder
        )
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = pip.borderColor
            style = Paint.Style.STROKE
            strokeWidth = borderPx
        }
        canvas.drawRoundRect(borderRect, (cornerPx - halfBorder).coerceAtLeast(0f), (cornerPx - halfBorder).coerceAtLeast(0f), borderPaint)
    }

    return targetBitmap
}

/**
 * Convenience wrapper that allocates an ARGB_8888 bitmap of [bmpW] x [bmpH] and renders the styled PiP frame.
 */
fun renderStyledPipBitmap(
    sourceBitmap: Bitmap?,
    pip: PipClip,
    bmpW: Int,
    bmpH: Int
): Bitmap {
    val w = bmpW.coerceAtLeast(16)
    val h = bmpH.coerceAtLeast(16)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    return renderStyledPipBitmapInto(sourceBitmap, pip, out)
}

private fun decodePipStaticBitmap(ctx: Context, uri: Uri, maxDim: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (_: Throwable) {
        null
    }
}

/**
 * Direct GPU TextureOverlay (via BitmapOverlay) that composites a video or image [PipClip]
 * directly onto the main video sequence inside Media3's single-input [OverlayEffect].
 *
 * Uses double-buffered fixed-size ARGB_8888 bitmaps + reusable pixel scratch buffer + lazy
 * decoder open / proactive decoder release to guarantee zero per-frame allocations, zero OOMs,
 * and zero hardware codec starvation during export.
 */
fun createPipBitmapOverlay(
    ctx: Context,
    pip: PipClip,
    effectiveOffsetMs: Long,
    clipTimelineStartMs: Long,
    outputWidth: Int,
    outputHeight: Int,
    fps: Int = 30,
    fallbackBitmap: Bitmap? = null
): TextureOverlay {
    val pipAspect = (pip.width.toFloat() / pip.height.coerceAtLeast(1).toFloat()).coerceIn(0.35f, 2.5f)
    // Cap PiP overlay texture to 320px max side (even dimensions) for crisp PiP rendering with 2.25x lower RAM
    val maxPipDim = 320
    val bmpW: Int
    val bmpH: Int
    if (pipAspect >= 1f) {
        bmpW = maxPipDim
        bmpH = ((maxPipDim / pipAspect).roundToInt().coerceIn(64, maxPipDim)) and 0x7FFFFFFE
    } else {
        bmpH = maxPipDim
        bmpW = ((maxPipDim * pipAspect).roundToInt().coerceIn(64, maxPipDim)) and 0x7FFFFFFE
    }

    val effectivePip = if (pip.offsetMs == effectiveOffsetMs) pip else pip.copy(offsetMs = effectiveOffsetMs)
    val clipTimelineStartUs = clipTimelineStartMs * 1000L
    val pipStartUs = effectiveOffsetMs * 1000L
    val pipDurUs = (pip.outputMs * 1000L).coerceAtLeast(1L)
    val pipEndUs = pipStartUs + pipDurUs
    // Throttle PiP frame extraction to <= 15fps so MediaMetadataRetriever never stalls the GL thread or exhausts codecs
    val pipSampleFps = if (fps > 0) minOf(fps, 15).coerceAtLeast(10) else 15
    val frameBucketUs = (1_000_000L / pipSampleFps).coerceAtLeast(66_666L)
    val needsPixelScratch = effectivePip.chromaKeyEnabled || effectivePip.blendMode != BlendModeType.Normal

    return object : BitmapOverlay() {
        private var bgW = outputWidth.coerceAtLeast(1)
        private var bgH = outputHeight.coerceAtLeast(1)
        private var baseTs = -1L
        private var lastBucketIndex = Long.MIN_VALUE
        private var activeSlot = 0
        private var hasRenderedFrame = false
        private var currentlyTransparent = false
        private var slotA: Bitmap? = null
        private var slotB: Bitmap? = null
        private var pixelScratch: IntArray? = null
        private var retriever: MediaMetadataRetriever? = null
        private var retrieverInitialized = false
        private var retrieverClosedAfterEnd = false
        private var consecutiveFailures = 0
        private var useSyncOnly = false
        private var released = false

        private val staticPhotoBitmap: Bitmap by lazy {
            val raw = decodePipStaticBitmap(ctx, pip.uri, maxPipDim)
            val styled = renderStyledPipBitmap(raw ?: fallbackBitmap, effectivePip, bmpW, bmpH)
            if (raw != null && raw !== fallbackBitmap) runCatching { if (!raw.isRecycled) raw.recycle() }
            styled
        }

        private fun ensureSlots(): Pair<Bitmap, Bitmap> {
            val a = slotA?.takeIf { !it.isRecycled } ?: Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.TRANSPARENT)
                slotA = it
            }
            val b = slotB?.takeIf { !it.isRecycled } ?: Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.TRANSPARENT)
                slotB = it
            }
            if (needsPixelScratch && pixelScratch == null) {
                pixelScratch = IntArray(bmpW * bmpH)
            }
            return a to b
        }

        private fun returnTransparentSameSize(): Bitmap {
            val (a, b) = ensureSlots()
            if (!currentlyTransparent) {
                val target = if (activeSlot == 0) b else a
                target.eraseColor(Color.TRANSPARENT)
                activeSlot = if (activeSlot == 0) 1 else 0
                currentlyTransparent = true
                lastBucketIndex = Long.MIN_VALUE
            }
            return if (activeSlot == 0) a else b
        }

        private fun closeRetriever() {
            retriever?.let { r -> runCatching { r.release() } }
            retriever = null
        }

        private fun ensureRetriever(): MediaMetadataRetriever? {
            if (pip.isImage || released || retrieverClosedAfterEnd || consecutiveFailures >= 5) return null
            if (!retrieverInitialized) {
                retrieverInitialized = true
                val r = MediaMetadataRetriever()
                val opened = try {
                    r.setDataSource(ctx, pip.uri)
                    true
                } catch (_: Throwable) {
                    try {
                        ctx.contentResolver.openAssetFileDescriptor(pip.uri, "r")?.use { afd ->
                            if (afd.declaredLength >= 0L) {
                                r.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                            } else {
                                r.setDataSource(afd.fileDescriptor)
                            }
                            true
                        } ?: false
                    } catch (_: Throwable) {
                        false
                    }
                }
                retriever = if (opened) r else {
                    runCatching { r.release() }
                    null
                }
            }
            return retriever
        }

        private fun extractScaledVideoFrameAtUs(sourceTimeUs: Long): Bitmap? {
            val r = ensureRetriever() ?: return null
            val clampedUs = sourceTimeUs.coerceAtLeast(0L)
            val option = if (useSyncOnly) MediaMetadataRetriever.OPTION_CLOSEST_SYNC else MediaMetadataRetriever.OPTION_CLOSEST
            var frame: Bitmap? = try {
                if (Build.VERSION.SDK_INT >= 27) {
                    r.getScaledFrameAtTime(clampedUs, option, bmpW, bmpH)
                        ?: r.getScaledFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bmpW, bmpH)
                } else {
                    r.getFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } catch (_: Throwable) {
                useSyncOnly = true
                null
            }
            if (frame == null) {
                frame = try {
                    if (Build.VERSION.SDK_INT >= 27) {
                        r.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bmpW, bmpH)
                    } else {
                        r.getFrameAtTime(-1L)
                    }
                } catch (_: Throwable) {
                    null
                }
            }
            if (frame == null) {
                consecutiveFailures++
                if (consecutiveFailures >= 5) closeRetriever()
            } else {
                consecutiveFailures = 0
            }
            return frame
        }

        override fun configure(videoSize: Size) {
            super.configure(videoSize)
            if (videoSize.width > 0 && videoSize.height > 0) {
                bgW = videoSize.width
                bgH = videoSize.height
            }
        }

        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (pip.isImage) return staticPhotoBitmap
            if (released) return returnTransparentSameSize()
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relUs = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val timelineTimeUs = clipTimelineStartUs + relUs

            // Outside PiP active window: return same-dimension transparent bitmap without touching any decoder
            if (timelineTimeUs < pipStartUs) {
                return returnTransparentSameSize()
            }
            if (timelineTimeUs > pipEndUs) {
                if (!retrieverClosedAfterEnd && timelineTimeUs > pipEndUs + 250_000L) {
                    retrieverClosedAfterEnd = true
                    closeRetriever()
                }
                return returnTransparentSameSize()
            }

            val elapsedOutUs = (timelineTimeUs - pipStartUs).coerceIn(0L, pipDurUs)
            val sourceTimeUs = (pip.startMs * 1000L) + (elapsedOutUs * pip.speed).toLong()
            val bucketIdx = sourceTimeUs / frameBucketUs
            val (a, b) = ensureSlots()

            if (bucketIdx != lastBucketIndex || !hasRenderedFrame || currentlyTransparent) {
                lastBucketIndex = bucketIdx
                val raw = extractScaledVideoFrameAtUs(sourceTimeUs)
                // Always render into the INACTIVE double-buffer slot so Media3 sees a distinct Bitmap reference
                // with identical (bmpW x bmpH) dimensions and never encounters a recycled or resized texture.
                if (raw != null || !hasRenderedFrame || currentlyTransparent) {
                    val target = if (activeSlot == 0) b else a
                    try {
                        renderStyledPipBitmapInto(raw ?: fallbackBitmap, effectivePip, target, pixelScratch)
                        activeSlot = if (activeSlot == 0) 1 else 0
                        hasRenderedFrame = true
                        currentlyTransparent = false
                    } catch (_: Throwable) {
                        // Never allow any error on the GL thread to crash the app
                    } finally {
                        if (raw != null && raw !== fallbackBitmap) {
                            runCatching { if (!raw.isRecycled) raw.recycle() }
                        }
                    }
                }
            }
            return if (activeSlot == 0) a else b
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relUs = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val timelineTimeUs = clipTimelineStartUs + relUs
            val base = evaluatePipOverlaySettings(effectivePip, timelineTimeUs)
            if (base.alphaScale <= 0.001f) {
                return base
            }
            val userScale = base.scale.first
            val targetPipWPx = bgW * userScale
            val targetPipHPx = (targetPipWPx / pipAspect).coerceAtMost(bgH * userScale)
            val glScaleX = (targetPipWPx / bmpW.toFloat()).coerceAtLeast(0.01f)
            val glScaleY = (targetPipHPx / bmpH.toFloat()).coerceAtLeast(0.01f)

            return OverlaySettings.Builder()
                .setOverlayFrameAnchor(0f, 0f)
                .setBackgroundFrameAnchor(base.backgroundFrameAnchor.first, base.backgroundFrameAnchor.second)
                .setScale(glScaleX, glScaleY)
                .setRotationDegrees(base.rotationDegrees)
                .setAlphaScale(base.alphaScale)
                .build()
        }

        override fun release() {
            released = true
            runCatching { super.release() }
            closeRetriever()
            pixelScratch = null
            // Release references for GC without explicit recycle() to prevent any Media3 GL teardown race
            slotA = null
            slotB = null
        }
    }
}

/** Visual effects for one clip. Supports full parity for export and live animated preview. */
fun buildVideoEffects(
    ctx: Context,
    c: Clip,
    presentation: Presentation?,
    forExport: Boolean,
    fps: Int = 0,
    kfFrac: Float = -1f,
    pipClips: List<PipClip> = emptyList(),
    clipTimelineStartMs: Long = 0L,
    projectTotalMs: Long = c.outputMs,
    outputWidth: Int = c.width,
    outputHeight: Int = c.height,
    pipFallbacks: Map<Long, Bitmap> = emptyMap(),
    bypassGrading: Boolean = false,
    canvasBackground: CanvasBackground = CanvasBackground(),
    fillFrame: Boolean = false,
    liveAnimatePreview: Boolean = false,
    liveStartFrac: Float = 0f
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
    if (forExport || liveAnimatePreview) animEffect(c)?.let { l += it }
    l += kfEffects(c, kfFrac, forExport, liveAnimate = liveAnimatePreview, liveStartFrac = liveStartFrac)

    if (!bypassGrading) {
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
            exposure = c.exposure,
            whites = c.whites,
            blacks = c.blacks,
            vibrance = c.vibrance,
            tint = c.tint,
            gamma = c.gamma,
            grain = c.grain,
            colorFade = c.colorFade,
            redGain = c.redGain,
            greenGain = c.greenGain,
            blueGain = c.blueGain,
            shadowTintWarmth = c.shadowTintWarmth,
            highlightTintWarmth = c.highlightTintWarmth,
            chromaticAberration = c.chromaticAberration,
            pixelation = c.pixelation,
            glitch = c.glitch,
            lightLeak = c.lightLeak,
            posterize = c.posterize,
            vhs = c.vhs,
            motionBlur = c.motionBlur,
            chromaKeyEnabled = c.chromaKeyEnabled,
            chromaKeyColor = c.chromaKeyColor,
            chromaKeyTolerance = c.chromaKeyTolerance,
            maskShape = c.maskShape,
            maskFeather = c.maskFeather,
            maskInverted = c.maskInverted,
            maskExpansion = c.maskExpansion,
            lut = parsedLut,
            lutIntensity = c.lutIntensity
        )
        if (!glGrade.isNoOp(c.width, c.height)) {
            l += glGrade
        }
    }

    if (forExport || liveAnimatePreview) l += transitionAndFadeEffects(c)
    if (forExport && fps > 0) l += FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat())
    if (presentation != null) l += presentation

    val allOverlays = mutableListOf<TextureOverlay>()
    if (forExport && !fillFrame && canvasBackground.mode != CanvasBackgroundMode.Black) {
        createCanvasBackgroundOverlay(c, outputWidth, outputHeight, canvasBackground)?.let { allOverlays += it }
    }
    if (forExport && pipClips.isNotEmpty()) {
        val clipEndMs = clipTimelineStartMs + c.outputMs.coerceAtLeast(1L)
        val sortedPips = pipClips
            .filter { it.visible && it.outputMs > 0L }
            .sortedBy { it.zIndex }
        for (pip in sortedPips) {
            val effectiveOffsetMs = if (pip.offsetMs >= projectTotalMs) 0L else pip.offsetMs.coerceAtLeast(0L)
            val pipEndMs = effectiveOffsetMs + pip.outputMs
            // Only attach PiP overlay to main clips that actually overlap its timeline window
            if (effectiveOffsetMs >= clipEndMs || pipEndMs <= clipTimelineStartMs) continue
            allOverlays += createPipBitmapOverlay(
                ctx = ctx,
                pip = pip,
                effectiveOffsetMs = effectiveOffsetMs,
                clipTimelineStartMs = clipTimelineStartMs,
                outputWidth = outputWidth,
                outputHeight = outputHeight,
                fps = fps,
                fallbackBitmap = pipFallbacks[pip.id]
            )
        }
    }
    if (forExport) {
        allOverlays += textOverlays(ctx, c, forExport = true)
    }
    if (allOverlays.isNotEmpty()) {
        l += OverlayEffect(ImmutableList.copyOf<TextureOverlay>(allOverlays))
    }
    return l
}

/**
 * Safe PCM-16 Media3 [AudioProcessor] that scales audio gain and optionally normalizes any
 * 1..8 channel input layout into 2-channel stereo for reliable Media3 [Composition] mixing.
 * Unlike `ChannelMixingAudioProcessor` with default matrices, this never throws
 * `UnhandledAudioFormatException` on 3/4/5/7/8-channel phone or spatial audio tracks.
 */
class StereoGainAudioProcessor(
    private val volume: Float,
    private val forceStereo: Boolean = true
) : BaseAudioProcessor() {

    private val frameScratch = FloatArray(8)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT ||
            inputAudioFormat.channelCount !in 1..8 ||
            inputAudioFormat.sampleRate <= 0
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val outChannels = if (forceStereo) EXPORT_MIX_CHANNELS else inputAudioFormat.channelCount
        if (outChannels == inputAudioFormat.channelCount && abs(volume - 1f) < 0.001f) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            outChannels,
            C.ENCODING_PCM_16BIT
        )
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val inCh = inputAudioFormat.channelCount
        val outCh = outputAudioFormat.channelCount
        val remaining = inputBuffer.remaining()
        if (remaining <= 0 || inCh <= 0) return
        val frameCount = remaining / (inCh * 2)
        if (frameCount <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val outBuf = replaceOutputBuffer(frameCount * outCh * 2)
        val gain = volume.coerceIn(0f, 4f)
        for (f in 0 until frameCount) {
            for (ch in 0 until inCh) {
                frameScratch[ch] = inputBuffer.short / 32768f
            }
            if (outCh == EXPORT_MIX_CHANNELS) {
                val (l, r) = downmixFrameToStereo(frameScratch, inCh)
                val sl = (l * gain * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                val sr = (r * gain * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                outBuf.putShort(sl)
                outBuf.putShort(sr)
            } else {
                for (ch in 0 until outCh) {
                    val s = (frameScratch[ch] * gain * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    outBuf.putShort(s)
                }
            }
        }
        outBuf.flip()
    }
}

fun buildAudioProcessors(
    c: Clip,
    targetSampleRateHz: Int = 0,
    normalizeToStereo: Boolean = false
): List<AudioProcessor> {
    if (c.isImage || c.muted) return emptyList()
    val l = mutableListOf<AudioProcessor>()
    if (c.speed != 1f || targetSampleRateHz > 0) {
        l += SonicAudioProcessor().apply {
            if (c.speed != 1f) setSpeed(c.speed)
            if (targetSampleRateHz > 0) setOutputSampleRateHz(targetSampleRateHz)
        }
    }
    if (c.fadeInMs > 0L || c.fadeOutMs > 0L) {
        l += StudioAudioProcessor(
            totalDurationMs = c.outputMs,
            baseVolume = c.volume,
            fadeInMs = c.fadeInMs,
            fadeOutMs = c.fadeOutMs
        )
        if (normalizeToStereo) {
            l += StereoGainAudioProcessor(1f, forceStereo = true)
        }
    } else if (c.volume != 1f || normalizeToStereo) {
        l += StereoGainAudioProcessor(c.volume, forceStereo = normalizeToStereo)
    }
    return l
}

fun volumeProcessor(v: Float, forceStereo: Boolean = true): AudioProcessor =
    StereoGainAudioProcessor(volume = v, forceStereo = forceStereo)

/**
 * Evaluates a PiP track's active OverlaySettings at [presentationTimeUs] (timeline clock).
 * Exposed as public so unit tests can assert exact PiP position, scale, rotation,
 * keyframe interpolation, and visibility windows.
 */
fun evaluatePipOverlaySettings(pip: PipClip, presentationTimeUs: Long): OverlaySettings {
    val eval = KeyframeGraphEngine.evaluatePipTransform(
        pip = pip,
        timelineMs = presentationTimeUs / 1000L,
        allowSelectedPreviewWhenOutsideWindow = false
    )
    if (!eval.visible) {
        return OverlaySettings.Builder()
            .setAlphaScale(0f)
            .setScale(0.001f, 0.001f)
            .build()
    }
    return OverlaySettings.Builder()
        .setOverlayFrameAnchor(0f, 0f)
        .setBackgroundFrameAnchor(eval.x, eval.y)
        .setScale(eval.scale, eval.scale)
        .setRotationDegrees(eval.rotation)
        .setAlphaScale(eval.opacity)
        .build()
}

fun hasAudioTrack(ctx: Context, uri: Uri): Boolean {
    val r = MediaMetadataRetriever()
    val metaHasAudio = try {
        val opened = try {
            r.setDataSource(ctx, uri)
            true
        } catch (_: Exception) {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                r.setDataSource(pfd.fileDescriptor)
                true
            } ?: false
        }
        if (opened) {
            val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            hasAudio?.equals("yes", ignoreCase = true) == true || hasAudio == "1"
        } else {
            false
        }
    } catch (_: Exception) {
        false
    } finally {
        runCatching { r.release() }
    }
    if (metaHasAudio) return true

    val ex = android.media.MediaExtractor()
    var pfd: android.os.ParcelFileDescriptor? = null
    return try {
        try {
            ex.setDataSource(ctx, uri, null)
        } catch (_: Exception) {
            pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return false
            ex.setDataSource(pfd.fileDescriptor)
        }
        var found = false
        for (i in 0 until ex.trackCount) {
            val mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                found = true
                break
            }
        }
        found
    } catch (_: Exception) {
        false
    } finally {
        runCatching { ex.release() }
        runCatching { pfd?.close() }
    }
}

/**
 * Returns true when a project requires zero visual effects, overlays, scaling, or multi-track
 * audio mixing so Media3 Transformer can perform fast clean-cut stream-copy transmuxing.
 */
fun canLosslessTransmux(
    clips: List<Clip>,
    pipClips: List<PipClip>,
    tracks: List<AudioTrack>,
    aspect: Aspect,
    fill: Boolean,
    fps: Int,
    canvasBackground: CanvasBackground = CanvasBackground()
): Boolean {
    if (clips.size != 1 || pipClips.isNotEmpty() || tracks.isNotEmpty()) return false
    if (aspect != Aspect.Original || fill || fps > 0 || canvasBackground.mode != CanvasBackgroundMode.Black) return false
    val c = clips.first()
    if (c.isImage || c.speed != 1f || c.muted || c.volume != 1f) return false
    if (c.rotation != 0 || c.flipH || c.flipV || c.zoom != 1f) return false
    if (c.cropL > 0f || c.cropR > 0f || c.cropT > 0f || c.cropB > 0f) return false
    if (c.filter != Filter.None || c.anim != Anim.None || c.transitionType != TransitionType.None) return false
    if (c.fadeInMs > 0L || c.fadeOutMs > 0L || c.layers.isNotEmpty() || c.keyframes.isNotEmpty()) return false
    val gradeNoOp = CinematicGradeGlEffect(
        blur = c.blur, sharpen = c.sharpen, glow = c.glow, vignette = c.vignette,
        shadows = c.shadows, highlights = c.highlights, exposure = c.exposure,
        whites = c.whites, blacks = c.blacks, vibrance = c.vibrance, tint = c.tint,
        gamma = c.gamma, grain = c.grain, colorFade = c.colorFade,
        redGain = c.redGain, greenGain = c.greenGain, blueGain = c.blueGain,
        shadowTintWarmth = c.shadowTintWarmth, highlightTintWarmth = c.highlightTintWarmth,
        chromaticAberration = c.chromaticAberration, pixelation = c.pixelation,
        glitch = c.glitch, lightLeak = c.lightLeak, posterize = c.posterize,
        vhs = c.vhs, motionBlur = c.motionBlur,
        chromaKeyEnabled = c.chromaKeyEnabled, maskShape = c.maskShape,
        lut = c.lutPath?.let { Lut3D("check", 2, FloatArray(24)) }
    ).isNoOp(c.width, c.height)
    return gradeNoOp && c.brightness == 0f && c.contrast == 0f && c.saturation == 0f && c.warmth == 0f && c.hue == 0f
}

/**
 * Builds the complete Media3 Composition for export:
 * - Composites all active Picture-in-Picture (PiP) video and photo overlays directly onto the
 *   main video sequence via [createPipBitmapOverlay] inside [OverlayEffect], guaranteeing that
 *   PiP tracks render reliably in the final exported MP4 across all devices and color spaces.
 * - Mixes unmuted PiP video audio tracks and independent Audio Studio tracks with fades, EQ,
 *   ducking, noise reduction, voice enhancement, stereo pan, echo, pitch/speed, and volume automation.
 */
fun buildComposition(
    ctx: Context,
    clips: List<Clip>,
    presentation: Presentation,
    outputWidth: Int,
    outputHeight: Int,
    tracks: List<AudioTrack>,
    pipClips: List<PipClip> = emptyList(),
    fps: Int = 0,
    pipFallbacks: Map<Long, Bitmap> = emptyMap(),
    canvasBackground: CanvasBackground = CanvasBackground(),
    fillFrame: Boolean = false,
    includePipAudio: Boolean = true,
    preExtractedPipAudio: Map<Long, File> = emptyMap()
): Composition {
    val totalMs = clips.sumOf { it.outputMs }.coerceAtLeast(100L)
    val activePips = pipClips
        .filter { it.visible && it.outputMs > 0L }
        .sortedBy { it.zIndex }

    val anySolo = tracks.any { it.solo && !it.muted }
    val activeTracks = tracks.filter { !it.muted && (!anySolo || it.solo) }

    val activeAudioPips = if (includePipAudio) {
        activePips.filter { pip ->
            if (pip.isImage || pip.muted || pip.volume <= 0.001f) return@filter false
            val wav = preExtractedPipAudio[pip.id]
            (wav != null && wav.exists() && wav.length() > 44L) || hasAudioTrack(ctx, pip.uri)
        }
    } else emptyList()

    val hasMultiTrackAudio = activeAudioPips.isNotEmpty() || activeTracks.isNotEmpty()
    val targetSampleRateHz = if (hasMultiTrackAudio) EXPORT_MIX_SAMPLE_RATE_HZ else 0

    val transmuxOnly = canLosslessTransmux(clips, activePips, tracks, Aspect.Original, fillFrame, fps, canvasBackground) &&
        clips.firstOrNull()?.let { it.width == outputWidth && it.height == outputHeight } == true

    var clipStartCursorMs = 0L
    val mainItems = clips.map { c ->
        val thisClipStartMs = clipStartCursorMs
        clipStartCursorMs += c.outputMs
        val builder = if (c.isImage) {
            EditedMediaItem.Builder(MediaItem.fromUri(c.uri))
                .setDurationUs(c.trimmedMs.coerceAtLeast(100L) * 1000L)
                .setFrameRate(if (fps > 0) fps else 30)
                .setRemoveAudio(true)
        } else {
            val safeStart = c.startMs.coerceAtLeast(0L)
            val safeEnd = c.endMs.coerceAtLeast(safeStart + 100L)
            val mi = MediaItem.Builder()
                .setUri(c.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(safeStart)
                        .setEndPositionMs(safeEnd)
                        .build()
                ).build()
            EditedMediaItem.Builder(mi).setRemoveAudio(c.muted)
        }
        val videoEffects = if (transmuxOnly) emptyList() else buildVideoEffects(
            ctx = ctx,
            c = c,
            presentation = presentation,
            forExport = true,
            fps = fps,
            pipClips = activePips,
            clipTimelineStartMs = thisClipStartMs,
            projectTotalMs = totalMs,
            outputWidth = outputWidth,
            outputHeight = outputHeight,
            pipFallbacks = pipFallbacks,
            canvasBackground = canvasBackground,
            fillFrame = fillFrame
        )
        val audioProcs = buildAudioProcessors(
            c = c,
            targetSampleRateHz = targetSampleRateHz,
            normalizeToStereo = hasMultiTrackAudio
        )
        builder.setEffects(Effects(audioProcs, videoEffects)).build()
    }
    val mainSequence = EditedMediaItemSequence(mainItems)
    val sequences = mutableListOf<EditedMediaItemSequence>(mainSequence)

    // Mix audio from any unmuted video PiP track that contains an audio stream.
    // Prefer pre-extracted 44.1 kHz stereo WAV files (no dual-reader URI locks and no mid-sequence
    // sample-rate switching); fall back to normalized direct PiP audio decoding if unavailable.
    if (includePipAudio) {
        for (pip in activeAudioPips) {
            runCatching {
                val effectiveOffsetMs = if (pip.offsetMs >= totalMs) 0L else pip.offsetMs.coerceAtLeast(0L)
                val maxAllowedMs = (totalMs - effectiveOffsetMs).coerceAtLeast(100L)
                val safeStartMs = pip.startMs.coerceIn(0L, (pip.durationMs - 100L).coerceAtLeast(0L))
                val sourceCeiling = if (pip.durationMs > 0L) minOf(pip.endMs, pip.durationMs) else pip.endMs
                val clampedEndMs = minOf(sourceCeiling, safeStartMs + (maxAllowedMs * pip.speed).toLong())
                if (clampedEndMs <= safeStartMs + 50L) return@runCatching

                val preExtractedWav = preExtractedPipAudio[pip.id]
                if (preExtractedWav != null && preExtractedWav.exists() && preExtractedWav.length() > 44L) {
                    val pipAudioItems = mutableListOf<EditedMediaItem>()
                    val hasSpeedChange = abs(pip.speed - 1f) >= 0.001f
                    if (hasSpeedChange && effectiveOffsetMs > 0L) {
                        pipAudioItems += buildSilenceEditedMediaItems(ctx, effectiveOffsetMs)
                    }
                    val wavProcs = if (hasSpeedChange) {
                        listOf(
                            SonicAudioProcessor().apply {
                                setSpeed(pip.speed)
                                setOutputSampleRateHz(EXPORT_MIX_SAMPLE_RATE_HZ)
                            }
                        )
                    } else {
                        emptyList()
                    }
                    pipAudioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(preExtractedWav)))
                        .setRemoveVideo(true)
                        .setEffects(Effects(wavProcs, emptyList()))
                        .build()
                    sequences += EditedMediaItemSequence(pipAudioItems)
                } else {
                    val pipAudioItems = mutableListOf<EditedMediaItem>()
                    if (effectiveOffsetMs > 0L) {
                        pipAudioItems += buildSilenceEditedMediaItems(ctx, effectiveOffsetMs)
                    }
                    val pipAudioProcs = mutableListOf<AudioProcessor>()
                    pipAudioProcs += SonicAudioProcessor().apply {
                        if (pip.speed != 1f) setSpeed(pip.speed)
                        setOutputSampleRateHz(EXPORT_MIX_SAMPLE_RATE_HZ)
                    }
                    pipAudioProcs += StereoGainAudioProcessor(pip.volume, forceStereo = true)

                    val mi = MediaItem.Builder()
                        .setUri(pip.uri)
                        .setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(safeStartMs)
                                .setEndPositionMs(clampedEndMs)
                                .build()
                        ).build()
                    pipAudioItems += EditedMediaItem.Builder(mi)
                        .setRemoveVideo(true)
                        .setEffects(Effects(pipAudioProcs, emptyList()))
                        .build()
                    sequences += EditedMediaItemSequence(pipAudioItems)
                }
            }
        }
    }

    // Collect voiceover windows for automatic audio ducking on music tracks
    val duckWindows = activeTracks
        .filter { it.isVoiceover }
        .map { vo ->
            val effectiveOff = (vo.offsetMs + vo.delayMs).coerceAtLeast(0L)
            val len = if (vo.durationMs > 0L) vo.durationMs else totalMs
            DuckWindow(effectiveOff, (effectiveOff + len).coerceAtMost(totalMs))
        }

    var loopUsed = false
    for (t in activeTracks) {
        val effectiveOffsetMs = (t.offsetMs + t.delayMs).coerceAtLeast(0L)
        if (effectiveOffsetMs >= totalMs) continue
        val audioItems = mutableListOf<EditedMediaItem>()
        if (effectiveOffsetMs > 0L) {
            audioItems += buildSilenceEditedMediaItems(ctx, effectiveOffsetMs)
        }
        val loop = t.loop && effectiveOffsetMs == 0L && !loopUsed
        if (loop) loopUsed = true

        val availableWindow = (totalMs - effectiveOffsetMs).coerceAtLeast(100L)
        val explicitEnd = if (t.trimEndMs > t.trimStartMs) minOf(t.trimEndMs, t.trimStartMs + (availableWindow * t.speed).toLong())
        else t.trimStartMs + (availableWindow * t.speed).toLong()
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(t.trimStartMs)
        if (!loop) clipping.setEndPositionMs(explicitEnd)
        val mi = MediaItem.Builder().setUri(t.uri).setClippingConfiguration(clipping.build()).build()

        val trackDurMs = if (loop) totalMs else ((explicitEnd - t.trimStartMs) / t.speed.coerceAtLeast(0.25f)).toLong().coerceAtLeast(100L)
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
            volumePoints = t.volumePoints,
            pan = t.pan,
            echoAmount = t.echoAmount,
            compressorAmount = t.compressorAmount,
            reverbAmount = t.reverbAmount
        )
        val procs = mutableListOf<AudioProcessor>()
        if (t.speed != 1f || t.pitch != 1f || targetSampleRateHz > 0) {
            procs += SonicAudioProcessor().apply {
                if (t.speed != 1f) setSpeed(t.speed)
                if (t.pitch != 1f) setPitch(t.pitch)
                if (targetSampleRateHz > 0) setOutputSampleRateHz(targetSampleRateHz)
            }
        }
        when {
            !studioProc.isNoOp() -> {
                procs += studioProc
                if (hasMultiTrackAudio) procs += StereoGainAudioProcessor(1f, forceStereo = true)
            }
            t.volume != 1f || hasMultiTrackAudio -> {
                procs += StereoGainAudioProcessor(t.volume, forceStereo = hasMultiTrackAudio)
            }
        }
        audioItems += EditedMediaItem.Builder(mi)
            .setRemoveVideo(true)
            .setEffects(Effects(procs, emptyList()))
            .build()
        sequences += EditedMediaItemSequence(audioItems, loop)
    }

    return Composition.Builder(sequences)
        .experimentalSetForceAudioTrack(true)
        .build()
}

/**
 * Delegating Media3 [Codec.EncoderFactory] that applies the user-selected AAC audio bitrate
 * ([audioBitrateBps]) when configuring audio encoders while preserving all video encoder
 * fallback behavior of the underlying [delegate].
 */
class AudioBitrateEncoderFactory(
    private val delegate: Codec.EncoderFactory,
    private val audioBitrateBps: Int
) : Codec.EncoderFactory {
    override fun createForAudioEncoding(format: Format): Codec {
        val targetBitrate = audioBitrateBps.coerceIn(64_000, 320_000)
        val requested = format.buildUpon()
            .setAverageBitrate(targetBitrate)
            .setPeakBitrate(targetBitrate)
            .build()
        return delegate.createForAudioEncoding(requested)
    }

    override fun createForVideoEncoding(format: Format): Codec =
        delegate.createForVideoEncoding(format)

    override fun audioNeedsEncoding(): Boolean = true

    override fun videoNeedsEncoding(): Boolean = delegate.videoNeedsEncoding()
}

/**
 * Determines whether the exported MP4 is expected to contain an audio track based on active
 * Audio Studio tracks, unmuted video clips with audio streams, and unmuted video PiPs.
 */
fun hasExpectedExportAudio(
    ctx: Context,
    clips: List<Clip>,
    pipClips: List<PipClip>,
    tracks: List<AudioTrack>,
    includePipAudio: Boolean,
    preExtractedPipAudio: Map<Long, File> = emptyMap()
): Boolean {
    val anySolo = tracks.any { it.solo && !it.muted }
    val activeTracks = tracks.filter { !it.muted && (!anySolo || it.solo) }
    if (activeTracks.isNotEmpty()) return true
    if (clips.any { !it.isImage && !it.muted && it.volume > 0.001f && hasAudioTrack(ctx, it.uri) }) return true
    if (includePipAudio) {
        if (preExtractedPipAudio.values.any { it.exists() && it.length() > 44L }) return true
        if (pipClips.any { !it.isImage && it.visible && !it.muted && it.volume > 0.001f && hasAudioTrack(ctx, it.uri) }) return true
    }
    return false
}


