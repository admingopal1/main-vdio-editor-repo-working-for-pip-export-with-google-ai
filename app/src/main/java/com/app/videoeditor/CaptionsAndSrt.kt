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

object CaptionTypefaceLoader {
    fun load(ctx: Context, fontIndex: Int, bold: Boolean): Typeface {
        val base = when (fontIndex) {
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
 * OverlayEffect (supporting custom bundled TTF fonts, letter/line spacing, alignment, gradient fills,
 * outline stroke, drop shadow, rounded pill backgrounds, rotation, and karaoke highlighting).
 */
object CaptionBitmapFactory {
    fun render(
        ctx: Context,
        layer: TextLayer,
        activeWordIndex: Int = -1
    ): Bitmap {
        val typeface = CaptionTypefaceLoader.load(ctx, layer.font, layer.bold)
        val textSizePx = 76f
        val padH = 32f
        val padV = 20f

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = textSizePx
            this.typeface = typeface
            color = layer.color
            letterSpacing = layer.letterSpacing.coerceIn(-0.08f, 0.5f)
            textAlign = Paint.Align.LEFT
            if (layer.shadowEnabled || layer.template == CaptionTemplate.NeonOutline) {
                val shadowCol = if (layer.template == CaptionTemplate.NeonOutline) layer.color else Color.argb(185, 0, 0, 0)
                setShadowLayer(if (layer.template == CaptionTemplate.NeonOutline) 16f else 8f, 0f, 4f, shadowCol)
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

        val bmpW = ceil(maxWidth + padH * 2 + strokeWidthPx * 2 + 24f).toInt().coerceIn(32, 2048)
        val bmpH = ceil(lineHeight * lines.size + padV * 2 + strokeWidthPx * 2 + 24f).toInt().coerceIn(32, 1024)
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
            val baselineY = padV + 12f - fm.ascent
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
            val contentLeft = padH + strokeWidthPx + 12f
            val contentRight = bmpW - contentLeft
            lines.forEachIndexed { idx, line ->
                val lw = fillPaint.measureText(line)
                val x = when (layer.alignment) {
                    0 -> contentLeft
                    2 -> (contentRight - lw).coerceAtLeast(contentLeft)
                    else -> (bmpW - lw) / 2f
                }
                val y = padV + 12f - fm.ascent + idx * lineHeight
                if (strokeWidthPx > 0.5f) canvas.drawText(line, x, y, strokePaint)
                canvas.drawText(line, x, y, fillPaint)
            }
        }
        return bmp
    }
}

/**
 * Media3 BitmapOverlay that animates visibility, entry motion, rotation, and word-by-word karaoke
 * highlighting cleanly across timestamps during export and live preview.
 */
fun createRichTextOverlay(ctx: Context, clip: Clip, layer: TextLayer, forExport: Boolean): TextureOverlay {
    val totalUs = (clip.outputMs * 1000L).coerceAtLeast(1L)
    val startUs = (layer.startFrac * totalUs).toLong()
    val endUs = (layer.endFrac * totalUs).toLong()
    val animUs = 380_000L
    val words = if (layer.words.isNotEmpty()) layer.words else SrtCodec.buildWordTimings(layer.text)
    val isWordAnimated = forExport && words.size > 1 &&
        (layer.template == CaptionTemplate.KaraokeHighlight || layer.anim == TextAnim.Typewriter)

    val staticBmp by lazy { CaptionBitmapFactory.render(ctx, layer, -1) }
    var lastWordIdx = Int.MIN_VALUE
    var cachedWordBmp: Bitmap? = null
    var baseTs = -1L

    return object : BitmapOverlay() {
        override fun getBitmap(presentationTimeUs: Long): Bitmap {
            if (!isWordAnimated) return staticBmp
            if (baseTs < 0L) baseTs = presentationTimeUs
            val rel = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val span = (endUs - startUs).coerceAtLeast(1L)
            val localFrac = ((rel - startUs).toFloat() / span).coerceIn(0f, 1f)
            val wordIdx = words.indexOfLast { it.startFrac <= localFrac }.coerceIn(0, words.lastIndex)
            if (wordIdx != lastWordIdx || cachedWordBmp == null) {
                lastWordIdx = wordIdx
                cachedWordBmp = CaptionBitmapFactory.render(ctx, layer, wordIdx)
            }
            return cachedWordBmp!!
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
            val rel = (presentationTimeUs - baseTs).coerceAtLeast(0L)
            val visible = rel in startUs..endUs
            var alpha = if (visible) 1f else 0f
            var scale = layer.scale * 0.45f
            var y = layer.y
            if (visible) {
                val a = ((rel - startUs).toFloat() / animUs).coerceIn(0f, 1f)
                when (layer.anim) {
                    TextAnim.Fade -> alpha = a
                    TextAnim.Pop -> scale *= (0.55f + 0.45f * a)
                    TextAnim.SlideUp -> y = layer.y - 0.22f * (1f - a)
                    TextAnim.Typewriter, TextAnim.None -> {}
                }
            }
            return OverlaySettings.Builder()
                .setBackgroundFrameAnchor(layer.x, y)
                .setScale(scale, scale)
                .setRotationDegrees(layer.rotation)
                .setAlphaScale(alpha)
                .build()
        }
    }
}
