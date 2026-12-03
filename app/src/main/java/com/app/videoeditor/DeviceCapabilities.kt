package com.app.videoeditor

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import java.io.File

data class DeviceExportCapabilities(
    val supportedResolutions: List<Int>,   // e.g. [480, 720, 1080] or [480, 720, 1080, 2160]
    val supportedFps: List<Int>,           // subset of [24, 25, 30, 50, 60]
    val supportsH265: Boolean,
    val hasHardwareH264: Boolean,
    val hasSoftwareFallback: Boolean,
    val primaryH264Encoder: String?,
    val primaryH265Encoder: String?
)

/**
 * Inspects real Android MediaCodecList encoders so we NEVER advertise 4K, 60 FPS,
 * or H.265 unless the device's actual video encoders report support for them.
 */
object DeviceCapabilitiesProbe {

    fun probe(): DeviceExportCapabilities {
        val codecs = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }
            .getOrDefault(emptyArray())
            .filter { it.isEncoder }

        val h264Encoders = codecs.filter { supportsMime(it, MediaFormat.MIMETYPE_VIDEO_AVC) }
        val h265Encoders = codecs.filter { supportsMime(it, MediaFormat.MIMETYPE_VIDEO_HEVC) }

        val hasHwH264 = h264Encoders.any { isHardwareEncoder(it) }
        val hasSwFallback = h264Encoders.any { !isHardwareEncoder(it) }
        val supportsH265 = h265Encoders.isNotEmpty()

        val candidateResolutions = listOf(
            480 to (854 to 480),
            720 to (1280 to 720),
            1080 to (1920 to 1080),
            1440 to (2560 to 1440),
            2160 to (3840 to 2160)
        )
        val supportedRes = mutableListOf<Int>()
        for ((label, dims) in candidateResolutions) {
            val (w, h) = dims
            val supported = h264Encoders.any { supportsSize(it, MediaFormat.MIMETYPE_VIDEO_AVC, w, h) } ||
                h265Encoders.any { supportsSize(it, MediaFormat.MIMETYPE_VIDEO_HEVC, w, h) }
            if (supported || label <= 720) {
                supportedRes += label
            }
        }
        if (supportedRes.isEmpty()) supportedRes += listOf(480, 720)

        val candidateFps = listOf(24, 25, 30, 50, 60)
        val supportedFps = mutableListOf<Int>()
        val probeW = if (1080 in supportedRes) 1920 else 1280
        val probeH = if (1080 in supportedRes) 1080 else 720
        for (fps in candidateFps) {
            val supported = h264Encoders.any { supportsSizeAndRate(it, MediaFormat.MIMETYPE_VIDEO_AVC, probeW, probeH, fps) } ||
                h265Encoders.any { supportsSizeAndRate(it, MediaFormat.MIMETYPE_VIDEO_HEVC, probeW, probeH, fps) }
            if (supported || fps <= 30) {
                supportedFps += fps
            }
        }
        if (supportedFps.isEmpty()) supportedFps += listOf(24, 30)

        return DeviceExportCapabilities(
            supportedResolutions = supportedRes.distinct().sorted(),
            supportedFps = supportedFps.distinct().sorted(),
            supportsH265 = supportsH265,
            hasHardwareH264 = hasHwH264,
            hasSoftwareFallback = hasSwFallback,
            primaryH264Encoder = h264Encoders.firstOrNull { isHardwareEncoder(it) }?.name ?: h264Encoders.firstOrNull()?.name,
            primaryH265Encoder = h265Encoders.firstOrNull { isHardwareEncoder(it) }?.name ?: h265Encoders.firstOrNull()?.name
        )
    }

    fun supportsResolutionAndFps(codec: VideoCodec, width: Int, height: Int, fps: Int): Boolean {
        val codecs = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }
            .getOrDefault(emptyArray())
            .filter { it.isEncoder && supportsMime(it, codec.mimeType) }
        if (codecs.isEmpty()) return false
        val targetFps = if (fps > 0) fps else 30
        return codecs.any { supportsSizeAndRate(it, codec.mimeType, width, height, targetFps) }
    }

    private fun supportsMime(info: MediaCodecInfo, mime: String): Boolean =
        info.supportedTypes.any { it.equals(mime, ignoreCase = true) }

    private fun isHardwareEncoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= 29) {
            return info.isHardwareAccelerated
        }
        val n = info.name.lowercase()
        return !n.startsWith("omx.google.") && !n.startsWith("c2.android.")
    }

    private fun supportsSize(info: MediaCodecInfo, mime: String, width: Int, height: Int): Boolean =
        runCatching {
            val vc = info.getCapabilitiesForType(mime).videoCapabilities ?: return false
            vc.isSizeSupported(width, height) || vc.isSizeSupported(height, width)
        }.getOrDefault(false)

    private fun supportsSizeAndRate(info: MediaCodecInfo, mime: String, width: Int, height: Int, fps: Int): Boolean =
        runCatching {
            val vc = info.getCapabilitiesForType(mime).videoCapabilities ?: return false
            vc.areSizeAndRateSupported(width, height, fps.toDouble()) ||
                vc.areSizeAndRateSupported(height, width, fps.toDouble())
        }.getOrDefault(false)
}

/**
 * Validates an exported MP4 file on disk using MediaExtractor, inspecting video/audio streams,
 * duration, dimensions, frame rate, and file size before publishing to Movies/VideoEditor.
 */
object ExportValidator {
    fun validate(file: File, expectAudio: Boolean = false): ExportValidationResult {
        if (!file.exists() || file.length() <= 0L) {
            return ExportValidationResult(
                valid = false, hasVideo = false, hasAudio = false,
                width = 0, height = 0, durationMs = 0L, frameRate = 0,
                videoMime = null, audioMime = null, fileSizeBytes = 0L,
                summary = "Output file is missing or empty."
            )
        }
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var hasVideo = false
            var hasAudio = false
            var width = 0
            var height = 0
            var durationUs = 0L
            var fps = 0
            var vMime: String? = null
            var aMime: String? = null

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    vMime = mime
                    width = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                    height = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        fps = runCatching { fmt.getInteger(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { runCatching { fmt.getFloat(MediaFormat.KEY_FRAME_RATE).toInt() }.getOrDefault(0) }
                    }
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                    aMime = mime
                    if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                        durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                    }
                }
            }
            val durationMs = durationUs / 1000L
            val ok = hasVideo && width > 0 && height > 0 && durationMs > 0L && (!expectAudio || hasAudio)
            val sizeMb = file.length() / (1024.0 * 1024.0)
            val summary = buildString {
                append("${width}×${height}")
                if (fps > 0) append(" · ${fps}fps")
                append(" · ${fmt(durationMs)}")
                append(" · ${String.format(java.util.Locale.US, "%.1f MB", sizeMb)}")
                if (vMime != null) append(" · ${if (vMime.contains("hevc")) "H.265" else "H.264"}")
                if (hasAudio) append(" + AAC")
            }
            ExportValidationResult(
                valid = ok,
                hasVideo = hasVideo,
                hasAudio = hasAudio,
                width = width,
                height = height,
                durationMs = durationMs,
                frameRate = fps,
                videoMime = vMime,
                audioMime = aMime,
                fileSizeBytes = file.length(),
                summary = if (ok) summary else "Export output failed stream validation ($summary)"
            )
        } catch (e: Exception) {
            ExportValidationResult(
                valid = false, hasVideo = false, hasAudio = false,
                width = 0, height = 0, durationMs = 0L, frameRate = 0,
                videoMime = null, audioMime = null, fileSizeBytes = file.length(),
                summary = "MediaExtractor inspection failed: ${e.message}"
            )
        } finally {
            runCatching { extractor.release() }
        }
    }
}
