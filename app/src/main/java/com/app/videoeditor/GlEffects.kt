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
        // Standard .cube ordering: R varies fastest, then G, then B.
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
uniform float uBlur;
uniform float uSharpen;
uniform float uGlow;
uniform float uVignette;
uniform float uShadows;
uniform float uHighlights;
uniform float uChromaEnabled;
uniform vec3 uChromaKeyColor;
uniform float uChromaTol;
uniform int uMaskShape;
uniform float uMaskFeather;
uniform float uLutEnabled;
uniform float uLutSize;
uniform float uLutIntensity;
varying vec2 vTexSamplingCoord;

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
  vec4 base = texture2D(uTexSampler, uv);
  vec3 col = base.rgb;

  // 1. 9-tap separable-style box blur / bloom basis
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

  // 2. Shadows and highlights tonal lift
  if (abs(uShadows) > 0.001 || abs(uHighlights) > 0.001) {
    float lum = dot(col, vec3(0.299, 0.587, 0.114));
    float shadowMask = (1.0 - smoothstep(0.0, 0.55, lum));
    float highlightMask = smoothstep(0.45, 1.0, lum);
    col += vec3(uShadows * 0.25 * shadowMask);
    col += vec3(uHighlights * 0.25 * highlightMask);
    col = clamp(col, 0.0, 1.0);
  }

  // 3. 3D LUT color grading
  if (uLutEnabled > 0.5 && uLutSize >= 2.0) {
    vec3 graded = sampleLut(clamp(col, 0.0, 1.0), uLutSize);
    col = mix(col, graded, clamp(uLutIntensity, 0.0, 1.0));
  }

  // 4. Vignette
  if (uVignette > 0.001) {
    vec2 centered = uv - vec2(0.5);
    float dist = length(centered) * 1.4142;
    float vig = 1.0 - smoothstep(0.45, 1.15, dist) * uVignette * 0.85;
    col *= vig;
  }

  // 5. Chroma key (green/blue/custom screen removal with spill suppression)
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

  // 6. Geometric masking (1=Circle, 2=RoundedRect, 3=SplitH, 4=SplitV)
  if (uMaskShape > 0) {
    float f = max(0.005, uMaskFeather);
    float m = 1.0;
    if (uMaskShape == 1) {
      float r = length(uv - vec2(0.5));
      m = 1.0 - smoothstep(0.42 - f, 0.42 + f, r);
    } else if (uMaskShape == 2) {
      vec2 q = abs(uv - vec2(0.5)) - vec2(0.36, 0.36);
      float sd = length(max(q, 0.0)) - 0.1;
      m = 1.0 - smoothstep(-f, f, sd);
    } else if (uMaskShape == 3) {
      m = smoothstep(0.5 - f, 0.5 + f, uv.y);
    } else if (uMaskShape == 4) {
      m = smoothstep(0.5 - f, 0.5 + f, uv.x);
    }
    col *= m;
    alpha *= m;
  }

  gl_FragColor = vec4(col, alpha);
}
"""

/**
 * GPU fragment shader for advanced color grading, blur, sharpen, glow, vignette,
 * shadows/highlights, chroma key, masking, and 3D .cube LUT grading.
 */
class CinematicGradeGlEffect(
    private val blur: Float = 0f,
    private val sharpen: Float = 0f,
    private val glow: Float = 0f,
    private val vignette: Float = 0f,
    private val shadows: Float = 0f,
    private val highlights: Float = 0f,
    private val chromaKeyEnabled: Boolean = false,
    private val chromaKeyColor: Int = Color.GREEN,
    private val chromaKeyTolerance: Float = 0.35f,
    private val maskShape: MaskShape = MaskShape.None,
    private val maskFeather: Float = 0.05f,
    private val lut: Lut3D? = null,
    private val lutIntensity: Float = 1f
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return CinematicGradeShaderProgram(
            useHdr, blur, sharpen, glow, vignette, shadows, highlights,
            chromaKeyEnabled, chromaKeyColor, chromaKeyTolerance, maskShape, maskFeather, lut, lutIntensity
        )
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return blur <= 0.001f && sharpen <= 0.001f && glow <= 0.001f && vignette <= 0.001f &&
            kotlin.math.abs(shadows) <= 0.001f && kotlin.math.abs(highlights) <= 0.001f &&
            !chromaKeyEnabled && maskShape == MaskShape.None && lut == null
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
    private val chromaKeyEnabled: Boolean,
    private val chromaKeyColor: Int,
    private val chromaKeyTolerance: Float,
    private val maskShape: MaskShape,
    private val maskFeather: Float,
    private val lut: Lut3D?,
    private val lutIntensity: Float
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
        glProgram.setFloatUniform("uBlur", blur)
        glProgram.setFloatUniform("uSharpen", sharpen)
        glProgram.setFloatUniform("uGlow", glow)
        glProgram.setFloatUniform("uVignette", vignette)
        glProgram.setFloatUniform("uShadows", shadows)
        glProgram.setFloatUniform("uHighlights", highlights)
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
            }
        )
        glProgram.setFloatUniform("uMaskFeather", maskFeather)
        glProgram.setFloatUniform("uLutEnabled", if (lut != null && lutTexId != 0) 1f else 0f)
        glProgram.setFloatUniform("uLutSize", (lut?.size ?: 0).toFloat())
        glProgram.setFloatUniform("uLutIntensity", lutIntensity)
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

private const val PIP_FRAME_FRAGMENT_SHADER = """
#version 100
precision mediump float;
uniform sampler2D uTexSampler;
uniform float uCornerRadius;
uniform float uBorderWidth;
uniform vec3 uBorderColor;
uniform float uShadowEnabled;
uniform float uChromaEnabled;
uniform vec3 uChromaKeyColor;
uniform float uChromaTol;
varying vec2 vTexSamplingCoord;

float roundedBoxSdf(vec2 p, vec2 b, float r) {
  vec2 q = abs(p) - b + vec2(r);
  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
  vec2 uv = vTexSamplingCoord;
  float pad = uShadowEnabled > 0.5 ? 0.05 : 0.0;
  vec2 innerUv = (uv - vec2(pad)) / (1.0 - 2.0 * pad);
  vec2 halfSize = vec2(0.5 - pad);
  float r = clamp(uCornerRadius, 0.0, 0.45) * (1.0 - 2.0 * pad);
  float d = roundedBoxSdf(uv - vec2(0.5), halfSize, r);

  // Soft shadow outside the rounded PiP card
  if (d > 0.0) {
    if (uShadowEnabled > 0.5) {
      float shadowD = roundedBoxSdf(uv - vec2(0.515, 0.485), halfSize, r);
      float shadowA = (1.0 - smoothstep(0.0, 0.05, shadowD)) * 0.45;
      gl_FragColor = vec4(0.0, 0.0, 0.0, shadowA);
    } else {
      gl_FragColor = vec4(0.0, 0.0, 0.0, 0.0);
    }
    return;
  }

  float edgeAlpha = 1.0 - smoothstep(-0.008, 0.0, d);
  if (uBorderWidth > 0.001 && d > -uBorderWidth) {
    gl_FragColor = vec4(uBorderColor, edgeAlpha);
    return;
  }

  vec4 tex = texture2D(uTexSampler, clamp(innerUv, 0.0, 1.0));
  vec3 col = tex.rgb;
  float alpha = tex.a * edgeAlpha;

  if (uChromaEnabled > 0.5) {
    float cd = distance(col, uChromaKeyColor);
    float mask = smoothstep(uChromaTol * 0.55, uChromaTol, cd);
    alpha *= mask;
  }

  gl_FragColor = vec4(col, alpha);
}
"""

/**
 * GPU fragment shader applied to PiP overlay video/image sequences so rounded corners,
 * colored borders, drop shadows, and green-screen transparency appear in the exported MP4.
 */
class PipFrameGlEffect(
    private val cornerRadius: Float,
    private val borderWidth: Float,
    private val borderColor: Int,
    private val shadowEnabled: Boolean,
    private val chromaKeyEnabled: Boolean = false,
    private val chromaKeyColor: Int = Color.GREEN,
    private val chromaKeyTolerance: Float = 0.35f
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        return PipFrameShaderProgram(
            useHdr, cornerRadius, borderWidth, borderColor, shadowEnabled,
            chromaKeyEnabled, chromaKeyColor, chromaKeyTolerance
        )
    }

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean {
        return cornerRadius <= 0.001f && borderWidth <= 0.001f && !shadowEnabled && !chromaKeyEnabled
    }
}

private class PipFrameShaderProgram(
    useHdr: Boolean,
    private val cornerRadius: Float,
    private val borderWidth: Float,
    private val borderColor: Int,
    private val shadowEnabled: Boolean,
    private val chromaKeyEnabled: Boolean,
    private val chromaKeyColor: Int,
    private val chromaKeyTolerance: Float
) : BaseGlShaderProgram(useHdr, 1) {

    private val glProgram = GlProgram(PASSTHROUGH_VERTEX_SHADER, PIP_FRAME_FRAGMENT_SHADER)

    init {
        glProgram.setBufferAttribute(
            "aFramePosition",
            GlUtil.getNormalizedCoordinateBounds(),
            GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE
        )
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size =
        Size(inputWidth.coerceAtLeast(1), inputHeight.coerceAtLeast(1))

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        glProgram.use()
        glProgram.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
        glProgram.setFloatUniform("uCornerRadius", cornerRadius)
        glProgram.setFloatUniform("uBorderWidth", borderWidth)
        glProgram.setFloatsUniform(
            "uBorderColor",
            floatArrayOf(
                Color.red(borderColor) / 255f,
                Color.green(borderColor) / 255f,
                Color.blue(borderColor) / 255f
            )
        )
        glProgram.setFloatUniform("uShadowEnabled", if (shadowEnabled) 1f else 0f)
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
        glProgram.bindAttributesAndUniforms()
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    override fun release() {
        super.release()
        glProgram.delete()
    }
}
