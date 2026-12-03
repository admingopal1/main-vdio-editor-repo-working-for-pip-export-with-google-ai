package com.app.videoeditor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

enum class ProjectTemplate(
    val title: String,
    val subtitle: String,
    val aspect: Aspect,
    val targetFps: Int,
    val fill: Boolean,
    val canvasBackground: CanvasBackground
) {
    ReelsVertical(
        title = "9:16 Reels / Shorts",
        subtitle = "Vertical 1080p · 30fps · Fill crop",
        aspect = Aspect.R9x16,
        targetFps = 30,
        fill = true,
        canvasBackground = CanvasBackground()
    ),
    YoutubeWidescreen(
        title = "16:9 YouTube Studio",
        subtitle = "Widescreen HD · Original fps",
        aspect = Aspect.R16x9,
        targetFps = 0,
        fill = false,
        canvasBackground = CanvasBackground(CanvasBackgroundMode.Black)
    ),
    ReactionPip(
        title = "Reaction / Split PiP",
        subtitle = "9:16 Vertical · Midnight gradient matte",
        aspect = Aspect.R9x16,
        targetFps = 30,
        fill = false,
        canvasBackground = CanvasBackground(
            mode = CanvasBackgroundMode.Gradient,
            primaryColor = 0xFF101836.toInt(),
            secondaryColor = 0xFF070910.toInt()
        )
    ),
    PodcastAudio(
        title = "Podcast & Captions",
        subtitle = "1:1 Square · Warm Slate background",
        aspect = Aspect.R1x1,
        targetFps = 30,
        fill = false,
        canvasBackground = CanvasBackground(
            mode = CanvasBackgroundMode.Solid,
            primaryColor = 0xFF151924.toInt(),
            secondaryColor = 0xFF151924.toInt()
        )
    )
}

/**
 * Writes [content] atomically via a temporary sibling file so power loss or process death
 * during autosave never corrupts saved project state.
 */
fun writeTextAtomic(target: File, content: String) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, "${target.name}.tmp")
    tmp.writeText(content)
    if (!tmp.renameTo(target)) {
        target.writeText(content)
        tmp.delete()
    }
}

object ProjectBackupCodec {
    private const val BACKUP_MAGIC = "com.app.videoeditor.project_backup"

    fun exportBackupJson(projectJson: String): String {
        val inner = JSONObject(projectJson)
        return JSONObject().apply {
            put("magic", BACKUP_MAGIC)
            put("schemaVersion", PROJECT_SCHEMA_VERSION)
            put("exportedAt", System.currentTimeMillis())
            put("project", inner)
        }.toString(2)
    }

    fun importBackupJson(raw: String): String? = runCatching {
        val root = JSONObject(raw)
        if (root.has("project") && root.optString("magic") == BACKUP_MAGIC) {
            root.getJSONObject("project").toString()
        } else if (root.has("clips")) {
            root.toString()
        } else {
            null
        }
    }.getOrNull()
}

object MediaLibraryStore {
    private const val FILE_NAME = "media_library_v1.json"

    fun load(dir: File): List<MediaLibraryEntry> {
        val f = File(dir, FILE_NAME)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        MediaLibraryEntry(
                            uriString = o.getString("uri"),
                            label = o.optString("lbl", "Media"),
                            type = runCatching { MediaItemType.valueOf(o.optString("type", "Video")) }
                                .getOrDefault(MediaItemType.Video),
                            durationMs = o.optLong("dur", 0L),
                            width = o.optInt("w", 0),
                            height = o.optInt("h", 0),
                            addedAtMs = o.optLong("added", 0L),
                            isFavorite = o.optBoolean("fav", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(dir: File, entries: List<MediaLibraryEntry>) {
        val arr = JSONArray().apply {
            entries.take(120).forEach { e ->
                put(JSONObject().apply {
                    put("uri", e.uriString)
                    put("lbl", e.label)
                    put("type", e.type.name)
                    put("dur", e.durationMs)
                    put("w", e.width)
                    put("h", e.height)
                    put("added", e.addedAtMs)
                    put("fav", e.isFavorite)
                })
            }
        }
        runCatching { writeTextAtomic(File(dir, FILE_NAME), arr.toString()) }
    }

    fun filterEntries(
        entries: List<MediaLibraryEntry>,
        query: String,
        typeFilter: MediaItemType? = null,
        favoritesOnly: Boolean = false
    ): List<MediaLibraryEntry> {
        val q = query.trim().lowercase()
        return entries.filter { e ->
            (typeFilter == null || e.type == typeFilter) &&
                (!favoritesOnly || e.isFavorite) &&
                (q.isEmpty() || e.label.lowercase().contains(q))
        }.sortedWith(compareByDescending<MediaLibraryEntry> { it.isFavorite }.thenByDescending { it.addedAtMs })
    }
}

object ExportHistoryStore {
    private const val FILE_NAME = "export_history_v1.json"

    fun load(dir: File): List<ExportHistoryEntry> {
        val f = File(dir, FILE_NAME)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        ExportHistoryEntry(
                            id = o.getLong("id"),
                            projectName = o.optString("name", "Export"),
                            uriString = o.getString("uri"),
                            summary = o.optString("summary", ""),
                            createdAtMs = o.optLong("ts", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun save(dir: File, entries: List<ExportHistoryEntry>) {
        val arr = JSONArray().apply {
            entries.take(30).forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("name", e.projectName)
                    put("uri", e.uriString)
                    put("summary", e.summary)
                    put("ts", e.createdAtMs)
                })
            }
        }
        runCatching { writeTextAtomic(File(dir, FILE_NAME), arr.toString()) }
    }
}

fun extractFreezeFramePng(ctx: Context, uri: Uri, timeMs: Long, outFile: File): Boolean {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        val bmp = r.getFrameAtTime(timeMs.coerceAtLeast(0L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: r.getFrameAtTime(timeMs.coerceAtLeast(0L) * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return false
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        bmp.recycle()
        true
    } catch (_: Exception) {
        false
    } finally {
        runCatching { r.release() }
    }
}

fun estimateExportBytes(totalMs: Long, bitrateBps: Int, audioBitrateKbps: Int = 192): Long {
    val durSec = (totalMs.coerceAtLeast(100L) / 1000.0)
    val totalBps = bitrateBps.toDouble() + (audioBitrateKbps.coerceIn(64, 512) * 1000.0)
    return (durSec * totalBps / 8.0).toLong().coerceAtLeast(32_768L)
}
