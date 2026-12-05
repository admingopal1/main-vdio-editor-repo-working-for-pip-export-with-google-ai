@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.transformer.EditedMediaItem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.sqrt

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
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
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
    val sampleRate = 44100
    val channels = 2
    val dataLen = (sampleRate.toLong() * safeMs / 1000L * channels * 2L).coerceAtMost(Int.MAX_VALUE.toLong() - 64).toInt()
    BufferedOutputStream(f.outputStream()).use { out ->
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt(36 + dataLen); h.put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()); h.putInt(16); h.putShort(1); h.putShort(channels.toShort())
        h.putInt(sampleRate); h.putInt(sampleRate * channels * 2); h.putShort((channels * 2).toShort()); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(dataLen)
        out.write(h.array())
        val zeros = ByteArray(65536)
        var left = dataLen
        while (left > 0) {
            val n = minOf(left, zeros.size)
            out.write(zeros, 0, n)
            left -= n
        }
    }
    return f
}
