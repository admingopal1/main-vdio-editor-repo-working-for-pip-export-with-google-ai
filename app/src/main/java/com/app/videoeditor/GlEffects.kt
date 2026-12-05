@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.graphics.Color
import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Parsed 3D Look-Up Table (.cube) stored as an unpacked N x (N*N) RGBA 2D texture
 * compatible with OpenGL ES 2.0 (no GLES 3.0 3D texture requirement).
 */
data class Lut3D(
    val name: String,
    val size: Int,
    val data: FloatArray // length = size * size * size * 3 (RGB in 0..1)
)

object LutParser {
    fun parseCube(text: String, name: String = "Custom LUT"): Lut3D? {
        var size = 0
        val values = ArrayList<Float>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.substringBefore('#').trim()
            if (line.isEmpty()) continue
            if (line.startsWith("LUT_3D_SIZE", ignoreCase = true)) {
                size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: return null
                continue
            }
            if (line.startsWith("TITLE", ignoreCase = true) ||
                line.startsWith("DOMAIN_", ignoreCase = true) ||
                line.startsWith("LUT_1D_SIZE", ignoreCase = true)
            ) continue
            val parts = line.split(Regex("\\s+"))
            if (parts.size >= 3) {
                val r = parts[0].toFloatOrNull() ?: continue
                val g = parts[1].toFloatOrNull() ?: continue
                val b = parts[2].toFloatOrNull() ?: continue
                values.add(r.coerceIn(0f, 1f))
                values.add(g.coerceIn(0f, 1f))
                values.add(b.coerceIn(0f, 1f))
            }
        }
        if (size < 2 || size > 65) return null
        val expected = size * size * size * 3
        if (values.size < expected) return null
        val arr = FloatArray(expected) { values[it] }
        return Lut3D(name, size, arr)
    }

    fun parseCubeFile(path: String, name: String? = null): Lut3D? = runCatching {
        val f = File(path)
        if (!f.exists()) return null
        parseCube(f.readText(), name ?: f.nameWithoutExtension)
    }.getOrNull()

    /** Converts a 3D LUT into an OpenGL ES 2.0 2D strip texture: width = N*N, height = N. */
    fun toRgbaBytes(lut: Lut3D): ByteArray {
        val n = lut.size
        val width = n * n
        val bytes = ByteArray(width * n * 4)
        var idx = 0
        for (b in 0 until n) {
            for (g in 0 until n) {
                for (r in 0 until n) {
                    val rr = (lut.data[idx++] * 255f).roundToInt().coerceIn(0, 255)
                    val gg = (lut.data[idx++] * 255f).roundToInt().coerceIn(0, 255)
                    val bb = (lut.data[idx++] * 255f).roundToInt().coerceIn(0, 255)
                    val x = b * n + r
                    val y = g
                    val out = (y * width + x) * 4
                    bytes[out] = rr.toByte()
                    bytes[out + 1] = gg.toByte()
                    bytes[out + 2] = bb.toByte()
                    bytes[out + 3] = 255.toByte()
                }
            }
        }
        return bytes
    }
}

private const val PASSTHROUGH_VERTEX_SHADER = """
#version 100
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = vec2(aFramePosition.x * 0.5 + 0.5, aFramePosition.y * 0.5 + 0.5);
}
"""

private const val CINEMATIC_GRADE_FRAGMENT_SHADER = """
#version 100
precision mediump float;
uniform sampler2D uTexSampler;
uniform sampler2D uLutSampler;
uniform vec2 uTexelSize;
uniform float uTimeSec;
uniform float uBlur;
uniform float uSharpen;
uniform float uGlow;
uniform float uVignette;
uniform float uShadows;
uniform float uHighlights;
uniform float uExposure;
uniform float uWhites;
uniform float uBlacks;
uniform float uVibrance;
uniform float uTint;
uniform float uGamma;
uniform float uGrain;
uniform float uColorFade;
uniform vec3 uRgbGain;
uniform float uSplitShadow;
uniform float uSplitHighlight;
uniform float uChromatic;
uniform float uPixelation;
uniform float uGlitch;
uniform float uLightLeak;
uniform float uPosterize;
uniform float uVhs;
uniform float uMotionBlur;
uniform float uChromaEnabled;
uniform vec3 uChromaKeyColor;
uniform float uChromaTol;
uniform int uMaskShape;
uniform float uMaskFeather;
uniform float uMaskInverted;
uniform float uMaskExpansion;
uniform float uLutEnabled;
uniform float uLutSize;
uniform float uLutIntensity;
uniform int uBlendMode;
varying vec2 vTexSamplingCoord;

float rand2d(vec2 co) {
  return fract(sin(dot(co, vec2(12.9898, 78.233))) * 43758.5453);
}

vec3 sampleLut(vec3 c, float n) {
  float slice = c.b * (n - 1.0);
  float s0 = floor(slice);
  float s1 = min(s0 + 1.0, n - 1.0);
  float frac = slice - s0;
  float u0 = (s0 * n + c.r * (n - 1.0) + 0.5) / (n * n);
  float u1 = (s1 * n + c.r * (n - 1.0) + 0.5) / (n * n);
  float v = (c.g * (n - 1.0) + 0.5) / n;
  vec3 c0 = texture2D(uLutSampler, vec2(u0, v)).rgb;
  vec3 c1 = texture2D(uLutSampler, vec2(u1, v)).rgb;
  return mix(c0, c1, frac);
}

void main() {
  vec2 uv = vTexSamplingCoord;

  // 0a. Pixelation / Mosaic coordinate quantization
  if (uPixelation > 0.005) {
    float blocks = mix(180.0, 18.0, clamp(uPixelation, 0.0, 1.0));
    uv = (floor(uv * blocks) + 0.5) / blocks;
  }

  // 0b. Scanline Glitch & VHS tracking wobble
  if (uGlitch > 0.005) {
    float band = floor(uv.y * 24.0);
    float trigger = step(1.0 - uGlitch * 0.45, rand2d(vec2(band, floor(uTimeSec * 14.0))));
    float jitter = (rand2d(vec2(band, uTimeSec)) - 0.5) * 0.14 * uGlitch * trigger;
    uv.x = clamp(uv.x + jitter, 0.0, 1.0);
  }
  if (uVhs > 0.005) {
    float wobble = sin(uv.y * 42.0 + uTimeSec * 9.0) * 0.004 * uVhs;
    float trackBar = smoothstep(0.94, 1.0, sin(uv.y * 6.0 - uTimeSec * 1.8)) * 0.018 * uVhs;
    uv.x = clamp(uv.x + wobble + trackBar, 0.0, 1.0);
  }

  vec4 base = texture2D(uTexSampler, uv);
  vec3 col = base.rgb;

  // 0c. Directional Motion Blur (5-tap velocity streak)
  if (uMotionBlur > 0.005) {
    vec2 mStep = vec2(uTexelSize.x * 16.0 * uMotionBlur, uTexelSize.y * 4.0 * uMotionBlur);
    vec3 mAcc = col;
    mAcc += texture2D(uTexSampler, clamp(uv - mStep * 2.0, 0.0, 1.0)).rgb;
    mAcc += texture2D(uTexSampler, clamp(uv - mStep, 0.0, 1.0)).rgb;
    mAcc += texture2D(uTexSampler, clamp(uv + mStep, 0.0, 1.0)).rgb;
    mAcc += texture2D(uTexSampler, clamp(uv + mStep * 2.0, 0.0, 1.0)).rgb;
    col = mAcc * 0.2;
  }

  // 0d. Chromatic Aberration / RGB Split & VHS chroma bleed
  float rgbOffset = max(uChromatic * 0.015, max(uGlitch * 0.01, uVhs * 0.007));
  if (rgbOffset > 0.0005) {
    vec2 dir = (uv - vec2(0.5)) * rgbOffset;
    col.r = texture2D(uTexSampler, clamp(uv + dir, 0.0, 1.0)).r;
    col.b = texture2D(uTexSampler, clamp(uv - dir, 0.0, 1.0)).b;
  }

  // 1. 9-tap Blur, Sharpen & Bloom / Glow
  if (uBlur > 0.001 || uGlow > 0.001 || uSharpen > 0.001) {
    float rad = max(1.0, uBlur * 6.0 + uGlow * 4.0);
    vec2 dx = vec2(uTexelSize.x * rad, 0.0);
    vec2 dy = vec2(0.0, uTexelSize.y * rad);
    vec3 avg = (
      texture2D(uTexSampler, uv - dx - dy).rgb +
      texture2D(uTexSampler, uv - dy).rgb +
      texture2D(uTexSampler, uv + dx - dy).rgb +
      texture2D(uTexSampler, uv - dx).rgb +
      col +
      texture2D(uTexSampler, uv + dx).rgb +
      texture2D(uTexSampler, uv - dx + dy).rgb +
      texture2D(uTexSampler, uv + dy).rgb +
      texture2D(uTexSampler, uv + dx + dy).rgb
    ) / 9.0;

    if (uBlur > 0.001) {
      col = mix(col, avg, clamp(uBlur, 0.0, 1.0));
    }
    if (uSharpen > 0.001) {
      vec3 detail = col - avg;
      col = clamp(col + detail * (uSharpen * 2.2), 0.0, 1.0);
    }
    if (uGlow > 0.001) {
      float lum = dot(avg, vec3(0.299, 0.587, 0.114));
      vec3 bloom = avg * smoothstep(0.45, 1.0, lum);
      col = clamp(col + bloom * (uGlow * 0.85), 0.0, 1.0);
    }
  }

  // 2. Pro Color Grading: Exposure, Gamma, Tint, Vibrance, Shadows/Highlights, Whites/Blacks, Fade
  if (abs(uExposure) > 0.001) {
    col *= pow(2.0, uExposure * 1.6);
  }
  if (abs(uTint) > 0.001) {
    col.g *= (1.0 - uTint * 0.18);
    col.r *= (1.0 + uTint * 0.09);
    col.b *= (1.0 + uTint * 0.09);
  }
  if (abs(uVibrance) > 0.001) {
    float lumV = dot(col, vec3(0.299, 0.587, 0.114));
    float maxC = max(col.r, max(col.g, col.b));
    float sat = maxC - min(col.r, min(col.g, col.b));
    float amt = uVibrance * (1.0 - sat);
    col = mix(vec3(lumV), col, clamp(1.0 + amt, 0.0, 2.0));
  }
  if (abs(uShadows) > 0.001 || abs(uHighlights) > 0.001 || abs(uWhites) > 0.001 || abs(uBlacks) > 0.001) {
    float lum = dot(clamp(col, 0.0, 1.0), vec3(0.299, 0.587, 0.114));
    float shadowMask = 1.0 - smoothstep(0.0, 0.55, lum);
    float highlightMask = smoothstep(0.45, 1.0, lum);
    float blackMask = 1.0 - smoothstep(0.0, 0.25, lum);
    float whiteMask = smoothstep(0.75, 1.0, lum);
    col += vec3(uShadows * 0.25 * shadowMask);
    col += vec3(uHighlights * 0.25 * highlightMask);
    col += vec3(uBlacks * 0.18 * blackMask);
    col += vec3(uWhites * 0.18 * whiteMask);
  }
  col *= uRgbGain;
  if (abs(uSplitShadow) > 0.005 || abs(uSplitHighlight) > 0.005) {
    float lumS = dot(clamp(col, 0.0, 1.0), vec3(0.299, 0.587, 0.114));
    float sMask = 1.0 - smoothstep(0.0, 0.55, lumS);
    float hMask = smoothstep(0.45, 1.0, lumS);
    vec3 shadowShift = vec3(uSplitShadow * 0.16, uSplitShadow * 0.04, -uSplitShadow * 0.16);
    vec3 highShift = vec3(uSplitHighlight * 0.16, uSplitHighlight * 0.05, -uSplitHighlight * 0.16);
    col += shadowShift * sMask + highShift * hMask;
  }
  col = clamp(col, 0.0, 1.0);
  if (abs(uGamma - 1.0) > 0.005) {
    col = pow(col, vec3(1.0 / max(0.3, uGamma)));
  }
  if (uColorFade > 0.001) {
    col = mix(col, max(col, vec3(0.11, 0.10, 0.12)), clamp(uColorFade, 0.0, 1.0) * 0.7);
  }
  if (uVhs > 0.005) {
    float scan = 1.0 - (0.22 * uVhs * (0.5 + 0.5 * sin(uv.y * 420.0)));
    float snow = (rand2d(uv * 2.0 + fract(uTimeSec * 3.0)) - 0.5) * 0.18 * uVhs;
    col = clamp(col * scan + vec3(snow), 0.0, 1.0);
  }

  // 3. 3D LUT color grading
  if (uLutEnabled > 0.5 && uLutSize >= 2.0) {
    vec3 graded = sampleLut(clamp(col, 0.0, 1.0), uLutSize);
    col = mix(col, graded, clamp(uLutIntensity, 0.0, 1.0));
  }

  // 4. Posterize / Stylized tone steps
  if (uPosterize > 0.005) {
    float levels = mix(24.0, 3.0, clamp(uPosterize, 0.0, 1.0));
    col = floor(col * levels + 0.5) / levels;
  }

  // 5. Light Leak (warm anamorphic edge flare)
  if (uLightLeak > 0.005) {
    float leakDist = length(uv - vec2(0.12, 0.85));
    float leakGlow = (1.0 - smoothstep(0.0, 0.85, leakDist)) * uLightLeak;
    col = clamp(col + vec3(1.0, 0.42, 0.14) * leakGlow * 0.85, 0.0, 1.0);
  }

  // 6. Film Grain
  if (uGrain > 0.005) {
    float g = (rand2d(uv + fract(uTimeSec)) - 0.5) * uGrain * 0.24;
    col = clamp(col + vec3(g), 0.0, 1.0);
  }

  // 7. Vignette
  if (uVignette > 0.001) {
    vec2 centered = uv - vec2(0.5);
    float dist = length(centered) * 1.4142;
    float vig = 1.0 - smoothstep(0.45, 1.15, dist) * uVignette * 0.85;
    col *= vig;
  }

  // 8. Chroma key with spill suppression
  float alpha = base.a;
  if (uChromaEnabled > 0.5) {
    float d = distance(col, uChromaKeyColor);
    float mask = smoothstep(uChromaTol * 0.55, uChromaTol, d);
    alpha *= mask;
    if (mask < 0.99) {
      float avgRB = 0.5 * (col.r + col.b);
      col.g = min(col.g, mix(avgRB, col.g, mask));
    }
  }

  // 9. Geometric & Gradient Masking (1=Circle, 2=RoundedRect, 3=SplitH, 4=SplitV, 5=LinearGrad, 6=RadialGrad)
  if (uMaskShape > 0) {
    float f = max(0.005, uMaskFeather);
    float m = 1.0;
    float exp = uMaskExpansion;
    if (uMaskShape == 1) {
      float r = length(uv - vec2(0.5));
      float rad = clamp(0.42 + exp, 0.05, 0.72);
      m = 1.0 - smoothstep(rad - f, rad + f, r);
    } else if (uMaskShape == 2) {
      vec2 halfB = vec2(clamp(0.36 + exp, 0.06, 0.49));
      vec2 q = abs(uv - vec2(0.5)) - halfB;
      float sd = length(max(q, 0.0)) - 0.1;
      m = 1.0 - smoothstep(-f, f, sd);
    } else if (uMaskShape == 3) {
      float edge = clamp(0.5 - exp, 0.05, 0.95);
      m = smoothstep(edge - f, edge + f, uv.y);
    } else if (uMaskShape == 4) {
      float edge = clamp(0.5 - exp, 0.05, 0.95);
      m = smoothstep(edge - f, edge + f, uv.x);
    } else if (uMaskShape == 5) {
      float center = clamp(0.5 + exp, 0.1, 0.9);
      m = smoothstep(center - 0.35 - f, center + 0.35 + f, uv.y);
    } else if (uMaskShape == 6) {
      float r = length(uv - vec2(0.5));
      float rad = clamp(0.48 + exp, 0.1, 0.85);
      m = 1.0 - smoothstep(0.08, rad + f, r);
    }
    if (uMaskInverted > 0.5) {
      m = 1.0 - m;
    }
    col *= m;
    alpha *= m;
  }

  // 10. PiP Blend Mode parity with Export.kt (1=Screen, 2=Add, 3=Multiply, 4=Overlay)
  if (uBlendMode > 0 && alpha > 0.001) {
    if (uBlendMode == 1) {
      float lumS = max(col.r, max(col.g, col.b));
      alpha *= lumS;
      col = clamp(col + (vec3(1.0) - col) * 0.25, 0.0, 1.0);
    } else if (uBlendMode == 2) {
      float lumA = clamp(dot(col, vec3(0.299, 0.587, 0.114)), 0.0, 1.0);
      alpha *= clamp(lumA * 1.15, 0.0, 1.0);
      col = clamp(col * 1.25, 0.0, 1.0);
    } else if (uBlendMode == 3) {
      float lumM = dot(col, vec3(0.299, 0.587, 0.114));
      alpha *= clamp(1.0 - lumM * 0.72, 0.12, 1.0);
      col = clamp(col * 0.78, 0.0, 1.0);
    } else if (uBlendMode == 4) {
      float lumO = dot(col, vec3(0.299, 0.587, 0.114));
      float contrast = abs(lumO - 0.5) * 2.0;
      alpha *= clamp(0.35 + 0.65 * contrast, 0.2, 1.0);
      col = clamp((col - vec3(0.5)) * 1.35 + vec3(0.5), 0.0, 1.0);
    }
  }

  gl_FragColor = vec4(col, alpha);
}
"""

/**
 * GPU fragment shader for advanced color grading, pro effects (chromatic aberration,
 * pixelation, glitch, light leak, posterize, grain), chroma key, masking (with invert/expand/gradient),
 * and 3D .cube LUT grading.
 */
class CinematicGradeGlEffect(
    private val blur: Float = 0f,
    private val sharpen: Float = 0f,
    private val glow: Float = 0f,
    private val vignette: Float = 0f,
    private val shadows: Float = 0f,
    private val highlights: Float = 0f,
    private val exposure: Float = 0f,
    private val whites: Float = 0f,
    private val blacks: Float = 0f,
    private val vibrance: Float = 0f,
    private val tint: Float = 0f,
    private val gamma: Float = 1f,
    private val grain: Float = 0f,
    private val colorFade: Float = 0f,
    private val redGain: Float = 1f,
    private val greenGain: Float = 1f,
    private val blueGain: Float = 1f,
    private val shadowTintWarmth: Float = 0f,
    private val highlightTintWarmth: Float = 0f,
    private val chromaticAberration: Float = 0f,
    private val pixelation: Float = 0f,
    private val glitch: Float = 0f,
    private val lightLeak: Float = 0f,
    private val posterize: Float = 0f,
    private val vhs: Float = 0f,
    private val motionBlur: Float = 0f,
    private val chromaKeyEnabled: Boolean = false,
    private val chromaKeyColor: Int = Color.GREEN,
    private val chromaKeyTolerance: Float = 0.35f,
    private val maskShape: MaskShape = MaskShape.None,
    private val maskFeather: Float = 0.05f,
    private val maskInverted: Boolean = false,
    private val maskExpansion: Float = 0f,
    private val lut: Lut3D? = null,
    private val lutIntensity: Float = 1f,
    private val blendMode: BlendModeType = BlendModeType.Normal
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return CinematicGradeShaderProgram(
            useHdr, blur, sharpen, glow, vignette, shadows, highlights,
            exposure, whites, blacks, vibrance, tint, gamma, grain, colorFade,
            redGain, greenGain, blueGain, shadowTintWarmth, highlightTintWarmth,
            chromaticAberration, pixelation, glitch, lightLeak, posterize, vhs, motionBlur,
            chromaKeyEnabled, chromaKeyColor, chromaKeyTolerance,
            maskShape, maskFeather, maskInverted, maskExpansion, lut, lutIntensity, blendMode
        )
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return blur <= 0.001f && sharpen <= 0.001f && glow <= 0.001f && vignette <= 0.001f &&
            abs(shadows) <= 0.001f && abs(highlights) <= 0.001f &&
            abs(exposure) <= 0.001f && abs(whites) <= 0.001f && abs(blacks) <= 0.001f &&
            abs(vibrance) <= 0.001f && abs(tint) <= 0.001f && abs(gamma - 1f) <= 0.005f &&
            grain <= 0.001f && colorFade <= 0.001f &&
            abs(redGain - 1f) <= 0.005f && abs(greenGain - 1f) <= 0.005f && abs(blueGain - 1f) <= 0.005f &&
            abs(shadowTintWarmth) <= 0.005f && abs(highlightTintWarmth) <= 0.005f &&
            chromaticAberration <= 0.001f && pixelation <= 0.001f &&
            glitch <= 0.001f && lightLeak <= 0.001f && posterize <= 0.001f &&
            vhs <= 0.001f && motionBlur <= 0.001f &&
            !chromaKeyEnabled && maskShape == MaskShape.None && lut == null &&
            blendMode == BlendModeType.Normal
    }
}

private class CinematicGradeShaderProgram(
    useHdr: Boolean,
    private val blur: Float,
    private val sharpen: Float,
    private val glow: Float,
    private val vignette: Float,
    private val shadows: Float,
    private val highlights: Float,
    private val exposure: Float,
    private val whites: Float,
    private val blacks: Float,
    private val vibrance: Float,
    private val tint: Float,
    private val gamma: Float,
    private val grain: Float,
    private val colorFade: Float,
    private val redGain: Float,
    private val greenGain: Float,
    private val blueGain: Float,
    private val shadowTintWarmth: Float,
    private val highlightTintWarmth: Float,
    private val chromaticAberration: Float,
    private val pixelation: Float,
    private val glitch: Float,
    private val lightLeak: Float,
    private val posterize: Float,
    private val vhs: Float,
    private val motionBlur: Float,
    private val chromaKeyEnabled: Boolean,
    private val chromaKeyColor: Int,
    private val chromaKeyTolerance: Float,
    private val maskShape: MaskShape,
    private val maskFeather: Float,
    private val maskInverted: Boolean,
    private val maskExpansion: Float,
    private val lut: Lut3D?,
    private val lutIntensity: Float,
    private val blendMode: BlendModeType
) : BaseGlShaderProgram(useHdr, 1) {

    private val glProgram = GlProgram(PASSTHROUGH_VERTEX_SHADER, CINEMATIC_GRADE_FRAGMENT_SHADER)
    private var outW = 1
    private var outH = 1
    private var lutTexId = 0

    init {
        glProgram.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        )
        if (lut != null) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            lutTexId = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            val rgba = LutParser.toRgbaBytes(lut)
            val buf = ByteBuffer.allocateDirect(rgba.size).apply { put(rgba); position(0) }
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA,
                lut.size * lut.size, lut.size, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf
            )
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        outW = inputWidth.coerceAtLeast(1)
        outH = inputHeight.coerceAtLeast(1)
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setSamplerTexIdUniform("uLutSampler", if (lutTexId != 0) lutTexId else inputTexId, 1)
        glProgram.setFloatsUniform("uTexelSize", floatArrayOf(1f / outW, 1f / outH))
        glProgram.setFloatUniform("uTimeSec", (presentationTimeUs / 1_000_000f) % 100f)
        glProgram.setFloatUniform("uBlur", blur)
        glProgram.setFloatUniform("uSharpen", sharpen)
        glProgram.setFloatUniform("uGlow", glow)
        glProgram.setFloatUniform("uVignette", vignette)
        glProgram.setFloatUniform("uShadows", shadows)
        glProgram.setFloatUniform("uHighlights", highlights)
        glProgram.setFloatUniform("uExposure", exposure)
        glProgram.setFloatUniform("uWhites", whites)
        glProgram.setFloatUniform("uBlacks", blacks)
        glProgram.setFloatUniform("uVibrance", vibrance)
        glProgram.setFloatUniform("uTint", tint)
        glProgram.setFloatUniform("uGamma", gamma)
        glProgram.setFloatUniform("uGrain", grain)
        glProgram.setFloatUniform("uColorFade", colorFade)
        glProgram.setFloatsUniform("uRgbGain", floatArrayOf(redGain, greenGain, blueGain))
        glProgram.setFloatUniform("uSplitShadow", shadowTintWarmth)
        glProgram.setFloatUniform("uSplitHighlight", highlightTintWarmth)
        glProgram.setFloatUniform("uChromatic", chromaticAberration)
        glProgram.setFloatUniform("uPixelation", pixelation)
        glProgram.setFloatUniform("uGlitch", glitch)
        glProgram.setFloatUniform("uLightLeak", lightLeak)
        glProgram.setFloatUniform("uPosterize", posterize)
        glProgram.setFloatUniform("uVhs", vhs)
        glProgram.setFloatUniform("uMotionBlur", motionBlur)
        glProgram.setFloatUniform("uChromaEnabled", if (chromaKeyEnabled) 1f else 0f)
        glProgram.setFloatsUniform(
            "uChromaKeyColor",
            floatArrayOf(
                Color.red(chromaKeyColor) / 255f,
                Color.green(chromaKeyColor) / 255f,
                Color.blue(chromaKeyColor) / 255f
            )
        )
        glProgram.setFloatUniform("uChromaTol", chromaKeyTolerance)
        glProgram.setIntUniform(
            "uMaskShape",
            when (maskShape) {
                MaskShape.None -> 0
                MaskShape.Circle -> 1
                MaskShape.RoundedRect -> 2
                MaskShape.SplitH -> 3
                MaskShape.SplitV -> 4
                MaskShape.LinearGrad -> 5
                MaskShape.RadialGrad -> 6
            }
        )
        glProgram.setFloatUniform("uMaskFeather", maskFeather)
        glProgram.setFloatUniform("uMaskInverted", if (maskInverted) 1f else 0f)
        glProgram.setFloatUniform("uMaskExpansion", maskExpansion)
        glProgram.setFloatUniform("uLutEnabled", if (lut != null && lutTexId != 0) 1f else 0f)
        glProgram.setFloatUniform("uLutSize", (lut?.size ?: 0).toFloat())
        glProgram.setFloatUniform("uLutIntensity", lutIntensity)
        glProgram.setIntUniform(
            "uBlendMode",
            when (blendMode) {
                BlendModeType.Normal -> 0
                BlendModeType.Screen -> 1
                BlendModeType.Add -> 2
                BlendModeType.Multiply -> 3
                BlendModeType.Overlay -> 4
            }
        )
        glProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun release() {
        super.release()
        if (lutTexId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(lutTexId), 0)
            lutTexId = 0
        }
        glProgram.delete()
    }
}
