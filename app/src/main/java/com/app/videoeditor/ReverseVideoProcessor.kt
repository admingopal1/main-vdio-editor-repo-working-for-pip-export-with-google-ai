package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.File

/**
 * Real on-device video reversal renderer using standard Android SDK APIs
 * (MediaMetadataRetriever + Hardware/Software H.264 MediaCodec Surface + MediaMuxer).
 *
 * Reverses a clip segment from startMs to endMs into a cached MP4 file so both ExoPlayer live
 * preview and Media3 Transformer export play and composite the reversed footage identically.
 * Safe limits (max 15s, max 720p, 24fps) prevent OOM and keep processing fast on mobile devices.
 */
object ReverseVideoProcessor {
    const val MAX_REVERSE_DURATION_MS = 15_000L

    fun renderReversedClip(
        ctx: Context,
        sourceUri: Uri,
        startMs: Long,
        endMs: Long,
        outFile: File,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        val spanMs = (endMs - startMs).coerceIn(250L, MAX_REVERSE_DURATION_MS)
        val fps = 24
        val frameStepMs = 1000L / fps
        val totalFrames = ((spanMs / frameStepMs).toInt()).coerceIn(2, 360)

        val retriever = MediaMetadataRetriever()
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            retriever.setDataSource(ctx, sourceUri)
            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1280
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 720
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val srcW = if (rot == 90 || rot == 270) rawH else rawW
            val srcH = if (rot == 90 || rot == 270) rawW else rawH

            // Cap max dimension at 720p for fast, memory-safe reversal
            val scale = minOf(1f, 720f / maxOf(srcW, srcH).coerceAtLeast(1))
            val outW = ((srcW * scale).toInt() and 0xFFFE).coerceAtLeast(256)
            val outH = ((srcH * scale).toInt() and 0xFFFE).coerceAtLeast(256)

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val inputSurface = encoder.createInputSurface()
            encoder.start()

            outFile.parentFile?.mkdirs()
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            fun drainEncoder(endOfStream: Boolean) {
                val codec = encoder ?: return
                if (endOfStream) codec.signalEndOfInputStream()
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (!endOfStream) break
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                trackIndex = muxer!!.addTrack(codec.outputFormat)
                                muxer!!.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val encoded = codec.getOutputBuffer(outIdx)
                            if (encoded != null && bufferInfo.size > 0 && muxerStarted) {
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                muxer!!.writeSampleData(trackIndex, encoded, bufferInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                        }
                    }
                }
            }

            val dstRect = Rect(0, 0, outW, outH)
            var lastBmp: Bitmap? = null
            for (i in 0 until totalFrames) {
                val srcTimeMs = (endMs - i * frameStepMs).coerceIn(startMs, endMs)
                val frame = retriever.getScaledFrameAtTime(
                    srcTimeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    outW,
                    outH
                ) ?: retriever.getScaledFrameAtTime(
                    srcTimeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    outW,
                    outH
                ) ?: lastBmp

                if (frame != null) {
                    if (frame !== lastBmp) {
                        lastBmp?.recycle()
                        lastBmp = frame
                    }
                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawBitmap(frame, null, dstRect, null)
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    drainEncoder(false)
                }
                onProgress((i + 1).toFloat() / totalFrames.toFloat())
            }
            lastBmp?.recycle()
            drainEncoder(true)
            inputSurface.release()
            return muxerStarted && outFile.exists() && outFile.length() > 1024L
        } catch (_: Exception) {
            outFile.delete()
            return false
        } finally {
            runCatching { retriever.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
        }
    }
}
