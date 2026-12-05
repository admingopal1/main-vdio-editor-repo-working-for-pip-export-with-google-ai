package com.app.videoeditor

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

const val PROJECT_SCHEMA_VERSION = 3

enum class Filter(val label: String) {
    None("None"), Gray("B&W"), Noir("Noir"), Sepia("Sepia"), Vintage("Vintage"), Cinema("Cinema"),
    Warm("Warm"), Cool("Cool"), Vivid("Vivid"), Fade("Faded"), Pop("Pop"), Invert("Invert"),
    TealOrange("Teal & Orange"), Kodak("Film 2383"), Moody("Moody")
}

enum class Anim(val label: String) {
    None("None"), ZoomIn("Zoom in"), ZoomOut("Zoom out"), PanLeft("Pan ←"), PanRight("Pan →"), Pulse("Pulse")
}

enum class Ease(val label: String) {
    Linear("Linear"), Smooth("Ease In-Out"), EaseIn("Ease In"), EaseOut("Ease Out"), Bezier("Bézier")
}

enum class TransitionType(val label: String) {
    None("None"),
    DipBlack("Dip Black"),
    Crossfade("Crossfade"),
    FlashWhite("Flash White"),
    SlideLeft("Slide Left"),
    ZoomBlur("Zoom Push"),
    WipeLeft("Wipe Left"),
    WipeUp("Wipe Up"),
    SpinIn("Spin Cut"),
    Reveal("Reveal"),
    GlitchCut("Glitch Cut"),
    CircleMask("Circle Wipe")
}

enum class MaskShape(val label: String) {
    None("None"),
    Circle("Circle"),
    RoundedRect("Rounded"),
    SplitH("Split H"),
    SplitV("Split V"),
    LinearGrad("Linear Grad"),
    RadialGrad("Radial Grad")
}

enum class BlendModeType(val label: String) {
    Normal("Normal"),
    Screen("Screen"),
    Multiply("Multiply"),
    Overlay("Overlay"),
    Add("Add")
}

enum class CaptionTemplate(val label: String) {
    Classic("Classic"),
    Boxed("Pill Box"),
    KaraokeHighlight("Karaoke"),
    NeonOutline("Neon Outline"),
    MinimalCinema("Cinema")
}

enum class VideoCodec(val label: String, val mimeType: String) {
    H264("H.264 (MP4)", "video/avc"),
    H265("H.265 (HEVC)", "video/hevc")
}

enum class CanvasBackgroundMode(val label: String) {
    Black("Black"),
    Solid("Solid Color"),
    Gradient("Gradient")
}

data class CanvasBackground(
    val mode: CanvasBackgroundMode = CanvasBackgroundMode.Black,
    val primaryColor: Int = 0xFF000000.toInt(),
    val secondaryColor: Int = 0xFF1A2342.toInt()
)

data class TimelineMarker(
    val id: Long,
    val timeMs: Long,
    val label: String = "Marker",
    val color: Int = 0xFFFFB84D.toInt(),
    val isBeat: Boolean = false
)

data class BeatAnalysisResult(
    val bpm: Int,
    val beatsMs: List<Long>
)

enum class MediaItemType(val label: String) { Video("Video"), Image("Photo"), Audio("Audio") }

data class MediaLibraryEntry(
    val uriString: String,
    val label: String,
    val type: MediaItemType,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val addedAtMs: Long = System.currentTimeMillis(),
    val isFavorite: Boolean = false
)

data class ExportHistoryEntry(
    val id: Long,
    val projectName: String,
    val uriString: String,
    val summary: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class MissingMediaRef(
    val kind: String, // "Clip", "PiP", "Audio"
    val itemId: Long,
    val label: String,
    val uriString: String
)

/** A transform keyframe. t is 0..1 of the clip's (output) duration. x,y in -1..1 frame units. */
data class Keyframe(
    val t: Float,
    val x: Float = 0f,
    val y: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val ease: Ease = Ease.Smooth,
    val cx1: Float = 0.42f,
    val cy1: Float = 0f,
    val cx2: Float = 0.58f,
    val cy2: Float = 1f
)

/** Volume automation point along an audio track. t is 0..1, gain is 0..2. */
data class VolumePoint(
    val t: Float,
    val gain: Float = 1f
)

/** Word timing inside a caption/subtitle layer (fractions 0..1 within the layer window). */
data class TimedWord(
    val word: String,
    val startFrac: Float,
    val endFrac: Float
)

data class AudioTrack(
    val id: Long,
    val uri: Uri,
    val name: String,
    val volume: Float = 1f,
    val offsetMs: Long = 0L,
    val trimStartMs: Long = 0L,
    val trimEndMs: Long = 0L, // 0 = auto / full remaining
    val durationMs: Long = 0L,
    val loop: Boolean = false,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val crossfadeMs: Long = 0L,
    val noiseReduction: Float = 0f,     // 0..1
    val voiceEnhance: Boolean = false,
    val duckingAmount: Float = 0f,      // 0..0.85 attenuation under primary/voiceover
    val eqBassDb: Float = 0f,           // -12..12 dB
    val eqMidDb: Float = 0f,            // -12..12 dB
    val eqTrebleDb: Float = 0f,         // -12..12 dB
    val volumePoints: List<VolumePoint> = emptyList(),
    val isVoiceover: Boolean = false,
    val muted: Boolean = false,
    val solo: Boolean = false,
    val pitch: Float = 1f,              // 0.5..2.0
    val speed: Float = 1f,              // 0.5..2.0
    val pan: Float = 0f,                // -1 left .. +1 right
    val echoAmount: Float = 0f,         // 0..0.85
    val delayMs: Long = 0L,             // fine audio sync nudge -500..+500 ms
    val compressorAmount: Float = 0f,   // 0..1 dynamics compressor
    val reverbAmount: Float = 0f        // 0..1 multi-tap studio reverb
)

/**
 * Evaluates a cubic Bézier curve P0=(0,0), P1=(x1,y1), P2=(x2,y2), P3=(1,1) at normalized progress [x].
 * Uses Newton-Raphson refinement with bisection fallback for monotonic accuracy.
 */
fun evalCubicBezier(x: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
    val clampedX = x.coerceIn(0f, 1f)
    if (clampedX <= 0f) return 0f
    if (clampedX >= 1f) return 1f
    val cx1 = x1.coerceIn(0f, 1f)
    val cx2 = x2.coerceIn(0f, 1f)
    fun sampleX(u: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * cx1 + 3f * inv * u * u * cx2 + u * u * u
    }
    fun sampleDx(u: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * cx1 + 6f * inv * u * (cx2 - cx1) + 3f * u * u * (1f - cx2)
    }
    fun sampleY(u: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * y1 + 3f * inv * u * u * y2 + u * u * u
    }

    var u = clampedX
    for (iter in 0 until 6) {
        val err = sampleX(u) - clampedX
        if (abs(err) < 1e-4f) break
        val dx = sampleDx(u)
        if (abs(dx) < 1e-5f) break
        u = (u - err / dx).coerceIn(0f, 1f)
    }
    if (abs(sampleX(u) - clampedX) > 1e-3f) {
        var lo = 0f
        var hi = 1f
        u = clampedX
        repeat(10) {
            val sx = sampleX(u)
            if (abs(sx - clampedX) < 1e-4f) return sampleY(u)
            if (sx < clampedX) lo = u else hi = u
            u = 0.5f * (lo + hi)
        }
    }
    return sampleY(u)
}

fun interpKeyframes(kfs: List<Keyframe>, t: Float): Keyframe {
    if (kfs.isEmpty()) return Keyframe(t)
    val sorted = if (kfs.size > 1) kfs.sortedBy { it.t } else kfs
    if (t <= sorted.first().t) return sorted.first().copy(t = t)
    if (t >= sorted.last().t) return sorted.last().copy(t = t)
    val i = sorted.indexOfLast { it.t <= t }
    val a = sorted[i]
    val b = sorted[i + 1]
    val rawF = ((t - a.t) / (b.t - a.t).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
    val f = when (a.ease) {
        Ease.Linear -> rawF
        Ease.Smooth -> rawF * rawF * (3f - 2f * rawF)
        Ease.EaseIn -> rawF * rawF
        Ease.EaseOut -> 1f - (1f - rawF) * (1f - rawF)
        Ease.Bezier -> evalCubicBezier(rawF, a.cx1, a.cy1, a.cx2, a.cy2)
    }
    fun l(x: Float, y: Float) = x + (y - x) * f
    return Keyframe(t, l(a.x, b.x), l(a.y, b.y), l(a.scale, b.scale), l(a.rotation, b.rotation), l(a.opacity, b.opacity), a.ease, a.cx1, a.cy1, a.cx2, a.cy2)
}

fun interpVolume(points: List<VolumePoint>, t: Float, baseVolume: Float): Float {
    if (points.isEmpty()) return baseVolume
    val sorted = points.sortedBy { it.t }
    if (t <= sorted.first().t) return sorted.first().gain * baseVolume
    if (t >= sorted.last().t) return sorted.last().gain * baseVolume
    val i = sorted.indexOfLast { it.t <= t }
    val a = sorted[i]
    val b = sorted[i + 1]
    val f = ((t - a.t) / (b.t - a.t).coerceAtLeast(0.0001f)).coerceIn(0f, 1f)
    return (a.gain + (b.gain - a.gain) * f) * baseVolume
}

enum class TextAnim(val label: String) {
    None("None"), Fade("Fade in"), Pop("Pop"), Bounce("Bounce"), SlideUp("Slide up"), Typewriter("Word pop")
}

enum class Aspect(val label: String, val ratio: Float?) {
    Original("Original", null), R9x16("9:16 Reels", 9f / 16f), R16x9("16:9 YouTube", 16f / 9f),
    R1x1("1:1", 1f), R4x5("4:5 Insta", 4f / 5f), R21x9("21:9 Cinema", 21f / 9f)
}

val FONT_NAMES = listOf(
    "plus_jakarta_sans",
    "space_grotesk",
    "playfair_display",
    "bebas_neue",
    "jetbrains_mono",
    "sans-serif-condensed"
)
val FONT_LABELS = listOf("Jakarta", "Grotesk", "Playfair", "Bebas", "Mono", "Narrow")

data class TextLayer(
    val id: Long,
    val text: String = "Your text",
    val color: Int = 0xFFFFFFFF.toInt(),
    val scale: Float = 1f,
    val x: Float = 0f,
    val y: Float = 0.6f,
    val bold: Boolean = true,
    val background: Boolean = false,
    val backgroundColor: Int = 0xCC0D0F16.toInt(),
    val outlineColor: Int = 0xFF000000.toInt(),
    val outlineWidth: Float = 0f,      // 0..10 px at base scale
    val shadowEnabled: Boolean = true,
    val font: Int = 0,
    val startFrac: Float = 0f,
    val endFrac: Float = 1f,
    val anim: TextAnim = TextAnim.None,
    val template: CaptionTemplate = CaptionTemplate.Classic,
    val words: List<TimedWord> = emptyList(),
    val letterSpacing: Float = 0f,     // -0.05..0.35 em
    val lineSpacing: Float = 1.15f,    // 0.9..2.0 multiplier
    val alignment: Int = 1,            // 0=Left, 1=Center, 2=Right
    val rotation: Float = 0f,          // -180..180 deg
    val gradientEndColor: Int? = null,
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val glowEnabled: Boolean = false,
    val keyframes: List<Keyframe> = emptyList()
)

/**
 * Picture-in-Picture overlay video or image track composited over the main timeline.
 * x, y are normalized NDC coordinates (-1..1, where 0,0 is center, +y is up).
 */
data class PipClip(
    val id: Long,
    val uri: Uri,
    val label: String = "PiP",
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val startMs: Long = 0L,
    val endMs: Long = durationMs,
    val offsetMs: Long = 0L,
    val isImage: Boolean = false,
    val x: Float = 0.45f,
    val y: Float = 0.45f,
    val scale: Float = 0.36f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val zIndex: Int = 1,
    val borderWidth: Float = 0.015f,        // normalized fraction of frame 0..0.06
    val borderColor: Int = 0xFFFFFFFF.toInt(),
    val cornerRadius: Float = 0.08f,        // normalized 0..0.5
    val shadowEnabled: Boolean = true,
    val volume: Float = 0.8f,
    val muted: Boolean = false,
    val speed: Float = 1f,
    val chromaKeyEnabled: Boolean = false,
    val chromaKeyColor: Int = 0xFF00FF00.toInt(),
    val chromaKeyTolerance: Float = 0.35f,
    val blendMode: BlendModeType = BlendModeType.Normal,
    val keyframes: List<Keyframe> = emptyList(),
    val visible: Boolean = true
) {
    val trimmedMs: Long get() = (endMs - startMs).coerceAtLeast(100L)
    val outputMs: Long get() = (trimmedMs / speed.coerceAtLeast(0.25f)).toLong().coerceAtLeast(100L)
    val timelineEndMs: Long get() = offsetMs + outputMs
}

data class ProjectInfo(val id: String, val name: String, val updated: Long, val clipCount: Int, val durationMs: Long)

data class Clip(
    val id: Long,
    val uri: Uri,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val startMs: Long = 0L,
    val endMs: Long = durationMs,
    val isImage: Boolean = false,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val rotation: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val zoom: Float = 1f,
    val cropL: Float = 0f,
    val cropR: Float = 0f,
    val cropT: Float = 0f,
    val cropB: Float = 0f,
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val hue: Float = 0f,
    // Extended Pro Color Grading
    val exposure: Float = 0f,           // -1..1 EV
    val whites: Float = 0f,             // -1..1
    val blacks: Float = 0f,             // -1..1
    val vibrance: Float = 0f,           // -1..1
    val tint: Float = 0f,               // -1..1 green-magenta
    val gamma: Float = 1f,              // 0.5..2.0
    val grain: Float = 0f,              // 0..1 film grain
    val colorFade: Float = 0f,          // 0..1 faded film blacks
    val redGain: Float = 1f,            // 0.5..1.5 RGB balance
    val greenGain: Float = 1f,          // 0.5..1.5
    val blueGain: Float = 1f,           // 0.5..1.5
    val shadowTintWarmth: Float = 0f,   // -1 cool teal .. +1 warm amber split tone
    val highlightTintWarmth: Float = 0f,// -1 cool .. +1 warm split tone
    // Core + Extended GPU FX
    val blur: Float = 0f,               // 0..1
    val sharpen: Float = 0f,            // 0..1
    val glow: Float = 0f,               // 0..1
    val vignette: Float = 0f,           // 0..1
    val shadows: Float = 0f,            // -1..1
    val highlights: Float = 0f,         // -1..1
    val chromaticAberration: Float = 0f,// 0..1
    val pixelation: Float = 0f,         // 0..1
    val glitch: Float = 0f,             // 0..1
    val lightLeak: Float = 0f,          // 0..1
    val posterize: Float = 0f,          // 0..1
    val vhs: Float = 0f,                // 0..1 retro VHS scanlines/bleed
    val motionBlur: Float = 0f,         // 0..1 directional motion blur
    // Chroma Key & Masking
    val chromaKeyEnabled: Boolean = false,
    val chromaKeyColor: Int = 0xFF00FF00.toInt(),
    val chromaKeyTolerance: Float = 0.35f,
    val maskShape: MaskShape = MaskShape.None,
    val maskFeather: Float = 0.05f,
    val maskInverted: Boolean = false,
    val maskExpansion: Float = 0f,      // -0.25..0.25
    // LUT & Preset
    val lutPath: String? = null,
    val lutName: String? = null,
    val lutIntensity: Float = 1f,
    val filter: Filter = Filter.None,
    val anim: Anim = Anim.None,
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val transitionType: TransitionType = TransitionType.None,
    val transitionMs: Long = 0L,
    val groupId: Long? = null,
    val reversed: Boolean = false,
    val originalUriBeforeReverse: String? = null,
    val layers: List<TextLayer> = emptyList(),
    val keyframes: List<Keyframe> = emptyList()
) {
    val trimmedMs: Long get() = (endMs - startMs).coerceAtLeast(100L)
    val outputMs: Long get() = (trimmedMs / speed.coerceAtLeast(0.25f)).toLong().coerceAtLeast(100L)
}

data class ClipAttributes(
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
    val warmth: Float,
    val hue: Float,
    val exposure: Float,
    val whites: Float,
    val blacks: Float,
    val vibrance: Float,
    val tint: Float,
    val gamma: Float,
    val grain: Float,
    val colorFade: Float,
    val redGain: Float = 1f,
    val greenGain: Float = 1f,
    val blueGain: Float = 1f,
    val shadowTintWarmth: Float = 0f,
    val highlightTintWarmth: Float = 0f,
    val blur: Float,
    val sharpen: Float,
    val glow: Float,
    val vignette: Float,
    val shadows: Float,
    val highlights: Float,
    val chromaticAberration: Float,
    val pixelation: Float,
    val glitch: Float,
    val lightLeak: Float,
    val posterize: Float,
    val vhs: Float = 0f,
    val motionBlur: Float = 0f,
    val filter: Filter,
    val lutPath: String?,
    val lutName: String?,
    val lutIntensity: Float
)

fun Clip.extractAttributes(): ClipAttributes = ClipAttributes(
    brightness, contrast, saturation, warmth, hue,
    exposure, whites, blacks, vibrance, tint, gamma, grain, colorFade,
    redGain, greenGain, blueGain, shadowTintWarmth, highlightTintWarmth,
    blur, sharpen, glow, vignette, shadows, highlights,
    chromaticAberration, pixelation, glitch, lightLeak, posterize, vhs, motionBlur,
    filter, lutPath, lutName, lutIntensity
)

fun Clip.applyAttributes(a: ClipAttributes): Clip = copy(
    brightness = a.brightness, contrast = a.contrast, saturation = a.saturation,
    warmth = a.warmth, hue = a.hue, exposure = a.exposure, whites = a.whites,
    blacks = a.blacks, vibrance = a.vibrance, tint = a.tint, gamma = a.gamma,
    grain = a.grain, colorFade = a.colorFade,
    redGain = a.redGain, greenGain = a.greenGain, blueGain = a.blueGain,
    shadowTintWarmth = a.shadowTintWarmth, highlightTintWarmth = a.highlightTintWarmth,
    blur = a.blur, sharpen = a.sharpen,
    glow = a.glow, vignette = a.vignette, shadows = a.shadows, highlights = a.highlights,
    chromaticAberration = a.chromaticAberration, pixelation = a.pixelation,
    glitch = a.glitch, lightLeak = a.lightLeak, posterize = a.posterize,
    vhs = a.vhs, motionBlur = a.motionBlur,
    filter = a.filter, lutPath = a.lutPath, lutName = a.lutName, lutIntensity = a.lutIntensity
)

data class ProjectSnapshot(
    val clips: List<Clip>,
    val pipClips: List<PipClip>,
    val audioTracks: List<AudioTrack>,
    val markers: List<TimelineMarker> = emptyList(),
    val aspect: Aspect,
    val fill: Boolean,
    val canvasBackground: CanvasBackground = CanvasBackground(),
    val selectedId: Long? = null,
    val selectedPipId: Long? = null,
    val selectedLayerId: Long? = null
)

data class ExportValidationResult(
    val valid: Boolean,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameRate: Int,
    val videoMime: String?,
    val audioMime: String?,
    val fileSizeBytes: Long,
    val summary: String
)

sealed class ExportState {
    object Idle : ExportState()
    data class Running(val progress: Float, val statusLabel: String = "Encoding video…") : ExportState()
    data class Done(val uri: Uri, val validation: ExportValidationResult? = null) : ExportState()
    data class Failed(val message: String, val recoverable: Boolean = true) : ExportState()
}

data class SilenceSegment(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class HighlightMoment(val timeMs: Long, val score: Float, val label: String)

private fun keyframesToJson(kfs: List<Keyframe>): JSONArray = JSONArray().apply {
    kfs.forEach { k ->
        put(JSONObject().apply {
            put("t", k.t.toDouble()); put("x", k.x.toDouble()); put("y", k.y.toDouble())
            put("s", k.scale.toDouble()); put("r", k.rotation.toDouble()); put("o", k.opacity.toDouble())
            put("e", k.ease.name)
            put("cx1", k.cx1.toDouble()); put("cy1", k.cy1.toDouble())
            put("cx2", k.cx2.toDouble()); put("cy2", k.cy2.toDouble())
        })
    }
}

private fun keyframesFromJson(arr: JSONArray?): List<Keyframe> {
    if (arr == null) return emptyList()
    val kfs = mutableListOf<Keyframe>()
    for (i in 0 until arr.length()) {
        val k = arr.getJSONObject(i)
        kfs += Keyframe(
            t = k.optDouble("t", 0.0).toFloat(),
            x = k.optDouble("x", 0.0).toFloat(),
            y = k.optDouble("y", 0.0).toFloat(),
            scale = k.optDouble("s", 1.0).toFloat(),
            rotation = k.optDouble("r", 0.0).toFloat(),
            opacity = k.optDouble("o", 1.0).toFloat(),
            ease = runCatching { Ease.valueOf(k.getString("e")) }.getOrDefault(Ease.Smooth),
            cx1 = k.optDouble("cx1", 0.42).toFloat(),
            cy1 = k.optDouble("cy1", 0.0).toFloat(),
            cx2 = k.optDouble("cx2", 0.58).toFloat(),
            cy2 = k.optDouble("cy2", 1.0).toFloat()
        )
    }
    return kfs.sortedBy { it.t }
}

fun TimelineMarker.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("t", timeMs); put("lbl", label); put("col", color); put("beat", isBeat)
}

fun markerFromJson(o: JSONObject): TimelineMarker = TimelineMarker(
    id = o.getLong("id"),
    timeMs = o.optLong("t", 0L),
    label = o.optString("lbl", "Marker"),
    color = o.optInt("col", 0xFFFFB84D.toInt()),
    isBeat = o.optBoolean("beat", false)
)

fun Clip.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("uri", uri.toString()); put("dur", durationMs); put("w", width); put("h", height)
    put("start", startMs); put("end", endMs); put("img", isImage)
    put("speed", speed.toDouble()); put("vol", volume.toDouble()); put("muted", muted)
    put("rot", rotation); put("fh", flipH); put("fv", flipV); put("zoom", zoom.toDouble())
    put("cl", cropL.toDouble()); put("cr", cropR.toDouble()); put("ct", cropT.toDouble()); put("cb", cropB.toDouble())
    put("br", brightness.toDouble()); put("co", contrast.toDouble()); put("sa", saturation.toDouble())
    put("wa", warmth.toDouble()); put("hue", hue.toDouble())
    put("exp", exposure.toDouble()); put("wh", whites.toDouble()); put("bl", blacks.toDouble())
    put("vib", vibrance.toDouble()); put("tint", tint.toDouble()); put("gam", gamma.toDouble())
    put("grain", grain.toDouble()); put("cfade", colorFade.toDouble())
    put("rg", redGain.toDouble()); put("gg", greenGain.toDouble()); put("bg", blueGain.toDouble())
    put("st", shadowTintWarmth.toDouble()); put("ht", highlightTintWarmth.toDouble())
    put("blur", blur.toDouble()); put("sharp", sharpen.toDouble()); put("glow", glow.toDouble())
    put("vig", vignette.toDouble()); put("shd", shadows.toDouble()); put("hl", highlights.toDouble())
    put("chrom", chromaticAberration.toDouble()); put("pix", pixelation.toDouble())
    put("glt", glitch.toDouble()); put("leak", lightLeak.toDouble()); put("post", posterize.toDouble())
    put("vhs", vhs.toDouble()); put("mblur", motionBlur.toDouble())
    put("ckOn", chromaKeyEnabled); put("ckCol", chromaKeyColor); put("ckTol", chromaKeyTolerance.toDouble())
    put("mask", maskShape.name); put("maskF", maskFeather.toDouble())
    put("maskInv", maskInverted); put("maskExp", maskExpansion.toDouble())
    if (lutPath != null) put("lutPath", lutPath)
    if (lutName != null) put("lutName", lutName)
    put("lutInt", lutIntensity.toDouble())
    put("filter", filter.name); put("anim", anim.name); put("fin", fadeInMs); put("fout", fadeOutMs)
    put("trType", transitionType.name); put("trMs", transitionMs)
    if (groupId != null) put("grp", groupId)
    put("rev", reversed)
    if (originalUriBeforeReverse != null) put("origRevUri", originalUriBeforeReverse)
    put("kf", keyframesToJson(keyframes))
    put("layers", JSONArray().apply {
        layers.forEach { l ->
            put(JSONObject().apply {
                put("id", l.id); put("text", l.text); put("color", l.color); put("scale", l.scale.toDouble())
                put("x", l.x.toDouble()); put("y", l.y.toDouble()); put("bold", l.bold)
                put("bg", l.background); put("bgCol", l.backgroundColor)
                put("outCol", l.outlineColor); put("outW", l.outlineWidth.toDouble()); put("shdw", l.shadowEnabled)
                put("font", l.font)
                put("sf", l.startFrac.toDouble()); put("ef", l.endFrac.toDouble()); put("anim", l.anim.name)
                put("tpl", l.template.name)
                put("ls", l.letterSpacing.toDouble()); put("lns", l.lineSpacing.toDouble())
                put("align", l.alignment); put("rot", l.rotation.toDouble())
                if (l.gradientEndColor != null) put("gradCol", l.gradientEndColor)
                if (l.customFontPath != null) put("cfPath", l.customFontPath)
                if (l.customFontName != null) put("cfName", l.customFontName)
                put("glow", l.glowEnabled)
                if (l.keyframes.isNotEmpty()) put("kf", keyframesToJson(l.keyframes))
                if (l.words.isNotEmpty()) {
                    put("words", JSONArray().apply {
                        l.words.forEach { w ->
                            put(JSONObject().apply {
                                put("w", w.word); put("s", w.startFrac.toDouble()); put("e", w.endFrac.toDouble())
                            })
                        }
                    })
                }
            })
        }
    })
}

fun clipFromJson(o: JSONObject): Clip {
    val layers = mutableListOf<TextLayer>()
    val arr = o.optJSONArray("layers")
    if (arr != null) for (i in 0 until arr.length()) {
        val l = arr.getJSONObject(i)
        val wList = mutableListOf<TimedWord>()
        val wArr = l.optJSONArray("words")
        if (wArr != null) for (wi in 0 until wArr.length()) {
            val wo = wArr.getJSONObject(wi)
            wList += TimedWord(wo.optString("w", ""), wo.optDouble("s", 0.0).toFloat(), wo.optDouble("e", 1.0).toFloat())
        }
        layers += TextLayer(
            id = l.getLong("id"), text = l.optString("text", ""), color = l.optInt("color", -1),
            scale = l.optDouble("scale", 1.0).toFloat(), x = l.optDouble("x", 0.0).toFloat(),
            y = l.optDouble("y", 0.6).toFloat(), bold = l.optBoolean("bold", true),
            background = l.optBoolean("bg", false),
            backgroundColor = l.optInt("bgCol", 0xCC0D0F16.toInt()),
            outlineColor = l.optInt("outCol", 0xFF000000.toInt()),
            outlineWidth = l.optDouble("outW", 0.0).toFloat(),
            shadowEnabled = l.optBoolean("shdw", true),
            font = l.optInt("font", 0),
            startFrac = l.optDouble("sf", 0.0).toFloat(), endFrac = l.optDouble("ef", 1.0).toFloat(),
            anim = runCatching { TextAnim.valueOf(l.getString("anim")) }.getOrDefault(TextAnim.None),
            template = runCatching { CaptionTemplate.valueOf(l.optString("tpl", "Classic")) }.getOrDefault(CaptionTemplate.Classic),
            words = wList,
            letterSpacing = l.optDouble("ls", 0.0).toFloat(),
            lineSpacing = l.optDouble("lns", 1.15).toFloat(),
            alignment = l.optInt("align", 1),
            rotation = l.optDouble("rot", 0.0).toFloat(),
            gradientEndColor = if (l.has("gradCol")) l.optInt("gradCol") else null,
            customFontPath = l.optString("cfPath", "").ifBlank { null },
            customFontName = l.optString("cfName", "").ifBlank { null },
            glowEnabled = l.optBoolean("glow", false),
            keyframes = keyframesFromJson(l.optJSONArray("kf"))
        )
    }
    return Clip(
        id = o.getLong("id"), uri = Uri.parse(o.getString("uri")), durationMs = o.getLong("dur"),
        width = o.getInt("w"), height = o.getInt("h"), startMs = o.getLong("start"), endMs = o.getLong("end"),
        isImage = o.optBoolean("img", false),
        speed = o.optDouble("speed", 1.0).toFloat(), volume = o.optDouble("vol", 1.0).toFloat(),
        muted = o.optBoolean("muted", false), rotation = o.optInt("rot", 0),
        flipH = o.optBoolean("fh", false), flipV = o.optBoolean("fv", false),
        zoom = o.optDouble("zoom", 1.0).toFloat(),
        cropL = o.optDouble("cl", 0.0).toFloat(), cropR = o.optDouble("cr", 0.0).toFloat(),
        cropT = o.optDouble("ct", 0.0).toFloat(), cropB = o.optDouble("cb", 0.0).toFloat(),
        brightness = o.optDouble("br", 0.0).toFloat(), contrast = o.optDouble("co", 0.0).toFloat(),
        saturation = o.optDouble("sa", 0.0).toFloat(), warmth = o.optDouble("wa", 0.0).toFloat(),
        hue = o.optDouble("hue", 0.0).toFloat(),
        exposure = o.optDouble("exp", 0.0).toFloat(),
        whites = o.optDouble("wh", 0.0).toFloat(),
        blacks = o.optDouble("bl", 0.0).toFloat(),
        vibrance = o.optDouble("vib", 0.0).toFloat(),
        tint = o.optDouble("tint", 0.0).toFloat(),
        gamma = o.optDouble("gam", 1.0).toFloat(),
        grain = o.optDouble("grain", 0.0).toFloat(),
        colorFade = o.optDouble("cfade", 0.0).toFloat(),
        redGain = o.optDouble("rg", 1.0).toFloat(),
        greenGain = o.optDouble("gg", 1.0).toFloat(),
        blueGain = o.optDouble("bg", 1.0).toFloat(),
        shadowTintWarmth = o.optDouble("st", 0.0).toFloat(),
        highlightTintWarmth = o.optDouble("ht", 0.0).toFloat(),
        blur = o.optDouble("blur", 0.0).toFloat(),
        sharpen = o.optDouble("sharp", 0.0).toFloat(),
        glow = o.optDouble("glow", 0.0).toFloat(),
        vignette = o.optDouble("vig", 0.0).toFloat(),
        shadows = o.optDouble("shd", 0.0).toFloat(),
        highlights = o.optDouble("hl", 0.0).toFloat(),
        chromaticAberration = o.optDouble("chrom", 0.0).toFloat(),
        pixelation = o.optDouble("pix", 0.0).toFloat(),
        glitch = o.optDouble("glt", 0.0).toFloat(),
        lightLeak = o.optDouble("leak", 0.0).toFloat(),
        posterize = o.optDouble("post", 0.0).toFloat(),
        vhs = o.optDouble("vhs", 0.0).toFloat(),
        motionBlur = o.optDouble("mblur", 0.0).toFloat(),
        chromaKeyEnabled = o.optBoolean("ckOn", false),
        chromaKeyColor = o.optInt("ckCol", 0xFF00FF00.toInt()),
        chromaKeyTolerance = o.optDouble("ckTol", 0.35).toFloat(),
        maskShape = runCatching { MaskShape.valueOf(o.optString("mask", "None")) }.getOrDefault(MaskShape.None),
        maskFeather = o.optDouble("maskF", 0.05).toFloat(),
        maskInverted = o.optBoolean("maskInv", false),
        maskExpansion = o.optDouble("maskExp", 0.0).toFloat(),
        lutPath = o.optString("lutPath", "").ifBlank { null },
        lutName = o.optString("lutName", "").ifBlank { null },
        lutIntensity = o.optDouble("lutInt", 1.0).toFloat(),
        filter = runCatching { Filter.valueOf(o.getString("filter")) }.getOrDefault(Filter.None),
        anim = runCatching { Anim.valueOf(o.getString("anim")) }.getOrDefault(Anim.None),
        fadeInMs = o.optLong("fin", 0L), fadeOutMs = o.optLong("fout", 0L),
        transitionType = runCatching { TransitionType.valueOf(o.optString("trType", "None")) }.getOrDefault(TransitionType.None),
        transitionMs = o.optLong("trMs", 0L),
        groupId = if (o.has("grp")) o.optLong("grp") else null,
        reversed = o.optBoolean("rev", false),
        originalUriBeforeReverse = o.optString("origRevUri", "").ifBlank { null },
        layers = layers,
        keyframes = keyframesFromJson(o.optJSONArray("kf"))
    )
}

fun PipClip.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("uri", uri.toString()); put("lbl", label)
    put("dur", durationMs); put("w", width); put("h", height)
    put("start", startMs); put("end", endMs); put("off", offsetMs); put("img", isImage)
    put("x", x.toDouble()); put("y", y.toDouble()); put("s", scale.toDouble())
    put("rot", rotation.toDouble()); put("op", opacity.toDouble()); put("z", zIndex)
    put("bw", borderWidth.toDouble()); put("bc", borderColor); put("cr", cornerRadius.toDouble())
    put("shdw", shadowEnabled); put("vol", volume.toDouble()); put("muted", muted); put("spd", speed.toDouble())
    put("ckOn", chromaKeyEnabled); put("ckCol", chromaKeyColor); put("ckTol", chromaKeyTolerance.toDouble())
    put("blend", blendMode.name)
    put("vis", visible)
    put("kf", keyframesToJson(keyframes))
}

fun pipFromJson(o: JSONObject): PipClip = PipClip(
    id = o.getLong("id"), uri = Uri.parse(o.getString("uri")), label = o.optString("lbl", "PiP"),
    durationMs = o.getLong("dur"), width = o.getInt("w"), height = o.getInt("h"),
    startMs = o.optLong("start", 0L), endMs = o.optLong("end", o.getLong("dur")),
    offsetMs = o.optLong("off", 0L), isImage = o.optBoolean("img", false),
    x = o.optDouble("x", 0.45).toFloat(), y = o.optDouble("y", 0.45).toFloat(),
    scale = o.optDouble("s", 0.36).toFloat(), rotation = o.optDouble("rot", 0.0).toFloat(),
    opacity = o.optDouble("op", 1.0).toFloat(), zIndex = o.optInt("z", 1),
    borderWidth = o.optDouble("bw", 0.015).toFloat(), borderColor = o.optInt("bc", 0xFFFFFFFF.toInt()),
    cornerRadius = o.optDouble("cr", 0.08).toFloat(), shadowEnabled = o.optBoolean("shdw", true),
    volume = o.optDouble("vol", 0.8).toFloat(), muted = o.optBoolean("muted", false),
    speed = o.optDouble("spd", 1.0).toFloat(),
    chromaKeyEnabled = o.optBoolean("ckOn", false),
    chromaKeyColor = o.optInt("ckCol", 0xFF00FF00.toInt()),
    chromaKeyTolerance = o.optDouble("ckTol", 0.35).toFloat(),
    blendMode = runCatching { BlendModeType.valueOf(o.optString("blend", "Normal")) }.getOrDefault(BlendModeType.Normal),
    keyframes = keyframesFromJson(o.optJSONArray("kf")),
    visible = o.optBoolean("vis", true)
)

fun AudioTrack.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("uri", uri.toString()); put("name", name); put("vol", volume.toDouble())
    put("off", offsetMs); put("trim", trimStartMs); put("trimE", trimEndMs); put("dur", durationMs)
    put("loop", loop); put("fin", fadeInMs); put("fout", fadeOutMs); put("xfade", crossfadeMs)
    put("nr", noiseReduction.toDouble()); put("ve", voiceEnhance); put("duck", duckingAmount.toDouble())
    put("eqB", eqBassDb.toDouble()); put("eqM", eqMidDb.toDouble()); put("eqT", eqTrebleDb.toDouble())
    put("vo", isVoiceover)
    put("muted", muted); put("solo", solo)
    put("pitch", pitch.toDouble()); put("spd", speed.toDouble())
    put("pan", pan.toDouble()); put("echo", echoAmount.toDouble()); put("delay", delayMs)
    put("comp", compressorAmount.toDouble()); put("revb", reverbAmount.toDouble())
    if (volumePoints.isNotEmpty()) {
        put("vpts", JSONArray().apply {
            volumePoints.forEach { vp ->
                put(JSONObject().apply { put("t", vp.t.toDouble()); put("g", vp.gain.toDouble()) })
            }
        })
    }
}

fun audioFromJson(o: JSONObject): AudioTrack {
    val pts = mutableListOf<VolumePoint>()
    val pArr = o.optJSONArray("vpts")
    if (pArr != null) for (i in 0 until pArr.length()) {
        val p = pArr.getJSONObject(i)
        pts += VolumePoint(p.optDouble("t", 0.0).toFloat(), p.optDouble("g", 1.0).toFloat())
    }
    return AudioTrack(
        id = o.getLong("id"), uri = Uri.parse(o.getString("uri")), name = o.optString("name", "Audio"),
        volume = o.optDouble("vol", 1.0).toFloat(), offsetMs = o.optLong("off", 0L),
        trimStartMs = o.optLong("trim", 0L), trimEndMs = o.optLong("trimE", 0L),
        durationMs = o.optLong("dur", 0L), loop = o.optBoolean("loop", false),
        fadeInMs = o.optLong("fin", 0L), fadeOutMs = o.optLong("fout", 0L), crossfadeMs = o.optLong("xfade", 0L),
        noiseReduction = o.optDouble("nr", 0.0).toFloat(), voiceEnhance = o.optBoolean("ve", false),
        duckingAmount = o.optDouble("duck", 0.0).toFloat(),
        eqBassDb = o.optDouble("eqB", 0.0).toFloat(), eqMidDb = o.optDouble("eqM", 0.0).toFloat(),
        eqTrebleDb = o.optDouble("eqT", 0.0).toFloat(),
        volumePoints = pts.sortedBy { it.t }, isVoiceover = o.optBoolean("vo", false),
        muted = o.optBoolean("muted", false), solo = o.optBoolean("solo", false),
        pitch = o.optDouble("pitch", 1.0).toFloat(), speed = o.optDouble("spd", 1.0).toFloat(),
        pan = o.optDouble("pan", 0.0).toFloat(), echoAmount = o.optDouble("echo", 0.0).toFloat(),
        delayMs = o.optLong("delay", 0L),
        compressorAmount = o.optDouble("comp", 0.0).toFloat(),
        reverbAmount = o.optDouble("revb", 0.0).toFloat()
    )
}
