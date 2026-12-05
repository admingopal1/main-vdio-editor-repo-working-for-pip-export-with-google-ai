@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.media.AudioFormat as AndroidAudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Canonical sample rate (44.1 kHz stereo PCM-16) used when mixing multi-track audio in Media3 Transformer. */
const val EXPORT_MIX_SAMPLE_RATE_HZ = 44_100
const val EXPORT_MIX_CHANNELS = 2

/**
 * Decodes an audio file and returns loudness peaks (0..1), one value per 100 ms.
 * Includes a compact binary disk cache in `cacheDir/waveforms/` so re-opening projects
 * renders waveforms instantly without re-decoding media streams.
 */
object Waveform {
    private const val CACHE_MAGIC = 0x57463031 // "WF01"
    private const val MAX_CACHE_FILES = 64

    fun cacheKeyFor(ctx: Context, uri: Uri, bucketMs: Int): String {
        val meta = runCatching {
            if (uri.scheme == "file") {
                val f = File(uri.path ?: "")
                "${f.length()}_${f.lastModified()}"
            } else {
                ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length.toString() } ?: "0"
            }
        }.getOrDefault("0")
        val raw = "${uri}|$bucketMs|$meta"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    fun readCached(ctx: Context, uri: Uri, bucketMs: Int = 100): FloatArray? {
        val dir = File(ctx.cacheDir, "waveforms")
        val file = File(dir, "${cacheKeyFor(ctx, uri, bucketMs)}.wf")
        if (!file.exists() || file.length() < 8L) return null
        return runCatching {
            DataInputStream(BufferedInputStream(file.inputStream())).use { dis ->
                if (dis.readInt() != CACHE_MAGIC) return@runCatching null
                val count = dis.readInt()
                if (count < 0 || count > 200_000) return@runCatching null
                FloatArray(count) { dis.readFloat() }
            }
        }.getOrNull()
    }

    fun writeCached(ctx: Context, uri: Uri, peaks: FloatArray, bucketMs: Int = 100) {
        val dir = File(ctx.cacheDir, "waveforms").apply { mkdirs() }
        val file = File(dir, "${cacheKeyFor(ctx, uri, bucketMs)}.wf")
        runCatching {
            DataOutputStream(BufferedOutputStream(file.outputStream())).use { dos ->
                dos.writeInt(CACHE_MAGIC)
                dos.writeInt(peaks.size)
                for (p in peaks) dos.writeFloat(p)
            }
            val files = dir.listFiles() ?: return@runCatching
            if (files.size > MAX_CACHE_FILES) {
                files.sortedBy { it.lastModified() }
                    .take(files.size - MAX_CACHE_FILES)
                    .forEach { runCatching { it.delete() } }
            }
        }
    }

    fun computeCached(ctx: Context, uri: Uri, bucketMs: Int = 100, maxMinutes: Int = 15): FloatArray? {
        readCached(ctx, uri, bucketMs)?.let { return it }
        val computed = compute(ctx, uri, bucketMs, maxMinutes) ?: return null
        writeCached(ctx, uri, computed, bucketMs)
        return computed
    }

    fun compute(ctx: Context, uri: Uri, bucketMs: Int = 100, maxMinutes: Int = 15): FloatArray? {
        val ex = MediaExtractor()
        var pfd: ParcelFileDescriptor? = null
        var codec: MediaCodec? = null
        try {
            try {
                ex.setDataSource(ctx, uri, null)
            } catch (_: Exception) {
                pfd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return null
                ex.setDataSource(pfd.fileDescriptor)
            }
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { track = i; format = f; break }
            }
            if (track < 0 || format == null) return null
            ex.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()

            val info = MediaCodec.BufferInfo()
            val peaks = ArrayList<Float>()
            var bucketMax = 0f
            var frames = 0L
            var bucketFrames = sampleRate.toLong() * bucketMs / 1000L
            var inputDone = false
            var done = false
            val limit = maxMinutes * 60_000 / bucketMs

            while (!done && peaks.size < limit) {
                if (!inputDone) {
                    val ib = c.dequeueInputBuffer(5_000)
                    if (ib >= 0) {
                        val buf: ByteBuffer = c.getInputBuffer(ib) ?: return null
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            c.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(ib, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val ob = c.dequeueOutputBuffer(info, 5_000)
                if (ob >= 0) {
                    val out = c.getOutputBuffer(ob)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val sb = out.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val total = sb.remaining()
                        var i = 0
                        while (i < total) {
                            var m = 0
                            for (ch in 0 until channels) {
                                if (i + ch < total) m = maxOf(m, abs(sb.get(i + ch).toInt()))
                            }
                            bucketMax = maxOf(bucketMax, m / 32768f)
                            frames++
                            i += channels
                            if (frames >= bucketFrames) { peaks.add(bucketMax); bucketMax = 0f; frames = 0L }
                        }
                    }
                    c.releaseOutputBuffer(ob, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) done = true
                } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = c.outputFormat
                    sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    bucketFrames = sampleRate.toLong() * bucketMs / 1000L
                }
            }
            if (frames > 0) peaks.add(bucketMax)
            if (peaks.isEmpty()) return null
            val mx = (peaks.maxOrNull() ?: 1f).coerceAtLeast(0.001f)
            return FloatArray(peaks.size) { sqrt(peaks[it] / mx) }
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { ex.release() }
            runCatching { pfd?.close() }
        }
    }
}

private const val SILENCE_CHUNK_MS = 2_000L

/**
 * Creates a single reusable 2-second 44.1 kHz stereo PCM WAV (~352 KB) and chains clipped
 * [EditedMediaItem] references to represent any arbitrary silence duration without writing
 * multi-megabyte zero-filled WAV files to `cacheDir`.
 */
fun buildSilenceEditedMediaItems(ctx: Context, ms: Long): List<EditedMediaItem> {
    if (ms <= 0L) return emptyList()
    val chunkFile = makeSilence(ctx, minOf(ms, SILENCE_CHUNK_MS))
    val chunkUri = Uri.fromFile(chunkFile)
    if (ms <= SILENCE_CHUNK_MS) {
        return listOf(
            EditedMediaItem.Builder(MediaItem.fromUri(chunkUri))
                .setRemoveVideo(true)
                .build()
        )
    }
    // Use one canonical 2s WAV file on disk for all long offsets (~352 KB max total!)
    val baseChunkFile = makeSilence(ctx, SILENCE_CHUNK_MS)
    val baseUri = Uri.fromFile(baseChunkFile)
    val items = mutableListOf<EditedMediaItem>()
    var remaining = ms
    while (remaining >= SILENCE_CHUNK_MS) {
        items += EditedMediaItem.Builder(MediaItem.fromUri(baseUri))
            .setRemoveVideo(true)
            .build()
        remaining -= SILENCE_CHUNK_MS
    }
    if (remaining >= 20L) {
        val clipped = MediaItem.Builder()
            .setUri(baseUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(0L)
                    .setEndPositionMs(remaining)
                    .build()
            ).build()
        items += EditedMediaItem.Builder(clipped)
            .setRemoveVideo(true)
            .build()
    }
    return items
}

/** Silent 44.1 kHz stereo WAV, used to delay an audio track so it starts at a chosen time. */
fun makeSilence(ctx: Context, ms: Long): File {
    val safeMs = ms.coerceIn(1L, 60_000L)
    val f = File(ctx.cacheDir, "silence_$safeMs.wav")
    if (f.exists() && f.length() > 44) return f
    val sampleRate = EXPORT_MIX_SAMPLE_RATE_HZ
    val channels = EXPORT_MIX_CHANNELS
    val dataLen = (sampleRate.toLong() * safeMs / 1000L * channels * 2L).coerceAtMost(Int.MAX_VALUE.toLong() - 64).toInt()
    BufferedOutputStream(f.outputStream()).use { out ->
        out.write(buildWavHeaderBytes(dataLen, sampleRate, channels))
        writeZeroBytes(out, dataLen.toLong())
    }
    return f
}

/** Builds a standard 44-byte RIFF/WAVE PCM 16-bit header. */
fun buildWavHeaderBytes(
    dataLenBytes: Int,
    sampleRate: Int = EXPORT_MIX_SAMPLE_RATE_HZ,
    channels: Int = EXPORT_MIX_CHANNELS
): ByteArray {
    val safeDataLen = dataLenBytes.coerceAtLeast(0)
    val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    h.put("RIFF".toByteArray())
    h.putInt(36 + safeDataLen)
    h.put("WAVE".toByteArray())
    h.put("fmt ".toByteArray())
    h.putInt(16)
    h.putShort(1) // PCM
    h.putShort(channels.toShort())
    h.putInt(sampleRate)
    h.putInt(sampleRate * channels * 2)
    h.putShort((channels * 2).toShort())
    h.putShort(16) // 16-bit
    h.put("data".toByteArray())
    h.putInt(safeDataLen)
    return h.array()
}

private fun writeZeroBytes(out: OutputStream, byteCount: Long) {
    if (byteCount <= 0L) return
    val zeros = ByteArray(16_384)
    var left = byteCount
    while (left > 0L) {
        val n = minOf(left, zeros.size.toLong()).toInt()
        out.write(zeros, 0, n)
        left -= n
    }
}

/**
 * Downmixes an interleaved normalized PCM frame (`channels` samples in `[-1, 1]`) to stereo `(L, R)`.
 * Supports 1..8 channels cleanly without throwing on surround or multi-mic phone recordings.
 */
internal fun downmixFrameToStereo(samples: FloatArray, channels: Int): Pair<Float, Float> {
    return when (channels) {
        1 -> samples[0] to samples[0]
        2 -> samples[0] to samples[1]
        3 -> {
            val c = samples[2] * 0.7071f
            (samples[0] + c) * 0.7f to (samples[1] + c) * 0.7f
        }
        4 -> (samples[0] + samples[2] * 0.7071f) * 0.7f to (samples[1] + samples[3] * 0.7071f) * 0.7f
        else -> {
            // 5.1 / 7.1 ITU downmix: FL(0), FR(1), C(2), LFE(3), BL/SL(4), BR/SR(5), [SL/BL(6), SR/BR(7)]
            val center = if (channels >= 3) samples[2] * 0.7071f else 0f
            val leftSur = (if (channels >= 5) samples[4] * 0.7071f else 0f) +
                (if (channels >= 7) samples[6] * 0.5f else 0f)
            val rightSur = (if (channels >= 6) samples[5] * 0.7071f else 0f) +
                (if (channels >= 8) samples[7] * 0.5f else 0f)
            ((samples[0] + center + leftSur) * 0.6f) to ((samples[1] + center + rightSur) * 0.6f)
        }
    }
}

/**
 * Converts a slice of interleaved stereo float frames (`[L0, R0, L1, R1, ...]`) at [srcSampleRate]
 * into 16-bit stereo little-endian PCM bytes at [dstSampleRate] with [volume] applied, using
 * linear interpolation resampling. Exposed as internal so unit tests can verify resampling math
 * and WAV generation directly on JVM.
 */
internal fun resampleStereoToPcm16Bytes(
    stereoFrames: FloatArray,
    srcFrameCount: Int,
    srcSampleRate: Int,
    dstSampleRate: Int,
    volume: Float
): ByteArray {
    if (srcFrameCount <= 0 || srcSampleRate <= 0 || dstSampleRate <= 0) return ByteArray(0)
    val dstFrameCount = ((srcFrameCount.toLong() * dstSampleRate) / srcSampleRate).toInt().coerceAtLeast(1)
    val outBytes = ByteArray(dstFrameCount * 4)
    val ratio = srcSampleRate.toDouble() / dstSampleRate.toDouble()
    val maxIdx = (srcFrameCount - 1).coerceAtLeast(0)
    var outPos = 0
    for (i in 0 until dstFrameCount) {
        val srcPos = i * ratio
        val idx0 = srcPos.toInt().coerceIn(0, maxIdx)
        val idx1 = (idx0 + 1).coerceAtMost(maxIdx)
        val frac = (srcPos - idx0).toFloat()
        val l = (stereoFrames[idx0 * 2] * (1f - frac) + stereoFrames[idx1 * 2] * frac) * volume
        val r = (stereoFrames[idx0 * 2 + 1] * (1f - frac) + stereoFrames[idx1 * 2 + 1] * frac) * volume
        val sl = (l * 32767f).roundToInt().coerceIn(-32768, 32767)
        val sr = (r * 32767f).roundToInt().coerceIn(-32768, 32767)
        outBytes[outPos++] = (sl and 0xFF).toByte()
        outBytes[outPos++] = ((sl ushr 8) and 0xFF).toByte()
        outBytes[outPos++] = (sr and 0xFF).toByte()
        outBytes[outPos++] = ((sr ushr 8) and 0xFF).toByte()
    }
    return outBytes
}

/**
 * Writes a complete valid 44.1 kHz 16-bit stereo WAV file with optional leading silence followed
 * by stereo float frames resampled from [srcSampleRate]. Used by unit tests and WAV synthesis.
 */
internal fun writeStereoPcmWav(
    outFile: File,
    leadingSilenceMs: Long,
    stereoFrames: FloatArray,
    srcFrameCount: Int,
    srcSampleRate: Int,
    volume: Float = 1f,
    targetSampleRate: Int = EXPORT_MIX_SAMPLE_RATE_HZ
): File {
    val silenceFrames = (targetSampleRate.toLong() * leadingSilenceMs.coerceAtLeast(0L)) / 1000L
    val silenceBytes = silenceFrames * EXPORT_MIX_CHANNELS * 2L
    val pcmBytes = resampleStereoToPcm16Bytes(stereoFrames, srcFrameCount, srcSampleRate, targetSampleRate, volume)
    val totalDataBytes = (silenceBytes + pcmBytes.size).coerceAtMost(Int.MAX_VALUE.toLong() - 64L).toInt()
    BufferedOutputStream(outFile.outputStream()).use { out ->
        out.write(buildWavHeaderBytes(totalDataBytes, targetSampleRate, EXPORT_MIX_CHANNELS))
        writeZeroBytes(out, silenceBytes)
        out.write(pcmBytes)
    }
    return outFile
}

/**
 * Decodes a PiP video clip's audio track in `[clampedStartMs, clampedEndMs]` into a standalone
 * 44.1 kHz, 16-bit stereo PCM WAV file in `ctx.cacheDir`.
 *
 * Pre-extracting PiP audio before starting Media3 Transformer solves three device-level bugs:
 * 1. Eliminates dual-reader contention on scoped `content://media/picker/...` URIs (where
 *    `MediaMetadataRetriever` reads PiP video frames while Transformer decodes PiP audio).
 * 2. Eliminates Media3 `SequenceAssetLoader` sample-rate/channel switching errors when chaining
 *    44.1 kHz silence WAVs with 48 kHz mono/stereo/multi-channel AAC PiP streams.
 * 3. Guarantees 44.1 kHz 2-channel stereo parity with Media3's `AudioMixer` and forced silent
 *    tracks (`experimentalSetForceAudioTrack(true)`).
 *
 * When [bakeLeadingSilenceMs] > 0 (used for `speed == 1f`), exact silence is written at the start
 * of the WAV so Transformer receives a single uninterrupted audio item starting at t = 0.
 * Returns `null` if the PiP has no audio stream, decoding fails, or 0 audio samples are decoded.
 */
fun extractPipAudioToWav(
    ctx: Context,
    pip: PipClip,
    bakeLeadingSilenceMs: Long,
    clampedStartMs: Long,
    clampedEndMs: Long,
    targetSampleRate: Int = EXPORT_MIX_SAMPLE_RATE_HZ
): File? {
    if (pip.isImage || pip.muted || pip.volume <= 0.001f) return null
    val windowMs = (clampedEndMs - clampedStartMs).coerceAtLeast(0L)
    if (windowMs < 50L) return null

    // Guard against filling cacheDir on very long clips (cap at 30 minutes WAV ~= 317 MB)
    val estimatedOutMs = bakeLeadingSilenceMs.coerceAtLeast(0L) + windowMs
    val estimatedBytes = (targetSampleRate.toLong() * estimatedOutMs / 1000L) * EXPORT_MIX_CHANNELS * 2L + 4096L
    if (estimatedBytes > 350_000_000L) return null
    val avail = runCatching { StatFs(ctx.cacheDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
    if (avail < estimatedBytes + 32_000_000L) return null

    val outFile = File(ctx.cacheDir, "pip_audio_${pip.id}_${System.nanoTime()}.wav")
    val ex = MediaExtractor()
    var pfd: ParcelFileDescriptor? = null
    var codec: MediaCodec? = null
    var decodedAudioBytes = 0L
    var totalDataBytes = 0L

    try {
        try {
            ex.setDataSource(ctx, pip.uri, null)
        } catch (_: Exception) {
            pfd = ctx.contentResolver.openFileDescriptor(pip.uri, "r") ?: return null
            ex.setDataSource(pfd.fileDescriptor)
        }

        var audioTrack = -1
        var format: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrack = i
                format = f
                break
            }
        }
        if (audioTrack < 0 || format == null) return null

        ex.selectTrack(audioTrack)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        var srcSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else targetSampleRate
        var srcChannels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
        var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AndroidAudioFormat.ENCODING_PCM_16BIT

        val startUs = clampedStartMs.coerceAtLeast(0L) * 1000L
        val endUs = clampedEndMs * 1000L
        if (startUs > 0L) {
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        }

        val c = MediaCodec.createDecoderByType(mime)
        codec = c
        c.configure(format, null, null, 0)
        c.start()

        val maxDecodedBytes = ((targetSampleRate.toLong() * (windowMs + 500L) / 1000L) * EXPORT_MIX_CHANNELS * 2L)
            .coerceAtMost(Int.MAX_VALUE.toLong() - 1024L)

        BufferedOutputStream(outFile.outputStream(), 16_384).use { out ->
            out.write(buildWavHeaderBytes(0, targetSampleRate, EXPORT_MIX_CHANNELS))

            val silenceFrames = (targetSampleRate.toLong() * bakeLeadingSilenceMs.coerceAtLeast(0L)) / 1000L
            val silenceBytes = silenceFrames * EXPORT_MIX_CHANNELS * 2L
            if (silenceBytes > 0L) {
                writeZeroBytes(out, silenceBytes)
                totalDataBytes += silenceBytes
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleSpins = 0
            var fallbackCursorUs = -1L
            val frameScratch = FloatArray(16)
            var stereoScratch = FloatArray(4096)

            while (!outputDone && decodedAudioBytes < maxDecodedBytes && idleSpins < 2_000) {
                if (!inputDone) {
                    val ib = c.dequeueInputBuffer(5_000)
                    if (ib >= 0) {
                        val buf = c.getInputBuffer(ib)
                        if (buf == null) {
                            inputDone = true
                        } else {
                            val sampleSize = ex.readSampleData(buf, 0)
                            val sampleTimeUs = ex.sampleTime
                            if (sampleSize < 0 || (sampleTimeUs >= 0L && sampleTimeUs > endUs + 500_000L)) {
                                c.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                c.queueInputBuffer(ib, 0, sampleSize, sampleTimeUs.coerceAtLeast(0L), 0)
                                ex.advance()
                            }
                        }
                    }
                }

                val ob = c.dequeueOutputBuffer(info, 5_000)
                if (ob >= 0) {
                    idleSpins = 0
                    val outBuf = c.getOutputBuffer(ob)
                    if (outBuf != null && info.size > 0 && srcSampleRate > 0 && srcChannels > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.order(ByteOrder.nativeOrder())

                        val bytesPerSample = if (pcmEncoding == AndroidAudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                        val frameBytes = bytesPerSample * srcChannels
                        val totalFrames = info.size / frameBytes.coerceAtLeast(1)
                        val bufDurationUs = (totalFrames.toLong() * 1_000_000L) / srcSampleRate.coerceAtLeast(1)

                        val bufStartUs = if (info.presentationTimeUs > 0L || fallbackCursorUs < 0L) {
                            info.presentationTimeUs.also { fallbackCursorUs = it + bufDurationUs }
                        } else {
                            fallbackCursorUs.also { fallbackCursorUs += bufDurationUs }
                        }
                        val bufEndUs = bufStartUs + bufDurationUs

                        if (bufStartUs >= endUs) {
                            outputDone = true
                        } else if (bufEndUs > startUs && totalFrames > 0) {
                            val firstFrame = if (bufStartUs < startUs) {
                                (((startUs - bufStartUs) * srcSampleRate) / 1_000_000L).toInt().coerceIn(0, totalFrames)
                            } else 0
                            val lastFrame = if (bufEndUs > endUs) {
                                (((endUs - bufStartUs) * srcSampleRate) / 1_000_000L).toInt().coerceIn(firstFrame, totalFrames)
                            } else totalFrames
                            val keepFrames = lastFrame - firstFrame

                            if (keepFrames > 0) {
                                if (stereoScratch.size < keepFrames * 2) {
                                    stereoScratch = FloatArray(keepFrames * 2)
                                }
                                val safeCh = srcChannels.coerceIn(1, frameScratch.size)
                                if (pcmEncoding == AndroidAudioFormat.ENCODING_PCM_FLOAT) {
                                    val fb = outBuf.asFloatBuffer()
                                    for (fIdx in 0 until keepFrames) {
                                        val base = (firstFrame + fIdx) * srcChannels
                                        for (ch in 0 until safeCh) {
                                            frameScratch[ch] = fb.get(base + ch)
                                        }
                                        val (l, r) = downmixFrameToStereo(frameScratch, safeCh)
                                        stereoScratch[fIdx * 2] = l
                                        stereoScratch[fIdx * 2 + 1] = r
                                    }
                                } else {
                                    val sb = outBuf.asShortBuffer()
                                    for (fIdx in 0 until keepFrames) {
                                        val base = (firstFrame + fIdx) * srcChannels
                                        for (ch in 0 until safeCh) {
                                            frameScratch[ch] = sb.get(base + ch) / 32768f
                                        }
                                        val (l, r) = downmixFrameToStereo(frameScratch, safeCh)
                                        stereoScratch[fIdx * 2] = l
                                        stereoScratch[fIdx * 2 + 1] = r
                                    }
                                }

                                val chunkBytes = resampleStereoToPcm16Bytes(
                                    stereoFrames = stereoScratch,
                                    srcFrameCount = keepFrames,
                                    srcSampleRate = srcSampleRate,
                                    dstSampleRate = targetSampleRate,
                                    volume = pip.volume
                                )
                                val allowed = minOf(chunkBytes.size.toLong(), maxDecodedBytes - decodedAudioBytes).toInt()
                                if (allowed > 0) {
                                    // Keep 4-byte stereo 16-bit frame alignment
                                    val aligned = allowed - (allowed % 4)
                                    if (aligned > 0) {
                                        out.write(chunkBytes, 0, aligned)
                                        decodedAudioBytes += aligned
                                        totalDataBytes += aligned
                                    }
                                }
                            }
                            if (bufEndUs >= endUs) outputDone = true
                        }
                    }
                    c.releaseOutputBuffer(ob, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    idleSpins = 0
                    val f = c.outputFormat
                    if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) srcSampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) srcChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcmEncoding = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    idleSpins++
                }
            }
            out.flush()
        }

        if (decodedAudioBytes <= 0L) {
            outFile.delete()
            return null
        }

        val finalDataLen = totalDataBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 64L).toInt()
        RandomAccessFile(outFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(buildWavHeaderBytes(finalDataLen, targetSampleRate, EXPORT_MIX_CHANNELS))
        }
        return outFile
    } catch (_: Throwable) {
        runCatching { outFile.delete() }
        return null
    } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        runCatching { ex.release() }
        runCatching { pfd?.close() }
    }
}

/**
 * Pre-extracts all active, unmuted video PiP audio tracks into clean 44.1 kHz stereo WAV files
 * in `ctx.cacheDir` before Media3 Transformer begins compositing.
 */
fun preExtractPipAudioTracks(
    ctx: Context,
    pipClips: List<PipClip>,
    totalMs: Long
): Map<Long, File> {
    val activePips = pipClips
        .filter { it.visible && !it.isImage && !it.muted && it.volume > 0.001f && it.outputMs > 0L }
        .sortedBy { it.zIndex }
    if (activePips.isEmpty()) return emptyMap()

    val result = LinkedHashMap<Long, File>()
    for (pip in activePips) {
        val effectiveOffsetMs = if (pip.offsetMs >= totalMs) 0L else pip.offsetMs.coerceAtLeast(0L)
        val maxAllowedMs = (totalMs - effectiveOffsetMs).coerceAtLeast(100L)
        val safeStartMs = pip.startMs.coerceIn(0L, (pip.durationMs - 100L).coerceAtLeast(0L))
        val sourceCeiling = if (pip.durationMs > 0L) minOf(pip.endMs, pip.durationMs) else pip.endMs
        val clampedEndMs = minOf(sourceCeiling, safeStartMs + (maxAllowedMs * pip.speed).toLong())
        if (clampedEndMs <= safeStartMs + 50L) continue

        // For speed == 1f, bake leading silence directly into the WAV so Transformer sees 1 uninterrupted item.
        // For speed != 1f, keep leading silence outside so SonicAudioProcessor does not time-stretch the offset.
        val bakeSilenceMs = if (abs(pip.speed - 1f) < 0.001f) effectiveOffsetMs else 0L
        val wav = extractPipAudioToWav(
            ctx = ctx,
            pip = pip,
            bakeLeadingSilenceMs = bakeSilenceMs,
            clampedStartMs = safeStartMs,
            clampedEndMs = clampedEndMs,
            targetSampleRate = EXPORT_MIX_SAMPLE_RATE_HZ
        )
        if (wav != null && wav.exists() && wav.length() > 44L) {
            result[pip.id] = wav
        }
    }
    return result
}

