package com.app.videoeditor

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Animatable channels supported by the Phase 3A Keyframe Graph Editor across Clip, PiP, and Caption targets.
 */
enum class KeyframeProperty(
    val label: String,
    val shortLabel: String,
    val minValue: Float,
    val maxValue: Float,
    val defaultValue: Float,
    val fineStep: Float
) {
    PosX("Position X", "Pos X", -1.5f, 1.5f, 0f, 0.02f),
    PosY("Position Y", "Pos Y", -1.5f, 1.5f, 0f, 0.02f),
    Scale("Scale", "Scale", 0.1f, 3.0f, 1f, 0.05f),
    Rotation("Rotation", "Rot", -180f, 180f, 0f, 1f),
    Opacity("Opacity", "Alpha", 0f, 1f, 1f, 0.02f);

    fun read(kf: Keyframe): Float = when (this) {
        PosX -> kf.x
        PosY -> kf.y
        Scale -> kf.scale
        Rotation -> kf.rotation
        Opacity -> kf.opacity
    }

    fun write(kf: Keyframe, value: Float): Keyframe {
        val v = value.coerceIn(minValue, maxValue)
        return when (this) {
            PosX -> kf.copy(x = v)
            PosY -> kf.copy(y = v)
            Scale -> kf.copy(scale = v)
            Rotation -> kf.copy(rotation = v)
            Opacity -> kf.copy(opacity = v)
        }
    }

    /** Maps a property value into [0, 1] for plotting on the vertical graph axis (0 = bottom, 1 = top). */
    fun toNormalized(value: Float): Float {
        val span = (maxValue - minValue).coerceAtLeast(0.0001f)
        return ((value - minValue) / span).coerceIn(0f, 1f)
    }

    /** Maps a vertical normalized [0, 1] graph coordinate back to the property value range. */
    fun fromNormalized(norm: Float): Float {
        val n = norm.coerceIn(0f, 1f)
        return minValue + (maxValue - minValue) * n
    }

    fun format(value: Float): String = when (this) {
        PosX, PosY -> String.format(Locale.US, "%+.2f", value)
        Scale -> String.format(Locale.US, "%.2fx", value)
        Rotation -> String.format(Locale.US, "%+.0f°", value)
        Opacity -> "${(value.coerceIn(0f, 1f) * 100f).toInt()}%"
    }
}

/**
 * Target entity currently being edited in the Keyframe Graph Editor.
 */
enum class KeyframeTargetKind(val label: String) {
    Clip("Main Clip"),
    Pip("PiP Layer"),
    Caption("Text / Caption")
}

/**
 * Named cubic Bézier motion curve presets for quick professional curve shaping.
 */
data class BezierCurvePreset(
    val id: String,
    val label: String,
    val cx1: Float,
    val cy1: Float,
    val cx2: Float,
    val cy2: Float
)

val BEZIER_CURVE_PRESETS = listOf(
    BezierCurvePreset("ease_in_out", "Smooth", 0.42f, 0f, 0.58f, 1f),
    BezierCurvePreset("snappy", "Snappy", 0.16f, 1f, 0.30f, 1f),
    BezierCurvePreset("fast_in", "Fast In", 0.70f, 0f, 0.84f, 0f),
    BezierCurvePreset("overshoot", "Overshoot", 0.34f, 1.35f, 0.64f, 1f),
    BezierCurvePreset("gentle_out", "Gentle", 0.22f, 0.61f, 0.36f, 1f),
    BezierCurvePreset("slow_start", "Dramatic", 0.65f, 0f, 0.35f, 1f)
)

/**
 * Unified evaluated PiP transform used 1:1 by BOTH live PreviewCanvas and Media3 Export.
 */
data class EvaluatedPipTransform(
    val visible: Boolean,
    val localFrac: Float,
    val x: Float,
    val y: Float,
    val scale: Float,
    val rotation: Float,
    val opacity: Float
)

/**
 * Pure, deterministic keyframe evaluation, curve sampling, timestamp conversion,
 * and selection-preserving editing engine shared by Graph Editor UI, ViewModel, Preview, and Export.
 */
object KeyframeGraphEngine {

    /**
     * Evaluates an easing curve factor for segment progress [rawF] in 0..1.
     * Matches [interpKeyframes] identically so graph rendering and runtime rendering never diverge.
     */
    fun evaluateEasingFactor(
        ease: Ease,
        rawF: Float,
        cx1: Float = 0.42f,
        cy1: Float = 0f,
        cx2: Float = 0.58f,
        cy2: Float = 1f
    ): Float {
        val f = rawF.coerceIn(0f, 1f)
        return when (ease) {
            Ease.Linear -> f
            Ease.Smooth -> f * f * (3f - 2f * f)
            Ease.EaseIn -> f * f
            Ease.EaseOut -> 1f - (1f - f) * (1f - f)
            Ease.Bezier -> evalCubicBezier(f, cx1, cy1, cx2, cy2)
        }
    }

    /**
     * Evaluates all animatable properties at normalized time [t] (0..1) using the canonical
     * [interpKeyframes] implementation.
     */
    fun evaluate(keyframes: List<Keyframe>, t: Float): Keyframe {
        val clamped = t.coerceIn(0f, 1f)
        if (keyframes.isEmpty()) return Keyframe(clamped)
        return interpKeyframes(keyframes, clamped)
    }

    fun evaluateProperty(
        keyframes: List<Keyframe>,
        property: KeyframeProperty,
        t: Float
    ): Float = property.read(evaluate(keyframes, t))

    /**
     * Samples a dense list of `(t, value)` points across `0f..1f` for rendering the exact
     * interpolated property curve on the graph canvas, always including exact keyframe timestamps.
     */
    fun sampleCurve(
        keyframes: List<Keyframe>,
        property: KeyframeProperty,
        sampleCount: Int = 96
    ): List<Pair<Float, Float>> {
        val steps = sampleCount.coerceIn(8, 256)
        if (keyframes.isEmpty()) {
            return listOf(0f to property.defaultValue, 1f to property.defaultValue)
        }
        val sorted = keyframes.sortedBy { it.t }
        val ts = LinkedHashSet<Float>(steps + sorted.size + 2)
        for (i in 0..steps) {
            ts += i.toFloat() / steps.toFloat()
        }
        sorted.forEach { ts += it.t.coerceIn(0f, 1f) }
        return ts.sorted().map { frac ->
            frac to evaluateProperty(sorted, property, frac)
        }
    }

    /**
     * Samples a unit easing curve `(u, eased)` across `0..1` for the interactive Bézier / easing preview.
     */
    fun sampleSegmentEasing(
        ease: Ease,
        cx1: Float = 0.42f,
        cy1: Float = 0f,
        cx2: Float = 0.58f,
        cy2: Float = 1f,
        steps: Int = 48
    ): List<Pair<Float, Float>> {
        val n = steps.coerceIn(4, 128)
        return (0..n).map { i ->
            val u = i.toFloat() / n.toFloat()
            u to evaluateEasingFactor(ease, u, cx1, cy1, cx2, cy2)
        }
    }

    /**
     * Single source of truth for PiP keyframe transform evaluation shared by BOTH
     * `PreviewCanvas.kt` and `Export.kt::evaluatePipOverlaySettings`.
     */
    fun evaluatePipTransform(
        pip: PipClip,
        timelineMs: Long,
        allowSelectedPreviewWhenOutsideWindow: Boolean = false
    ): EvaluatedPipTransform {
        if (!pip.visible) {
            return EvaluatedPipTransform(false, 0f, pip.x, pip.y, 0.001f, pip.rotation, 0f)
        }
        val startMs = pip.offsetMs
        val durMs = pip.outputMs.coerceAtLeast(1L)
        val endMs = startMs + durMs
        val inWindow = timelineMs in startMs..endMs
        if (!inWindow && !allowSelectedPreviewWhenOutsideWindow) {
            return EvaluatedPipTransform(false, 0f, pip.x, pip.y, 0.001f, pip.rotation, 0f)
        }
        val frac = ((timelineMs - startMs).toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
        val kf = if (pip.keyframes.isNotEmpty()) evaluate(pip.keyframes, frac) else null
        val x = (pip.x + (kf?.x ?: 0f)).coerceIn(-1.2f, 1.2f)
        val y = (pip.y + (kf?.y ?: 0f)).coerceIn(-1.2f, 1.2f)
        val scale = (pip.scale * (kf?.scale ?: 1f)).coerceIn(0.05f, 2f)
        val rot = pip.rotation + (kf?.rotation ?: 0f)
        val alpha = (pip.opacity * (kf?.opacity ?: 1f)).coerceIn(0f, 1f)
        return EvaluatedPipTransform(
            visible = true,
            localFrac = frac,
            x = x,
            y = y,
            scale = scale,
            rotation = rot,
            opacity = alpha
        )
    }

    /** Returns the index of the nearest keyframe strictly earlier than [currentFrac]. */
    fun findPreviousIndex(
        keyframes: List<Keyframe>,
        currentFrac: Float,
        epsilon: Float = 0.004f
    ): Int? {
        if (keyframes.isEmpty()) return null
        val sorted = keyframes.sortedBy { it.t }
        val target = currentFrac.coerceIn(0f, 1f) - epsilon
        val idx = sorted.indexOfLast { it.t < target }
        return if (idx >= 0) idx else null
    }

    /** Returns the index of the nearest keyframe strictly later than [currentFrac]. */
    fun findNextIndex(
        keyframes: List<Keyframe>,
        currentFrac: Float,
        epsilon: Float = 0.004f
    ): Int? {
        if (keyframes.isEmpty()) return null
        val sorted = keyframes.sortedBy { it.t }
        val target = currentFrac.coerceIn(0f, 1f) + epsilon
        val idx = sorted.indexOfFirst { it.t > target }
        return if (idx >= 0) idx else null
    }

    /** Returns the index of a keyframe sitting at [currentFrac] within [tolerance], or null. */
    fun findIndexAtPlayhead(
        keyframes: List<Keyframe>,
        currentFrac: Float,
        tolerance: Float = 0.015f
    ): Int? {
        if (keyframes.isEmpty()) return null
        val sorted = keyframes.sortedBy { it.t }
        var bestIdx = -1
        var bestDist = Float.MAX_VALUE
        sorted.forEachIndexed { idx, kf ->
            val d = abs(kf.t - currentFrac)
            if (d <= tolerance && d < bestDist) {
                bestDist = d
                bestIdx = idx
            }
        }
        return if (bestIdx >= 0) bestIdx else null
    }

    /**
     * Inserts a new interpolated keyframe at [frac] (or selects/updates an existing keyframe
     * within [mergeTolerance]), returning `(sortedList, activeIndex)`.
     */
    fun upsertAt(
        keyframes: List<Keyframe>,
        frac: Float,
        mergeTolerance: Float = 0.008f
    ): Pair<List<Keyframe>, Int> {
        val sorted = keyframes.sortedBy { it.t }
        val t = frac.coerceIn(0f, 1f)
        val existingIdx = findIndexAtPlayhead(sorted, t, mergeTolerance)
        if (existingIdx != null) {
            return sorted to existingIdx
        }
        val inserted = evaluate(sorted, t).copy(t = t)
        val indexed = (sorted.mapIndexed { i, kf -> i to kf } + (-1 to inserted))
            .sortedBy { it.second.t }
        val newList = indexed.map { it.second }
        val newIdx = indexed.indexOfFirst { it.first == -1 }.coerceIn(0, newList.lastIndex)
        return newList to newIdx
    }

    /**
     * Updates the keyframe at [index], re-sorts by timestamp `t`, and returns the **tracked new index**
     * so dragging a keyframe past its neighbor never loses selection!
     */
    fun updateAt(
        keyframes: List<Keyframe>,
        index: Int,
        transform: (Keyframe) -> Keyframe
    ): Pair<List<Keyframe>, Int> {
        val sorted = keyframes.sortedBy { it.t }
        if (index !in sorted.indices) return sorted to index.coerceIn(0, sorted.lastIndex.coerceAtLeast(0))
        val updated = transform(sorted[index]).let { kf ->
            kf.copy(
                t = kf.t.coerceIn(0f, 1f),
                x = kf.x.coerceIn(KeyframeProperty.PosX.minValue, KeyframeProperty.PosX.maxValue),
                y = kf.y.coerceIn(KeyframeProperty.PosY.minValue, KeyframeProperty.PosY.maxValue),
                scale = kf.scale.coerceIn(KeyframeProperty.Scale.minValue, KeyframeProperty.Scale.maxValue),
                rotation = kf.rotation.coerceIn(KeyframeProperty.Rotation.minValue, KeyframeProperty.Rotation.maxValue),
                opacity = kf.opacity.coerceIn(KeyframeProperty.Opacity.minValue, KeyframeProperty.Opacity.maxValue),
                cx1 = kf.cx1.coerceIn(0f, 1f),
                cy1 = kf.cy1.coerceIn(-0.6f, 1.6f),
                cx2 = kf.cx2.coerceIn(0f, 1f),
                cy2 = kf.cy2.coerceIn(-0.6f, 1.6f)
            )
        }
        val tagged = sorted.mapIndexed { i, kf ->
            (i == index) to (if (i == index) updated else kf)
        }.sortedWith(compareBy<Pair<Boolean, Keyframe>> { it.second.t }.thenBy { if (it.first) 1 else 0 })
        val newList = tagged.map { it.second }
        val newIdx = tagged.indexOfFirst { it.first }.coerceIn(0, newList.lastIndex)
        return newList to newIdx
    }

    /** Moves the keyframe at [index] to an exact millisecond timestamp within [durationMs]. */
    fun moveTimestampMs(
        keyframes: List<Keyframe>,
        index: Int,
        targetMs: Long,
        durationMs: Long
    ): Pair<List<Keyframe>, Int> {
        val frac = timestampMsToFrac(targetMs, durationMs)
        return updateAt(keyframes, index) { it.copy(t = frac) }
    }

    /**
     * Duplicates the keyframe at [index] slightly forward (or backward if near `1.0f`)
     * without colliding onto an existing keyframe timestamp.
     */
    fun duplicateAt(
        keyframes: List<Keyframe>,
        index: Int,
        offsetFrac: Float = 0.08f
    ): Pair<List<Keyframe>, Int> {
        val sorted = keyframes.sortedBy { it.t }
        if (index !in sorted.indices) return sorted to 0
        val src = sorted[index]
        val candidates = listOf(
            (src.t + offsetFrac).coerceIn(0f, 1f),
            (src.t - offsetFrac).coerceIn(0f, 1f),
            (src.t + offsetFrac * 0.5f).coerceIn(0f, 1f),
            (src.t - offsetFrac * 0.5f).coerceIn(0f, 1f),
            (src.t + 0.02f).coerceIn(0f, 1f),
            (src.t - 0.02f).coerceIn(0f, 1f)
        )
        val chosenT = candidates.firstOrNull { cand ->
            sorted.none { abs(it.t - cand) < 0.005f }
        } ?: (src.t + 0.01f).coerceIn(0f, 1f)
        val dup = src.copy(t = chosenT)
        val tagged = (sorted.map { false to it } + (true to dup))
            .sortedBy { it.second.t }
        val newList = tagged.map { it.second }
        val newIdx = tagged.indexOfFirst { it.first }.coerceIn(0, newList.lastIndex)
        return newList to newIdx
    }

    /** Deletes keyframe at [index] and returns `(updatedList, clampedNextSelection)`. */
    fun deleteAt(
        keyframes: List<Keyframe>,
        index: Int
    ): Pair<List<Keyframe>, Int> {
        val sorted = keyframes.sortedBy { it.t }
        if (index !in sorted.indices) return sorted to 0
        val remaining = sorted.filterIndexed { i, _ -> i != index }
        val nextSel = if (remaining.isEmpty()) 0 else index.coerceIn(0, remaining.lastIndex)
        return remaining to nextSel
    }

    /**
     * Reverses a keyframe animation in time (`t -> 1 - t`) AND mirrors each segment's easing
     * (`EaseIn` <-> `EaseOut`, Bézier control points mirrored around (0.5, 0.5)) so the motion
     * plays backwards identically.
     */
    fun reverseList(keyframes: List<Keyframe>): List<Keyframe> {
        if (keyframes.size < 2) return keyframes.map { it.copy(t = (1f - it.t).coerceIn(0f, 1f)) }
        val sorted = keyframes.sortedBy { it.t }
        val reversedNodes = sorted.reversed()
        return reversedNodes.mapIndexed { i, kf ->
            // Outgoing segment i -> i+1 in reversed list corresponds to incoming segment (origIdx - 1) -> origIdx
            val origSegmentSource = if (i < reversedNodes.lastIndex) reversedNodes[i + 1] else kf
            val mirroredEase = when (origSegmentSource.ease) {
                Ease.EaseIn -> Ease.EaseOut
                Ease.EaseOut -> Ease.EaseIn
                else -> origSegmentSource.ease
            }
            val mirroredCx1 = (1f - origSegmentSource.cx2).coerceIn(0f, 1f)
            val mirroredCy1 = (1f - origSegmentSource.cy2).coerceIn(-0.6f, 1.6f)
            val mirroredCx2 = (1f - origSegmentSource.cx1).coerceIn(0f, 1f)
            val mirroredCy2 = (1f - origSegmentSource.cy1).coerceIn(-0.6f, 1.6f)
            kf.copy(
                t = (1f - kf.t).coerceIn(0f, 1f),
                ease = mirroredEase,
                cx1 = mirroredCx1,
                cy1 = mirroredCy1,
                cx2 = mirroredCx2,
                cy2 = mirroredCy2
            )
        }.sortedBy { it.t }
    }

    fun fracToTimestampMs(frac: Float, durationMs: Long): Long {
        val safeDur = durationMs.coerceAtLeast(1L)
        return (frac.coerceIn(0f, 1f) * safeDur.toFloat()).roundToLong().coerceIn(0L, safeDur)
    }

    fun timestampMsToFrac(ms: Long, durationMs: Long): Float {
        val safeDur = durationMs.coerceAtLeast(1L)
        return (ms.coerceIn(0L, safeDur).toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    }

    /** Formats a millisecond timestamp as `MM:SS.mmm` for precise keyframe editing. */
    fun formatTimestampPrecise(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val mins = clamped / 60_000L
        val secs = (clamped % 60_000L) / 1000L
        val millis = clamped % 1000L
        return String.format(Locale.US, "%02d:%02d.%03d", mins, secs, millis)
    }

    /** Compact axis tick label (`1.2s` or `0.25s`). */
    fun formatTimestampShort(ms: Long): String {
        val s = ms.coerceAtLeast(0L) / 1000f
        return if (s < 10f) String.format(Locale.US, "%.2fs", s) else String.format(Locale.US, "%.1fs", s)
    }

    /**
     * Parses user-entered timestamps in `MM:SS.mmm`, `SS.mmm`, or raw milliseconds (e.g. `1250ms` or `00:01.250`).
     * Returns null if invalid.
     */
    fun parseTimestampMs(raw: String): Long? {
        val s = raw.trim().lowercase(Locale.US)
        if (s.isEmpty()) return null
        if (s.endsWith("ms")) {
            return s.removeSuffix("ms").trim().toLongOrNull()?.coerceAtLeast(0L)
        }
        val clean = s.removeSuffix("s").trim()
        if (':' in clean) {
            val parts = clean.split(':')
            if (parts.size != 2) return null
            val mins = parts[0].toLongOrNull() ?: return null
            val secDouble = parts[1].toDoubleOrNull() ?: return null
            if (mins < 0L || secDouble < 0.0) return null
            return (mins * 60_000L) + (secDouble * 1000.0).roundToLong()
        }
        val secDouble = clean.toDoubleOrNull() ?: return null
        if (secDouble < 0.0) return null
        return (secDouble * 1000.0).roundToLong()
    }
}
