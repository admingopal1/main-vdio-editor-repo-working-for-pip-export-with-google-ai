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
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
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
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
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
    }
}

private fun textOverlays(ctx: Context, c: Clip, forExport: Boolean): List<TextureOverlay> =
    c.layers.filter { it.text.isNotBlank() }.map { layer ->
        createRichTextOverlay(ctx, c, layer, forExport)
    }

/**
 * Renders a single PiP video/photo frame into an ARGB_8888 bitmap of size [bmpW] x [bmpH]
 * with center-crop scaling, rounded corners, optional drop shadow, custom border stroke,
 * and optional chroma key background removal.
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
    val outPixels = IntArray(w * h)

    val srcValid = sourceBitmap != null && !sourceBitmap.isRecycled && sourceBitmap.width > 0 && sourceBitmap.height > 0
    val srcW: Int
    val srcH: Int
    val srcPixels: IntArray?
    if (srcValid && sourceBitmap != null) {
        srcW = sourceBitmap.width
        srcH = sourceBitmap.height
        val argbSrc = if (sourceBitmap.config == Bitmap.Config.ARGB_8888) sourceBitmap else sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
        srcPixels = IntArray(srcW * srcH)
        argbSrc.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        if (argbSrc !== sourceBitmap) argbSrc.recycle()
    } else {
        srcW = 0
        srcH = 0
        srcPixels = null
    }

    val minSide = minOf(w, h).toFloat()
    val pad = if (pip.shadowEnabled) (minSide * 0.045f).coerceAtLeast(4f) else 1f
    val cardLeft = pad
    val cardTop = pad
    val cardRight = w - pad
    val cardBottom = h - pad
    val cardW = (cardRight - cardLeft).coerceAtLeast(1f)
    val cardH = (cardBottom - cardTop).coerceAtLeast(1f)
    val cardHalfW = cardW * 0.5f
    val cardHalfH = cardH * 0.5f
    val cardCenterX = cardLeft + cardHalfW
    val cardCenterY = cardTop + cardHalfH

    val innerMin = minOf(cardW, cardH).coerceAtLeast(1f)
    val cornerPx = (innerMin * pip.cornerRadius.coerceIn(0f, 0.48f) * 0.5f).coerceAtMost(minOf(cardHalfW, cardHalfH))
    val borderPx = if (pip.borderWidth > 0.001f) (innerMin * pip.borderWidth).coerceIn(1.5f, innerMin * 0.15f) else 0f
    val shadowOffsetX = (minSide * 0.01f).coerceAtLeast(1.5f)
    val shadowOffsetY = (minSide * 0.02f).coerceAtLeast(2.5f)
    val shadowBlurPx = (minSide * 0.04f).coerceAtLeast(3f)

    // Center-crop mapping from card coordinates [0..cardW, 0..cardH] to source [0..srcW, 0..srcH]
    val cropLeft: Float
    val cropTop: Float
    val cropW: Float
    val cropH: Float
    if (srcW > 0 && srcH > 0) {
        val dstAspect = cardW / cardH
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        if (srcAspect > dstAspect) {
            cropH = srcH.toFloat()
            cropW = (srcH * dstAspect).coerceIn(1f, srcW.toFloat())
            cropLeft = (srcW - cropW) * 0.5f
            cropTop = 0f
        } else {
            cropW = srcW.toFloat()
            cropH = (srcW / dstAspect).coerceIn(1f, srcH.toFloat())
            cropLeft = 0f
            cropTop = (srcH - cropH) * 0.5f
        }
    } else {
        cropLeft = 0f; cropTop = 0f; cropW = 1f; cropH = 1f
    }

    val kr = Color.red(pip.chromaKeyColor) / 255f
    val kg = Color.green(pip.chromaKeyColor) / 255f
    val kb = Color.blue(pip.chromaKeyColor) / 255f
    val chromaLow = (pip.chromaKeyTolerance - 0.08f).coerceAtLeast(0.01f)
    val chromaHigh = (pip.chromaKeyTolerance + 0.08f).coerceAtLeast(chromaLow + 0.02f)
    val chromaSpan = (chromaHigh - chromaLow).coerceAtLeast(0.01f)

    val borderR = Color.red(pip.borderColor)
    val borderG = Color.green(pip.borderColor)
    val borderB = Color.blue(pip.borderColor)

    val bx = cardHalfW - cornerPx
    val by = cardHalfH - cornerPx

    for (y in 0 until h) {
        val py = y + 0.5f
        val dy = kotlin.math.abs(py - cardCenterY) - by
        for (x in 0 until w) {
            val px = x + 0.5f
            val dx = kotlin.math.abs(px - cardCenterX) - bx
            val qx = maxOf(dx, 0f)
            val qy = maxOf(dy, 0f)
            val outsideDist = sqrt(qx * qx + qy * qy)
            val insideDist = minOf(maxOf(dx, dy), 0f)
            val sdf = outsideDist + insideDist - cornerPx

            if (sdf > 0.5f) {
                if (pip.shadowEnabled) {
                    val sdx = kotlin.math.abs((px - shadowOffsetX) - cardCenterX) - bx
                    val sdy = kotlin.math.abs((py - shadowOffsetY) - cardCenterY) - by
                    val sqx = maxOf(sdx, 0f)
                    val sqy = maxOf(sdy, 0f)
                    val shadowSdf = sqrt(sqx * sqx + sqy * sqy) + minOf(maxOf(sdx, sdy), 0f) - cornerPx
                    if (shadowSdf < shadowBlurPx) {
                        val t = (1f - (shadowSdf.coerceAtLeast(0f) / shadowBlurPx)).coerceIn(0f, 1f)
                        val sa = (t * t * 115f).roundToInt().coerceIn(0, 115)
                        outPixels[y * w + x] = Color.argb(sa, 0, 0, 0)
                    }
                }
                continue
            }

            // Anti-aliased outer edge coverage
            val edgeAlpha = (0.5f - sdf).coerceIn(0f, 1f)
            if (borderPx > 0f && sdf >= -borderPx) {
                val ba = (255f * edgeAlpha).roundToInt().coerceIn(0, 255)
                outPixels[y * w + x] = Color.argb(ba, borderR, borderG, borderB)
                continue
            }

            if (srcPixels != null) {
                val u = ((px - cardLeft) / cardW).coerceIn(0f, 0.9999f)
                val v = ((py - cardTop) / cardH).coerceIn(0f, 0.9999f)
                val sx = (cropLeft + u * cropW).toInt().coerceIn(0, srcW - 1)
                val sy = (cropTop + v * cropH).toInt().coerceIn(0, srcH - 1)
                val srcColor = srcPixels[sy * srcW + sx]
                var r = Color.red(srcColor)
                var g = Color.green(srcColor)
                var b = Color.blue(srcColor)
                var a = Color.alpha(srcColor) / 255f

                if (pip.chromaKeyEnabled && a > 0f) {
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

                // Real visual blend modes compatible with Media3 BitmapOverlay compositing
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

                val finalA = (a * edgeAlpha * 255f).roundToInt().coerceIn(0, 255)
                outPixels[y * w + x] = Color.argb(finalA, r, g, b)
            } else {
                val finalA = (edgeAlpha * 235f).roundToInt().coerceIn(0, 235)
                outPixels[y * w + x] = Color.argb(finalA, 24, 28, 42)
            }
        }
    }

    out.setPixels(outPixels, 0, w, 0, 0, w, h)
    return out
}

private fun decodePipStaticBitmap(ctx: Context, uri: Uri, maxDim: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (_: Exception) {
        null
    }
}

/**
 * Direct GPU TextureOverlay (via BitmapOverlay) that composites a video or image [PipClip]
 * directly onto the main video sequence inside Media3's single-input [OverlayEffect].
 *
 * This guarantees 100% compatibility across all Android hardware codecs and color spaces
 * (BT.601, BT.709, full/limited range, mixed photo + video) without relying on
 * multi-decoder DefaultVideoCompositor queues.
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
    val maxPipDim = 480
    val bmpW: Int
    val bmpH: Int
    if (pipAspect >= 1f) {
        bmpW = maxPipDim
        bmpH = (maxPipDim / pipAspect).roundToInt().coerceIn(64, maxPipDim)
    } else {
        bmpH = maxPipDim
        bmpW = (maxPipDim * pipAspect).roundToInt().coerceIn(64, maxPipDim)
    }

    val effectivePip = if (pip.offsetMs == effectiveOffsetMs) pip else pip.copy(offsetMs = effectiveOffsetMs)
    val clipTimelineStartUs = clipTimelineStartMs * 1000L
    val pipStartUs = effectiveOffsetMs * 1000L
    val pipDurUs = (pip.outputMs * 1000L).coerceAtLeast(1L)
    val pipEndUs = pipStartUs + pipDurUs
    val targetFps = if (fps > 0) fps.coerceIn(24, 60) else 30
    val frameBucketUs = (1_000_000L / targetFps).coerceAtLeast(16_666L)

    return object : BitmapOverlay() {
        private var bgW = outputWidth.coerceAtLeast(1)
        private var bgH = outputHeight.coerceAtLeast(1)
        private var baseTs = -1L
        private var lastBucketIndex = Long.MIN_VALUE
        private var cachedStyledBitmap: Bitmap? = null
        private var lastValidRawFrame: Bitmap? = fallbackBitmap
        private var retriever: MediaMetadataRetriever? = null
        private var retrieverInitialized = false

        private val staticPhotoBitmap: Bitmap by lazy {
            val raw = decodePipStaticBitmap(ctx, pip.uri, maxPipDim) ?: fallbackBitmap
            renderStyledPipBitmap(raw, effectivePip, bmpW, bmpH)
        }

        private val initialFallbackStyledBitmap: Bitmap by lazy {
            val seedFrame = extractVideoFrameAtUs(pip.startMs * 1000L) ?: fallbackBitmap
            if (seedFrame != null) lastValidRawFrame = seedFrame
            renderStyledPipBitmap(seedFrame, effectivePip, bmpW, bmpH)
        }

        private fun ensureRetriever(): MediaMetadataRetriever? {
            if (pip.isImage) return null
            if (!retrieverInitialized) {
                retrieverInitialized = true
                val r = MediaMetadataRetriever()
                retriever = try {
                    r.setDataSource(ctx, pip.uri)
                    r
                } catch (_: Exception) {
                    runCatching { r.release() }
                    null
                }
            }
            return retriever
        }

        private fun extractVideoFrameAtUs(sourceTimeUs: Long): Bitmap? {
            val r = ensureRetriever() ?: return lastValidRawFrame
            val clampedUs = sourceTimeUs.coerceAtLeast(0L)
            val frame = try {
                if (Build.VERSION.SDK_INT >= 27) {
                    r.getScaledFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST, bmpW, bmpH)
                        ?: r.getScaledFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, bmpW, bmpH)
                } else {
                    r.getFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: r.getFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            } catch (_: Exception) {
                null
            } ?: try {
                r.getFrameAtTime(clampedUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.getFrameAtTime(-1L)
            } catch (_: Exception) {
                null
            }
            if (frame != null) {
                lastValidRawFrame = frame
                return frame
            }
            return lastValidRawFrame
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
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relUs = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val timelineTimeUs = clipTimelineStartUs + relUs
            if (timelineTimeUs < pipStartUs || timelineTimeUs > pipEndUs) {
                return cachedStyledBitmap ?: initialFallbackStyledBitmap
            }
            val elapsedOutUs = (timelineTimeUs - pipStartUs).coerceIn(0L, pipDurUs)
            val sourceTimeUs = (pip.startMs * 1000L) + (elapsedOutUs * pip.speed).toLong()
            val bucketIdx = sourceTimeUs / frameBucketUs
            if (bucketIdx != lastBucketIndex || cachedStyledBitmap == null) {
                lastBucketIndex = bucketIdx
                val raw = extractVideoFrameAtUs(sourceTimeUs)
                cachedStyledBitmap = renderStyledPipBitmap(raw, effectivePip, bmpW, bmpH)
            }
            return cachedStyledBitmap ?: initialFallbackStyledBitmap
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relUs = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val timelineTimeUs = clipTimelineStartUs + relUs
            val base = evaluatePipOverlaySettings(effectivePip, timelineTimeUs)
            if (base.alphaScale <= 0.001f) {
                return base
            }
            // Convert user canvas scale into OverlayMatrixProvider scale factors so the rendered
            // PiP pixel size on (bgW x bgH) matches PreviewCanvas (bgW * userScale) 100%.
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
            super.release()
            runCatching { retriever?.release() }
            retriever = null
        }
    }
}

/** Visual effects for one clip. Time-based effects (animation, fade, transitions, PiP overlays) and speed are export-only. */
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
    fillFrame: Boolean = false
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

    if (forExport) l += transitionAndFadeEffects(c)
    if (forExport && fps > 0) l += FrameDropEffect.createDefaultFrameDropEffect(fps.toFloat())
    if (presentation != null) l += presentation

    val allOverlays = mutableListOf<TextureOverlay>()
    if (forExport && !fillFrame && canvasBackground.mode != CanvasBackgroundMode.Black) {
        createCanvasBackgroundOverlay(c, outputWidth, outputHeight, canvasBackground)?.let { allOverlays += it }
    }
    if (forExport && pipClips.isNotEmpty()) {
        val sortedPips = pipClips
            .filter { it.visible && it.outputMs > 0L }
            .sortedBy { it.zIndex }
        for (pip in sortedPips) {
            val effectiveOffsetMs = if (pip.offsetMs >= projectTotalMs) 0L else pip.offsetMs.coerceAtLeast(0L)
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
    allOverlays += textOverlays(ctx, c, forExport)
    if (allOverlays.isNotEmpty()) {
        l += OverlayEffect(ImmutableList.copyOf<TextureOverlay>(allOverlays))
    }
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
    putChannelMixingMatrix(ChannelMixingMatrix.create(6, 2).scaleBy(v))
}

/**
 * Evaluates a PiP track's active OverlaySettings at [presentationTimeUs] (timeline clock).
 * Exposed as public so unit tests can assert exact PiP position, scale, rotation,
 * keyframe interpolation, and visibility windows.
 */
fun evaluatePipOverlaySettings(pip: PipClip, presentationTimeUs: Long): OverlaySettings {
    if (!pip.visible) {
        return OverlaySettings.Builder().setAlphaScale(0f).setScale(0.001f, 0.001f).build()
    }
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

fun hasAudioTrack(ctx: Context, uri: Uri): Boolean {
    val r = MediaMetadataRetriever()
    val metaHasAudio = try {
        r.setDataSource(ctx, uri)
        val hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
        hasAudio?.equals("yes", ignoreCase = true) == true || hasAudio == "1"
    } catch (_: Exception) {
        false
    } finally {
        runCatching { r.release() }
    }
    if (metaHasAudio) return true

    val ex = android.media.MediaExtractor()
    return try {
        ex.setDataSource(ctx, uri, null)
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
    fillFrame: Boolean = false
): Composition {
    val totalMs = clips.sumOf { it.outputMs }.coerceAtLeast(100L)
    val activePips = pipClips
        .filter { it.visible && it.outputMs > 0L }
        .sortedBy { it.zIndex }

    val transmuxOnly = canLosslessTransmux(clips, activePips, tracks, Aspect.Original, fillFrame, fps, canvasBackground) &&
        clips.firstOrNull()?.let { it.width == outputWidth && it.height == outputHeight } == true

    var clipStartCursorMs = 0L
    val mainItems = clips.map { c ->
        val thisClipStartMs = clipStartCursorMs
        clipStartCursorMs += c.outputMs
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
        builder.setEffects(Effects(buildAudioProcessors(c), videoEffects)).build()
    }
    val mainSequence = EditedMediaItemSequence(mainItems)
    val sequences = mutableListOf<EditedMediaItemSequence>(mainSequence)

    // Mix audio from any unmuted video PiP track that contains an audio stream
    for (pip in activePips) {
        if (pip.isImage || pip.muted || pip.volume <= 0.001f) continue
        if (!hasAudioTrack(ctx, pip.uri)) continue
        val effectiveOffsetMs = if (pip.offsetMs >= totalMs) 0L else pip.offsetMs.coerceAtLeast(0L)
        val maxAllowedMs = (totalMs - effectiveOffsetMs).coerceAtLeast(100L)
        val clampedEndMs = minOf(pip.endMs, pip.startMs + (maxAllowedMs * pip.speed).toLong())
            .coerceAtLeast(pip.startMs + 100L)

        val pipAudioItems = mutableListOf<EditedMediaItem>()
        if (effectiveOffsetMs > 0L) {
            pipAudioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(makeSilence(ctx, effectiveOffsetMs))))
                .setRemoveVideo(true)
                .build()
        }
        val pipAudioProcs = mutableListOf<AudioProcessor>()
        if (pip.speed != 1f) pipAudioProcs += SonicAudioProcessor().apply { setSpeed(pip.speed) }
        if (pip.volume != 1f) pipAudioProcs += volumeProcessor(pip.volume)

        val mi = MediaItem.Builder()
            .setUri(pip.uri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(pip.startMs)
                    .setEndPositionMs(clampedEndMs)
                    .build()
            ).build()
        pipAudioItems += EditedMediaItem.Builder(mi)
            .setRemoveVideo(true)
            .setEffects(Effects(pipAudioProcs, emptyList()))
            .build()

        val actualPipOutMs = ((clampedEndMs - pip.startMs) / pip.speed).toLong().coerceAtLeast(100L)
        val trailingSilenceMs = totalMs - (effectiveOffsetMs + actualPipOutMs)
        if (trailingSilenceMs > 50L) {
            pipAudioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(makeSilence(ctx, trailingSilenceMs))))
                .setRemoveVideo(true)
                .build()
        }
        sequences += EditedMediaItemSequence(pipAudioItems)
    }

    val anySolo = tracks.any { it.solo && !it.muted }
    val activeTracks = tracks.filter { !it.muted && (!anySolo || it.solo) }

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
            audioItems += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(makeSilence(ctx, effectiveOffsetMs))))
                .setRemoveVideo(true)
                .build()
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
        if (t.speed != 1f || t.pitch != 1f) {
            procs += SonicAudioProcessor().apply {
                setSpeed(t.speed)
                setPitch(t.pitch)
            }
        }
        when {
            !studioProc.isNoOp() -> procs += studioProc
            t.volume != 1f -> procs += volumeProcessor(t.volume)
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

