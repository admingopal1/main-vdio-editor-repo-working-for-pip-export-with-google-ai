package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.security.MessageDigest

/**
 * Isolated playback clock state read only by leaf composables (transport scrub bar, preview HUD,
 * and playhead needle) so root [EditorScreen], toolbars, and inspector panels do NOT recompose
 * on every playback tick or while paused.
 */
@Stable
class PlaybackClock {
    var positionMs by mutableLongStateOf(0L)
    var projectPositionMs by mutableLongStateOf(0L)
    var isPlaying by mutableStateOf(false)

    fun update(posMs: Long, projPosMs: Long, playing: Boolean) {
        if (positionMs != posMs) positionMs = posMs
        if (projectPositionMs != projPosMs) projectPositionMs = projPosMs
        if (isPlaying != playing) isPlaying = playing
    }
}

/**
 * Memory-bounded LRU cache + disk cache + concurrency-throttled decoder for clip thumbnails,
 * PiP thumbnails, and timeline filmstrips.
 *
 * Prevents:
 * 1. Unbounded heap growth from [Bitmap] maps on large multi-clip projects.
 * 2. Simultaneous hardware codec exhaustion when importing many clips at once ([decodeSemaphore]).
 * 3. Repeated full video frame seeks across project re-opens via JPEG disk caching.
 */
class MediaThumbnailCache(
    private val ctx: Context,
    maxMemoryBytes: Int = defaultCacheBytes()
) {
    private val filmstripCacheDir = File(ctx.cacheDir, "filmstrips").apply { mkdirs() }
    private val decodeSemaphore = Semaphore(permits = 2)

    private val lru = object : LruCache<String, Bitmap>(maxMemoryBytes.coerceAtLeast(2 * 1024 * 1024)) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            if (value.isRecycled) 1 else value.allocationByteCount.coerceAtLeast(1)
    }

    val currentSizeBytes: Int get() = lru.size()
    val maxSizeBytes: Int get() = lru.maxSize()

    fun get(key: String): Bitmap? {
        val b = lru.get(key)
        return if (b != null && !b.isRecycled) b else null
    }

    fun put(key: String, bitmap: Bitmap) {
        if (!bitmap.isRecycled) lru.put(key, bitmap)
    }

    fun remove(key: String) {
        lru.remove(key)
    }

    fun clearMemory() {
        lru.evictAll()
    }

    /** Runs a media decode operation (waveform or filmstrip) under the bounded 2-permit concurrency gate. */
    suspend fun <T> withDecodePermit(block: suspend () -> T): T = decodeSemaphore.withPermit { block() }

    /**
     * Loads or extracts [count] scaled filmstrip frames for [clip], using both memory LRU and
     * compact JPEG disk cache keyed by (URI, startMs, endMs).
     */
    suspend fun loadOrExtractFilmstrip(clip: Clip, count: Int = 5, thumbPx: Int = 144): List<Bitmap> {
        if (clip.isImage) return emptyList()
        val cachePrefix = filmstripDiskPrefix(clip.uri, clip.startMs, clip.endMs, count)

        // 1. Check in-memory LRU first
        val fromMem = (0 until count).mapNotNull { i -> get("${cachePrefix}_$i") }
        if (fromMem.size == count) return fromMem

        // 2. Check JPEG disk cache before spinning up MediaMetadataRetriever
        val diskFiles = (0 until count).map { i -> File(filmstripCacheDir, "${cachePrefix}_$i.jpg") }
        if (diskFiles.all { it.exists() && it.length() > 128L }) {
            val fromDisk = diskFiles.mapIndexedNotNull { i, f ->
                runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull()?.also { put("${cachePrefix}_$i", it) }
            }
            if (fromDisk.isNotEmpty()) return fromDisk
        }

        // 3. Throttled hardware/software frame decode under 2-permit semaphore
        return withDecodePermit {
            val out = mutableListOf<Bitmap>()
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, clip.uri)
                val span = (clip.endMs - clip.startMs).coerceAtLeast(100L)
                for (i in 0 until count) {
                    val tUs = (clip.startMs + (span * i) / count) * 1000L
                    val b = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, thumbPx, thumbPx)
                    if (b != null) {
                        out += b
                        put("${cachePrefix}_$i", b)
                        runCatching {
                            diskFiles[i].outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 76, it) }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { r.release() }
            }
            pruneDiskCacheIfNeeded(maxFiles = 200)
            out
        }
    }

    private fun pruneDiskCacheIfNeeded(maxFiles: Int) {
        val files = filmstripCacheDir.listFiles() ?: return
        if (files.size <= maxFiles) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    companion object {
        fun defaultCacheBytes(): Int {
            val maxJvm = Runtime.getRuntime().maxMemory().coerceAtLeast(32L * 1024L * 1024L)
            return (maxJvm / 8L).coerceIn(8L * 1024L * 1024L, 24L * 1024L * 1024L).toInt()
        }

        fun filmstripDiskPrefix(uri: Uri, startMs: Long, endMs: Long, count: Int): String =
            sha256Short("${uri}|$startMs|$endMs|$count")

        fun sha256Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
