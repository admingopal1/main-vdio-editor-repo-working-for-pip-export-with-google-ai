@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.TextureOverlay
import java.util.Locale
import kotlin.math.ceil

data class SrtCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String
)

/** Full SubRip (.srt) subtitle parser, exporter, and word-by-word timing generator. */
object SrtCodec {
    private val timeRegex = Regex("""(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})""")

    fun parse(raw: String): List<SrtCue> {
        val cues = mutableListOf<SrtCue>()
        val blocks = raw.replace("\r\n", "\n").replace("\r", "\n").split(Regex("\n\\s*\n"))
        var idx = 1
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) continue
            val timeLineIndex = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (timeLineIndex < 0) continue
            val match = timeRegex.find(lines[timeLineIndex]) ?: continue
            val startMs = toMs(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.groupValues[4])
            val endMs = toMs(match.groupValues[5], match.groupValues[6], match.groupValues[7], match.groupValues[8])
            val text = lines.drop(timeLineIndex + 1).joinToString("\n").trim()
            if (text.isNotEmpty() && endMs > startMs) {
                cues += SrtCue(idx++, startMs, endMs, text)
            }
        }
        return cues
    }

    fun format(cues: List<SrtCue>): String = buildString {
        cues.sortedBy { it.startMs }.forEachIndexed { idx, cue ->
            append(idx + 1).append('\n')
            append(formatTime(cue.startMs)).append(" --> ").append(formatTime(cue.endMs)).append('\n')
            append(cue.text.trim()).append("\n\n")
        }
    }

    fun exportProjectSrt(clips: List<Clip>): String {
        val cues = mutableListOf<SrtCue>()
        var timelineOffset = 0L
        var idx = 1
        for (c in clips) {
            val dur = c.outputMs.coerceAtLeast(100L)
            for (l in c.layers.sortedBy { it.startFrac }) {
                if (l.text.isBlank()) continue
                val s = timelineOffset + (l.startFrac * dur).toLong()
                val e = timelineOffset + (l.endFrac * dur).toLong().coerceAtLeast((l.startFrac * dur).toLong() + 100L)
                cues += SrtCue(idx++, s, e, l.text)
            }
            timelineOffset += dur
        }
        return format(cues)
    }

    fun buildWordTimings(text: String): List<TimedWord> {
        val rawWords = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rawWords.isEmpty()) return emptyList()
        val totalChars = rawWords.sumOf { it.length.coerceAtLeast(1) }.toFloat()
        var acc = 0f
        return rawWords.map { w ->
            val fracLen = w.length.coerceAtLeast(1) / totalChars
            val start = acc
            acc = (acc + fracLen).coerceAtMost(1f)
            TimedWord(w, start, acc)
        }
    }

    fun formatTime(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1000L
        val millis = clamped % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long {
        val paddedMs = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h.toLongOrNull() ?: 0L) * 3_600_000L +
            (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1000L +
            paddedMs
    }
}

enum class TitlePreset(val label: String) {
    CinematicIntro("Cinematic"),
    LowerThird("Lower Third"),
    ViralHook("Viral Hook"),
    NeonPulse("Neon Glow"),
    KaraokeSub("Karaoke")
}

fun buildTitlePresetLayer(id: Long, preset: TitlePreset, defaultText: String = ""): TextLayer = when (preset) {
    TitlePreset.CinematicIntro -> TextLayer(
        id = id,
        text = defaultText.ifBlank { "CHAPTER ONE" },
        x = 0f, y = 0.05f, scale = 1.25f,
        color = Color.WHITE, font = 2, bold = true,
        letterSpacing = 0.18f, anim = TextAnim.Fade,
        template = CaptionTemplate.MinimalCinema, shadowEnabled = true
    )
    TitlePreset.LowerThird -> TextLayer(
        id = id,
        text = defaultText.ifBlank { "HOST NAME\nCreative Director" },
        x = -0.35f, y = -0.62f, scale = 0.92f,
        color = Color.WHITE, font = 0, bold = true, alignment = 0,
        background = true, backgroundColor = Color.argb(215, 16, 22, 38),
        anim = TextAnim.SlideUp, template = CaptionTemplate.Boxed
    )
    TitlePreset.ViralHook -> TextLayer(
        id = id,
        text = defaultText.ifBlank { "WAIT FOR IT!" },
        x = 0f, y = 0.25f, scale = 1.35f,
        color = 0xFFFFD84D.toInt(), font = 3, bold = true,
        outlineWidth = 4f, outlineColor = Color.BLACK,
        anim = TextAnim.Bounce, shadowEnabled = true
    )
    TitlePreset.NeonPulse -> TextLayer(
        id = id,
        text = defaultText.ifBlank { "NIGHT VIBES" },
        x = 0f, y = 0f, scale = 1.2f,
        color = 0xFF00E5FF.toInt(), gradientEndColor = 0xFFFF4D9E.toInt(),
        font = 1, bold = true, glowEnabled = true,
        anim = TextAnim.Pop, template = CaptionTemplate.NeonOutline
    )
    TitlePreset.KaraokeSub -> {
        val txt = defaultText.ifBlank { "Tap to edit live karaoke captions" }
        TextLayer(
            id = id,
            text = txt,
            x = 0f, y = -0.68f, scale = 1.0f,
            color = Color.WHITE, font = 0, bold = true,
            outlineWidth = 3f, outlineColor = Color.BLACK,
            anim = TextAnim.Typewriter, template = CaptionTemplate.KaraokeHighlight,
            words = SrtCodec.buildWordTimings(txt)
        )
    }
}

object CaptionTypefaceLoader {
    fun load(ctx: Context, fontIndex: Int, bold: Boolean, customFontPath: String? = null): Typeface {
        val custom = if (!customFontPath.isNullOrBlank()) {
            val f = java.io.File(customFontPath)
            if (f.exists() && f.length() > 128L) {
                runCatching { Typeface.createFromFile(f) }.getOrNull()
            } else null
        } else null

        val base = custom ?: when (fontIndex) {
            0 -> runCatching { ResourcesCompat.getFont(ctx, R.font.plus_jakarta_sans) }.getOrNull()
            1 -> runCatching { ResourcesCompat.getFont(ctx, R.font.space_grotesk) }.getOrNull()
            2 -> runCatching { ResourcesCompat.getFont(ctx, R.font.playfair_display) }.getOrNull()
            3 -> runCatching { ResourcesCompat.getFont(ctx, R.font.bebas_neue) }.getOrNull()
            4 -> runCatching { ResourcesCompat.getFont(ctx, R.font.jetbrains_mono) }.getOrNull()
            else -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
        } ?: Typeface.SANS_SERIF
        return if (bold) Typeface.create(base, Typeface.BOLD) else base
    }
}

/**
 * Renders rich styled text & animated word-by-word captions into crisp bitmaps for Media3
 * OverlayEffect (supporting bundled & custom imported TTF/OTF fonts, letter/line spacing,
 * alignment, gradient fills, glow, outline stroke, drop shadow, rounded pill backgrounds,
 * rotation, and karaoke highlighting).
 */
object CaptionBitmapFactory {
    fun render(
        ctx: Context,
        layer: TextLayer,
        activeWordIndex: Int = -1
    ): Bitmap {
        val typeface = CaptionTypefaceLoader.load(ctx, layer.font, layer.bold, layer.customFontPath)
        val textSizePx = 76f
        val padH = 34f
        val padV = 22f

        val isGlowing = layer.glowEnabled || layer.template == CaptionTemplate.NeonOutline
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            color = layer.color
            letterSpacing = layer.letterSpacing.coerceIn(-0.08f, 0.5f)
            textAlign = Paint.Align.LEFT
            if (layer.shadowEnabled || isGlowing) {
                val shadowCol = if (isGlowing) layer.color else Color.argb(185, 0, 0, 0)
                setShadowLayer(if (isGlowing) 22f else 8f, 0f, if (isGlowing) 0f else 4f, shadowCol)
            }
        }
        val strokeWidthPx = when {
            layer.outlineWidth > 0.5f -> layer.outlineWidth * 2f
            layer.template == CaptionTemplate.NeonOutline -> 8f
            layer.template == CaptionTemplate.KaraokeHighlight -> 6f
            else -> 0f
        }
        val strokePaint = Paint(fillPaint).apply {
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeJoin = Paint.Join.ROUND
            color = layer.outlineColor
            clearShadowLayer()
        }

        val displayText = if (layer.template == CaptionTemplate.MinimalCinema) layer.text.uppercase(Locale.US) else layer.text
        val lines = displayText.split("\n").ifEmpty { listOf(" ") }
        val fm = fillPaint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent) * layer.lineSpacing.coerceIn(0.85f, 2.2f)
        val maxWidth = lines.maxOf { fillPaint.measureText(it) }.coerceAtLeast(16f)

        val bmpW = ceil(maxWidth + padH * 2 + strokeWidthPx * 2 + 28f).toInt().coerceIn(32, 2048)
        val bmpH = ceil(lineHeight * lines.size + padV * 2 + strokeWidthPx * 2 + 28f).toInt().coerceIn(32, 1024)
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val drawBox = layer.background || layer.template == CaptionTemplate.Boxed
        if (drawBox) {
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (layer.template == CaptionTemplate.Boxed) Color.argb(215, 16, 19, 30) else layer.backgroundColor
            }
            val rect = RectF(6f, 6f, bmpW - 6f, bmpH - 6f)
            canvas.drawRoundRect(rect, 24f, 24f, bgPaint)
        }

        val gradEnd = layer.gradientEndColor
        if (gradEnd != null) {
            fillPaint.shader = LinearGradient(
                0f, padV, bmpW.toFloat(), bmpH - padV,
                layer.color, gradEnd, Shader.TileMode.CLAMP
            )
        }

        val words = if (layer.words.isNotEmpty()) layer.words else SrtCodec.buildWordTimings(displayText)
        val useKaraoke = (layer.template == CaptionTemplate.KaraokeHighlight || layer.anim == TextAnim.Typewriter) &&
            activeWordIndex >= 0 && lines.size == 1 && words.isNotEmpty()

        if (useKaraoke) {
            val totalW = fillPaint.measureText(displayText)
            var cursorX = (bmpW - totalW) / 2f
            val baselineY = padV + 14f - fm.ascent
            val spaceW = fillPaint.measureText(" ")
            words.forEachIndexed { idx, tw ->
                val isCurrent = idx == activeWordIndex
                val isVisible = layer.anim != TextAnim.Typewriter || idx <= activeWordIndex
                if (isVisible) {
                    val wordW = fillPaint.measureText(tw.word)
                    if (isCurrent) {
                        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.argb(230, 91, 140, 255)
                        }
                        canvas.drawRoundRect(
                            RectF(cursorX - 10f, baselineY + fm.ascent - 4f, cursorX + wordW + 10f, baselineY + fm.descent + 6f),
                            14f, 14f, pillPaint
                        )
                    }
                    if (strokeWidthPx > 0.5f) canvas.drawText(tw.word, cursorX, baselineY, strokePaint)
                    if (gradEnd == null) fillPaint.color = if (isCurrent) Color.WHITE else layer.color
                    canvas.drawText(tw.word, cursorX, baselineY, fillPaint)
                    cursorX += wordW + spaceW
                }
            }
        } else {
            val contentLeft = padH + strokeWidthPx + 14f
            val contentRight = bmpW - contentLeft
            lines.forEachIndexed { idx, line ->
                val lw = fillPaint.measureText(line)
                val x = when (layer.alignment) {
                    0 -> contentLeft
                    2 -> (contentRight - lw).coerceAtLeast(contentLeft)
                    else -> (bmpW - lw) / 2f
                }
                val y = padV + 14f - fm.ascent + idx * lineHeight
                if (strokeWidthPx > 0.5f) canvas.drawText(line, x, y, strokePaint)
                canvas.drawText(line, x, y, fillPaint)
            }
        }
        return bmp
    }
}

/**
 * Deterministic caption visual & word-highlight state at a specific clip-relative timestamp.
 * Shared 1:1 between live preview ([GlobalCaptionOverlayHost]) and MP4 export ([createRichTextOverlay]).
 */
data class CaptionRenderState(
    val visible: Boolean,
    val alpha: Float,
    val scale: Float,
    val x: Float,
    val y: Float,
    val rotation: Float,
    val activeWordIndex: Int
)

/**
 * Evaluates a [TextLayer]'s exact visibility, entry animation, keyframe motion, and active
 * karaoke/typewriter word index at [localOutputMs] inside a clip of duration [clipOutputMs].
 */
fun evaluateCaptionState(
    layer: TextLayer,
    clipOutputMs: Long,
    localOutputMs: Long
): CaptionRenderState {
    val totalMs = clipOutputMs.coerceAtLeast(1L)
    val startMs = (layer.startFrac * totalMs).toLong()
    val endMs = (layer.endFrac * totalMs).toLong().coerceAtLeast(startMs + 1L)
    val relMs = localOutputMs.coerceAtLeast(0L)
    val visible = relMs in startMs..endMs
    val words = if (layer.words.isNotEmpty()) layer.words else SrtCodec.buildWordTimings(layer.text)
    val isWordAnimated = words.size > 1 &&
        (layer.template == CaptionTemplate.KaraokeHighlight || layer.anim == TextAnim.Typewriter)

    if (!visible) {
        return CaptionRenderState(
            visible = false,
            alpha = 0f,
            scale = layer.scale * 0.45f,
            x = layer.x,
            y = layer.y,
            rotation = layer.rotation,
            activeWordIndex = -1
        )
    }

    val spanMs = (endMs - startMs).coerceAtLeast(1L)
    val localFrac = ((relMs - startMs).toFloat() / spanMs).coerceIn(0f, 1f)
    var alpha = 1f
    var scale = layer.scale * 0.45f
    var x = layer.x
    var y = layer.y
    var rot = layer.rotation

    if (layer.keyframes.isNotEmpty()) {
        val kf = interpKeyframes(layer.keyframes, localFrac)
        x = (x + kf.x).coerceIn(-1.2f, 1.2f)
        y = (y + kf.y).coerceIn(-1.2f, 1.2f)
        scale *= kf.scale.coerceIn(0.1f, 3f)
        rot += kf.rotation
        alpha *= kf.opacity.coerceIn(0f, 1f)
    }

    val animMs = 420L
    val a = ((relMs - startMs).toFloat() / animMs).coerceIn(0f, 1f)
    when (layer.anim) {
        TextAnim.Fade -> alpha *= a
        TextAnim.Pop -> scale *= (0.55f + 0.45f * a)
        TextAnim.Bounce -> {
            val bounceScale = when {
                a < 0.6f -> 0.35f + (a / 0.6f) * 0.85f
                a < 0.82f -> 1.20f - ((a - 0.6f) / 0.22f) * 0.28f
                else -> 0.92f + ((a - 0.82f) / 0.18f) * 0.08f
            }
            scale *= bounceScale
        }
        TextAnim.SlideUp -> y -= 0.22f * (1f - a)
        TextAnim.Typewriter, TextAnim.None -> {}
    }

    val wordIdx = if (isWordAnimated) {
        words.indexOfLast { it.startFrac <= localFrac }.coerceIn(0, words.lastIndex)
    } else -1

    return CaptionRenderState(
        visible = true,
        alpha = alpha.coerceIn(0f, 1f),
        scale = scale,
        x = x,
        y = y,
        rotation = rot,
        activeWordIndex = wordIdx
    )
}

/**
 * Media3 BitmapOverlay that animates visibility, entry motion (including Bounce), text keyframes,
 * rotation, and word-by-word karaoke highlighting cleanly across timestamps during export and live preview.
 */
fun createRichTextOverlay(ctx: Context, clip: Clip, layer: TextLayer, forExport: Boolean): TextureOverlay {
    val clipOutputMs = clip.outputMs.coerceAtLeast(1L)
    val words = if (layer.words.isNotEmpty()) layer.words else SrtCodec.buildWordTimings(layer.text)
    val isWordAnimated = forExport && words.size > 1 &&
        (layer.template == CaptionTemplate.KaraokeHighlight || layer.anim == TextAnim.Typewriter)

    var staticBmp: Bitmap? = null
    var lastWordIdx = Int.MIN_VALUE
    var cachedWordBmp: Bitmap? = null
    var prevWordBmp: Bitmap? = null
    var baseTs = -1L

    return object : BitmapOverlay() {
        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (!isWordAnimated) {
                val existing = staticBmp
                if (existing != null && !existing.isRecycled) return existing
                return CaptionBitmapFactory.render(ctx, layer, -1).also { staticBmp = it }
            }
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relMs = ((presentationTimeUs - baseTs).coerceAtLeast(0L)) / 1000L
            val state = evaluateCaptionState(layer, clipOutputMs, relMs)
            val wordIdx = state.activeWordIndex.coerceIn(0, words.lastIndex)
            if (wordIdx != lastWordIdx || cachedWordBmp == null || cachedWordBmp?.isRecycled == true) {
                lastWordIdx = wordIdx
                // Recycle the bitmap from 2 words ago (safe: GL already uploaded previous frame)
                prevWordBmp?.let { if (!it.isRecycled && it !== cachedWordBmp) it.recycle() }
                prevWordBmp = cachedWordBmp
                cachedWordBmp = CaptionBitmapFactory.render(ctx, layer, wordIdx)
            }
            return cachedWordBmp!!
        }

        override fun release() {
            super.release()
            runCatching { staticBmp?.let { if (!it.isRecycled) it.recycle() } }
            runCatching { cachedWordBmp?.let { if (!it.isRecycled) it.recycle() } }
            runCatching { prevWordBmp?.let { if (!it.isRecycled) it.recycle() } }
            staticBmp = null
            cachedWordBmp = null
            prevWordBmp = null
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
            if (!forExport) {
                return OverlaySettings.Builder()
                    .setBackgroundFrameAnchor(layer.x, layer.y)
                    .setScale(layer.scale * 0.45f, layer.scale * 0.45f)
                    .setRotationDegrees(layer.rotation)
                    .build()
            }
            if (baseTs < 0L) baseTs = presentationTimeUs
            val relMs = ((presentationTimeUs - baseTs).coerceAtLeast(0L)) / 1000L
            val state = evaluateCaptionState(layer, clipOutputMs, relMs)
            return OverlaySettings.Builder()
                .setBackgroundFrameAnchor(state.x, state.y)
                .setScale(state.scale, state.scale)
                .setRotationDegrees(state.rotation)
                .setAlphaScale(state.alpha)
                .build()
        }
    }
}

