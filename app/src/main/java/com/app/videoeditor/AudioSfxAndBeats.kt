package com.app.videoeditor

import android.content.Context
import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Built-in royalty-free procedural Sound Effects (SFX) synthesizer.
 * Generates genuine 44.1 kHz stereo 16-bit PCM WAV files on disk with zero network or licensing dependencies.
 */
enum class BuiltInSfx(val id: String, val label: String, val durationMs: Long, val category: String) {
    Whoosh("sfx_whoosh", "Whoosh Transition", 750L, "Transition"),
    SubBoom("sfx_boom", "Cinematic Sub Boom", 1200L, "Impact"),
    PopClick("sfx_pop", "UI Pop", 220L, "Accent"),
    GlitchZap("sfx_glitch", "Glitch Zap", 480L, "FX"),
    ChimeDing("sfx_chime", "Sparkle Chime", 900L, "Accent"),
    CinematicRiser("sfx_riser", "Tension Riser", 2000L, "Transition"),
    ShutterSnap("sfx_shutter", "Camera Shutter", 260L, "FX")
}

object BuiltInSfxGenerator {
    private const val SAMPLE_RATE = 44100
    private const val CHANNELS = 2

    fun ensureSfxFile(ctx: Context, sfx: BuiltInSfx): File {
        val dir = File(ctx.filesDir, "sfx").apply { mkdirs() }
        val target = File(dir, "${sfx.id}.wav")
        if (target.exists() && target.length() > 100L) return target
        synthesizeToWav(sfx, target)
        return target
    }

    fun synthesizeToWav(sfx: BuiltInSfx, outFile: File) {
        val totalFrames = ((SAMPLE_RATE * sfx.durationMs) / 1000L).toInt().coerceAtLeast(100)
        val pcm = ShortArray(totalFrames * CHANNELS)
        val rng = Random(sfx.id.hashCode())
        var lpState = 0.0
        var phase = 0.0

        for (i in 0 until totalFrames) {
            val t = i.toDouble() / SAMPLE_RATE
            val norm = i.toDouble() / totalFrames.toDouble()
            val sample: Double = when (sfx) {
                BuiltInSfx.Whoosh -> {
                    val env = sin(PI * norm).let { it * it }
                    val noise = rng.nextDouble(-1.0, 1.0)
                    val cutoff = 0.04 + 0.35 * sin(PI * norm)
                    lpState += cutoff * (noise - lpState)
                    val sweep = sin(2.0 * PI * (180.0 + 520.0 * sin(PI * norm)) * t) * 0.25
                    (lpState * 0.85 + sweep) * env * 0.9
                }
                BuiltInSfx.SubBoom -> {
                    val freq = 135.0 * exp(-4.8 * norm) + 36.0
                    phase += 2.0 * PI * freq / SAMPLE_RATE
                    val env = exp(-3.5 * norm) * (1.0 - exp(-90.0 * t))
                    val punch = sin(phase) * 0.88 + sin(phase * 2.0) * 0.18
                    punch * env
                }
                BuiltInSfx.PopClick -> {
                    val freq = 260.0 + 780.0 * exp(-22.0 * t)
                    phase += 2.0 * PI * freq / SAMPLE_RATE
                    val env = exp(-20.0 * t) * (1.0 - exp(-220.0 * t))
                    sin(phase) * env * 0.95
                }
                BuiltInSfx.GlitchZap -> {
                    val stepped = ((norm * 18.0).toInt() % 5)
                    val freq = 190.0 + stepped * 210.0 + rng.nextDouble(-40.0, 40.0)
                    phase += 2.0 * PI * freq / SAMPLE_RATE
                    val sq = if (sin(phase) >= 0.0) 0.7 else -0.7
                    val env = exp(-4.5 * norm) * (if ((i / 600) % 2 == 0) 1.0 else 0.35)
                    (sq * 0.65 + rng.nextDouble(-0.35, 0.35)) * env * 0.75
                }
                BuiltInSfx.ChimeDing -> {
                    val env = exp(-4.2 * t) * (1.0 - exp(-180.0 * t))
                    val f1 = sin(2.0 * PI * 1046.5 * t) * 0.55
                    val f2 = sin(2.0 * PI * 1568.0 * t) * 0.30
                    val f3 = sin(2.0 * PI * 2093.0 * t) * 0.15
                    (f1 + f2 + f3) * env
                }
                BuiltInSfx.CinematicRiser -> {
                    val freq = 90.0 + 680.0 * (norm * norm)
                    phase += 2.0 * PI * freq / SAMPLE_RATE
                    val noise = rng.nextDouble(-1.0, 1.0)
                    lpState += (0.03 + 0.25 * norm) * (noise - lpState)
                    val env = (norm * norm) * (1.0 - if (norm > 0.96) (norm - 0.96) / 0.04 else 0.0)
                    (sin(phase) * 0.5 + sin(phase * 1.5) * 0.25 + lpState * 0.45) * env * 0.85
                }
                BuiltInSfx.ShutterSnap -> {
                    val burst1 = if (t < 0.035) exp(-110.0 * t) else 0.0
                    val burst2 = if (t in 0.065..0.14) exp(-95.0 * (t - 0.065)) else 0.0
                    val noise = rng.nextDouble(-1.0, 1.0)
                    val click = sin(2.0 * PI * 1400.0 * t) * 0.35
                    (noise * 0.7 + click) * (burst1 + burst2 * 0.75) * 0.9
                }
            }
            val s16 = (sample.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
            pcm[i * 2] = s16
            pcm[i * 2 + 1] = s16
        }

        outFile.parentFile?.mkdirs()
        val dataLen = pcm.size * 2
        BufferedOutputStream(outFile.outputStream()).use { out ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray())
            header.putInt(36 + dataLen)
            header.put("WAVE".toByteArray())
            header.put("fmt ".toByteArray())
            header.putInt(16)
            header.putShort(1) // PCM
            header.putShort(CHANNELS.toShort())
            header.putInt(SAMPLE_RATE)
            header.putInt(SAMPLE_RATE * CHANNELS * 2)
            header.putShort((CHANNELS * 2).toShort())
            header.putShort(16)
            header.put("data".toByteArray())
            header.putInt(dataLen)
            out.write(header.array())

            val byteBuf = ByteBuffer.allocate(minOf(dataLen, 65536)).order(ByteOrder.LITTLE_ENDIAN)
            var idx = 0
            while (idx < pcm.size) {
                byteBuf.clear()
                while (idx < pcm.size && byteBuf.remaining() >= 2) {
                    byteBuf.putShort(pcm[idx++])
                }
                out.write(byteBuf.array(), 0, byteBuf.position())
            }
        }
    }
}
