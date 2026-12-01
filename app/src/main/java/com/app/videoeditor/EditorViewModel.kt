@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(FlowPreview::class)
class EditorViewModel @JvmOverloads constructor(
    app: Application,
    private val aiRepository: AiRepository = LocalPlaceholderAiRepository()
) : AndroidViewModel(app) {

    private val ctx get() = getApplication<Application>()
    private val prefs = ctx.getSharedPreferences("project", Context.MODE_PRIVATE)
    private val projectsDir = File(ctx.filesDir, "projects").apply { mkdirs() }
    private val lutsDir = File(ctx.filesDir, "luts").apply { mkdirs() }

    // ---------- device capabilities ----------
    val capabilities: DeviceExportCapabilities = DeviceCapabilitiesProbe.probe()

    // ---------- project state ----------
    var projectId by mutableStateOf(""); private set
    var projectName by mutableStateOf("My project")
    var projects by mutableStateOf(listOf<ProjectInfo>()); private set

    var clips by mutableStateOf(listOf<Clip>()); internal set
    var pipClips by mutableStateOf(listOf<PipClip>()); internal set
    var selectedId by mutableStateOf<Long?>(null)
    var selectedPipId by mutableStateOf<Long?>(null)
    var selectedLayerId by mutableStateOf<Long?>(null)
    var aspect by mutableStateOf(Aspect.Original)
    var quality by mutableStateOf(if (1080 in capabilities.supportedResolutions) 1080 else 720)
    var fill by mutableStateOf(false)
    var fps by mutableStateOf(0)            // 0 = keep original, else target fps from capabilities
    var bitrateLevel by mutableStateOf(0)   // 0 auto, 1 balanced, 2 high, 3 max
    var customBitrateMbps by mutableStateOf(0f) // >0 overrides preset
    var videoCodec by mutableStateOf(VideoCodec.H264)
    var safeZone by mutableStateOf(false)
    var magneticSnap by mutableStateOf(true)
    var audioTracks by mutableStateOf(listOf<AudioTrack>()); private set
    var recording by mutableStateOf(false); private set
    val waves = mutableStateMapOf<String, FloatArray>()
    private val waveLoading = mutableSetOf<String>()
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordOffsetMs = 0L
    var export by mutableStateOf<ExportState>(ExportState.Idle)
    var previewBitmap by mutableStateOf<Bitmap?>(null); private set
    var previewAll by mutableStateOf(false); private set
    val thumbs = mutableStateMapOf<Long, Bitmap>()
    val pipThumbs = mutableStateMapOf<Long, Bitmap>()

    // ---------- smart analysis & AI state ----------
    var detectedSilences by mutableStateOf<List<SilenceSegment>>(emptyList()); private set
    var detectedHighlights by mutableStateOf<List<HighlightMoment>>(emptyList()); private set
    var detectedSceneCuts by mutableStateOf<List<Long>>(emptyList()); private set
    var aiBusy by mutableStateOf(false); private set
    var aiResponse by mutableStateOf<AiAssistantResponse?>(null); private set

    val player: ExoPlayer = ExoPlayer.Builder(ctx).build()
    val pipPlayer: ExoPlayer = ExoPlayer.Builder(ctx).build()

    private var nextId = 1L
    private var previewKey: Triple<Long, Long, Long>? = null
    private var pipPreviewKey: Triple<Long, Long, Long>? = null
    private var previewImageId = -1L
    private var pendingSeek = -1L
    private var playlist: List<Clip> = emptyList()
    private var transformer: Transformer? = null
    private var activeExportFile: File? = null

    val selected: Clip? get() = clips.firstOrNull { it.id == selectedId }
    val selectedPip: PipClip? get() = pipClips.firstOrNull { it.id == selectedPipId }
    val totalMs: Long get() = clips.sumOf { it.outputMs }

    // ---------- multi-track undo / redo ----------
    private val undoStack = ArrayDeque<ProjectSnapshot>()
    private val redoStack = ArrayDeque<ProjectSnapshot>()
    var undoCount by mutableIntStateOf(0); private set
    var redoCount by mutableIntStateOf(0); private set
    private var lastRecord = 0L

    private fun currentSnapshot(): ProjectSnapshot =
        ProjectSnapshot(clips, pipClips, audioTracks, aspect, fill)

    private fun record(force: Boolean = false) {
        leavePlayAll()
        val now = SystemClock.uptimeMillis()
        if (force || now - lastRecord > 800) {
            undoStack.addLast(currentSnapshot())
            if (undoStack.size > 60) undoStack.removeFirst()
            redoStack.clear()
        }
        lastRecord = now
        undoCount = undoStack.size
        redoCount = redoStack.size
    }

    private fun applySnapshot(s: ProjectSnapshot) {
        clips = s.clips
        pipClips = s.pipClips
        audioTracks = s.audioTracks
        aspect = s.aspect
        fill = s.fill
        fixSelection()
    }

    private fun fixSelection() {
        leavePlayAll()
        if (clips.none { it.id == selectedId }) selectedId = clips.firstOrNull()?.id
        if (pipClips.none { it.id == selectedPipId }) selectedPipId = pipClips.firstOrNull()?.id
        if (clips.isEmpty()) {
            previewKey = null; previewImageId = -1L; previewBitmap = null; player.clearMediaItems()
        }
        undoCount = undoStack.size
        redoCount = redoStack.size
        lastRecord = 0L
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(currentSnapshot())
        applySnapshot(undoStack.removeLast())
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(currentSnapshot())
        applySnapshot(redoStack.removeLast())
    }

    // ---------- init: load last project, autosave ----------
    init {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (previewAll) syncPlaylistItem()
            }
        })
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                ctx.cacheDir.listFiles { f ->
                    f.name.startsWith("export_") || f.name.startsWith("silence_")
                }?.forEach { it.delete() }
                migrateOldProject()
            }
            refreshProjects()
            val last = prefs.getString("current", null)
            val target = projects.firstOrNull { it.id == last }?.id ?: projects.firstOrNull()?.id
            if (target == null || !loadInto(target)) { startEmpty("My project"); saveNow() }
            snapshotFlow {
                listOf<Any?>(clips, pipClips, audioTracks, aspect, quality, fill, fps, bitrateLevel, customBitrateMbps, videoCodec, projectName)
            }.debounce(600).collect { saveNow() }
        }
    }

    private fun migrateOldProject() {
        val old = prefs.getString("project", null) ?: return
        val hasProjects = projectsDir.listFiles { f -> f.extension == "json" }?.isNotEmpty() == true
        if (!hasProjects) {
            runCatching {
                val o = JSONObject(old).put("name", "My project").put("updated", System.currentTimeMillis())
                File(projectsDir, "1.json").writeText(o.toString())
            }
        }
        prefs.edit().remove("project").apply()
    }

    // ---------- projects ----------
    fun serializeProjectJson(): String {
        val o = JSONObject()
        o.put("name", projectName); o.put("updated", System.currentTimeMillis())
        o.put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
        o.put("pips", JSONArray().apply { pipClips.forEach { put(it.toJson()) } })
        o.put("audio", JSONArray().apply { audioTracks.forEach { put(it.toJson()) } })
        o.put("aspect", aspect.name); o.put("quality", quality); o.put("fill", fill)
        o.put("fps", fps); o.put("bitrate", bitrateLevel)
        o.put("customMbps", customBitrateMbps.toDouble())
        o.put("codec", videoCodec.name)
        return o.toString()
    }

    private suspend fun saveNow() {
        val id = projectId
        if (id.isEmpty()) return
        val json = serializeProjectJson()
        val thumb = clips.firstOrNull()?.let { thumbs[it.id] }
        withContext(Dispatchers.IO) {
            File(projectsDir, "$id.json").writeText(json)
            val jpg = File(projectsDir, "$id.jpg")
            if (thumb != null) runCatching { jpg.outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            else jpg.delete()
        }
        refreshProjects()
    }

    private suspend fun refreshProjects() {
        val list = withContext(Dispatchers.IO) {
            (projectsDir.listFiles { f -> f.extension == "json" } ?: emptyArray()).mapNotNull { f ->
                runCatching {
                    val o = JSONObject(f.readText())
                    val arr = o.optJSONArray("clips")
                    var dur = 0L
                    if (arr != null) for (i in 0 until arr.length()) {
                        val c = arr.getJSONObject(i)
                        dur += ((c.getLong("end") - c.getLong("start")) / c.optDouble("speed", 1.0)).toLong()
                    }
                    ProjectInfo(f.nameWithoutExtension, o.optString("name", "Untitled"), o.optLong("updated", f.lastModified()), arr?.length() ?: 0, dur)
                }.getOrNull()
            }.sortedByDescending { it.updated }
        }
        projects = list
    }

    fun projectThumb(id: String): Bitmap? = BitmapFactory.decodeFile(File(projectsDir, "$id.jpg").path)

    private class Loaded(
        val o: JSONObject,
        val clips: List<Clip>,
        val pips: List<PipClip>,
        val thumbs: Map<Long, Bitmap>,
        val pipThumbs: Map<Long, Bitmap>,
        val dropped: Int,
        val audio: List<AudioTrack>
    )

    private fun canOpen(uri: Uri): Boolean = try {
        if (uri.scheme == "file") File(uri.path ?: "").exists()
        else ctx.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (_: Exception) {
        false
    }

    private fun loadFromJson(raw: String): Loaded? = runCatching {
        val o = JSONObject(raw)
        val arr = o.getJSONArray("clips")
        val list = mutableListOf<Clip>()
        val th = mutableMapOf<Long, Bitmap>()
        var dropped = 0
        for (i in 0 until arr.length()) {
            val c = clipFromJson(arr.getJSONObject(i))
            if (c.isImage) {
                val b = decodeBitmap(c.uri, 320)
                if (b != null) { list += c; th[c.id] = b } else dropped++
            } else {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, c.uri)
                    r.getScaledFrameAtTime(c.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)?.let { th[c.id] = it }
                    list += c
                } catch (_: Exception) {
                    dropped++
                } finally { runCatching { r.release() } }
            }
        }
        val pips = mutableListOf<PipClip>()
        val pTh = mutableMapOf<Long, Bitmap>()
        val pArr = o.optJSONArray("pips")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val p = pipFromJson(pArr.getJSONObject(i))
                if (p.isImage) {
                    val b = decodeBitmap(p.uri, 320)
                    if (b != null) { pips += p; pTh[p.id] = b } else dropped++
                } else {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(ctx, p.uri)
                        r.getScaledFrameAtTime(p.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)?.let { pTh[p.id] = it }
                        pips += p
                    } catch (_: Exception) {
                        dropped++
                    } finally { runCatching { r.release() } }
                }
            }
        }
        val tracks = mutableListOf<AudioTrack>()
        val aArr = o.optJSONArray("audio")
        if (aArr != null) {
            for (i in 0 until aArr.length()) {
                val t = audioFromJson(aArr.getJSONObject(i))
                if (canOpen(t.uri)) tracks += t else dropped++
            }
        } else {
            val ms = o.optString("music", "")
            if (ms.isNotBlank() && ms != "null") {
                val u = Uri.parse(ms)
                if (canOpen(u)) tracks += AudioTrack(900_000L, u, displayName(u), o.optDouble("musicVolume", 1.0).toFloat(), loop = true)
            }
        }
        Loaded(o, list, pips, th, pTh, dropped, tracks)
    }.getOrNull()

    private fun resetPlayback() {
        previewAll = false
        previewKey = null; pipPreviewKey = null; previewImageId = -1L; previewBitmap = null; pendingSeek = -1L
        player.pause(); player.clearMediaItems()
        pipPlayer.pause(); pipPlayer.clearMediaItems()
    }

    private fun applyLoaded(id: String, l: Loaded) {
        resetPlayback()
        projectId = id
        projectName = l.o.optString("name", "My project")
        thumbs.clear(); thumbs.putAll(l.thumbs)
        pipThumbs.clear(); pipThumbs.putAll(l.pipThumbs)
        undoStack.clear(); redoStack.clear(); undoCount = 0; redoCount = 0
        clips = l.clips
        pipClips = l.pips
        nextId = maxOf(
            clips.maxOfOrNull { c -> maxOf(c.id, c.layers.maxOfOrNull { it.id } ?: 0L) } ?: 0L,
            pipClips.maxOfOrNull { it.id } ?: 0L,
            l.audio.maxOfOrNull { it.id } ?: 0L
        ) + 1
        selectedId = clips.firstOrNull()?.id
        selectedPipId = pipClips.firstOrNull()?.id
        selectedLayerId = null
        audioTracks = l.audio
        aspect = runCatching { Aspect.valueOf(l.o.getString("aspect")) }.getOrDefault(Aspect.Original)
        val savedQ = l.o.optInt("quality", 720)
        quality = if (savedQ in capabilities.supportedResolutions) savedQ else capabilities.supportedResolutions.last()
        fill = l.o.optBoolean("fill", false)
        val savedFps = l.o.optInt("fps", 0)
        fps = if (savedFps == 0 || savedFps in capabilities.supportedFps) savedFps else 0
        bitrateLevel = l.o.optInt("bitrate", 0)
        customBitrateMbps = l.o.optDouble("customMbps", 0.0).toFloat()
        val savedCodec = runCatching { VideoCodec.valueOf(l.o.optString("codec", "H264")) }.getOrDefault(VideoCodec.H264)
        videoCodec = if (savedCodec == VideoCodec.H265 && !capabilities.supportsH265) VideoCodec.H264 else savedCodec
        prefs.edit().putString("current", id).apply()
        if (l.dropped > 0) toast("${l.dropped} media item(s) removed: file no longer available")
    }

    private suspend fun loadInto(id: String): Boolean {
        val raw = withContext(Dispatchers.IO) { runCatching { File(projectsDir, "$id.json").readText() }.getOrNull() } ?: return false
        val l = withContext(Dispatchers.IO) { loadFromJson(raw) } ?: return false
        applyLoaded(id, l)
        return true
    }

    private fun startEmpty(name: String) {
        resetPlayback()
        projectId = System.currentTimeMillis().toString()
        projectName = name
        thumbs.clear(); pipThumbs.clear()
        undoStack.clear(); redoStack.clear(); undoCount = 0; redoCount = 0
        clips = emptyList(); pipClips = emptyList()
        selectedId = null; selectedPipId = null; selectedLayerId = null; audioTracks = emptyList()
        detectedSilences = emptyList(); detectedHighlights = emptyList(); detectedSceneCuts = emptyList(); aiResponse = null
        prefs.edit().putString("current", projectId).apply()
    }

    fun newProject() {
        viewModelScope.launch {
            saveNow()
            startEmpty("Project ${projects.size + 1}")
            saveNow()
        }
    }

    fun openProject(id: String) {
        if (id == projectId) return
        viewModelScope.launch {
            saveNow()
            if (!loadInto(id)) toast("Could not open that project")
        }
    }

    fun renameProject(id: String, name: String) {
        val clean = name.trim().ifBlank { return }
        if (id == projectId) { projectName = clean; return }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(projectsDir, "$id.json")
                    f.writeText(JSONObject(f.readText()).put("name", clean).toString())
                }
            }
            refreshProjects()
        }
    }

    fun duplicateProject(id: String) {
        viewModelScope.launch {
            if (id == projectId) saveNow()
            withContext(Dispatchers.IO) {
                runCatching {
                    val newId = System.currentTimeMillis().toString()
                    val o = JSONObject(File(projectsDir, "$id.json").readText())
                    o.put("name", o.optString("name", "Project") + " copy").put("updated", System.currentTimeMillis())
                    File(projectsDir, "$newId.json").writeText(o.toString())
                    val jpg = File(projectsDir, "$id.jpg")
                    if (jpg.exists()) jpg.copyTo(File(projectsDir, "$newId.jpg"), overwrite = true)
                }
            }
            refreshProjects()
        }
    }

    fun deleteProject(id: String) {
        val wasCurrent = id == projectId
        if (wasCurrent) projectId = ""
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                File(projectsDir, "$id.json").delete(); File(projectsDir, "$id.jpg").delete()
            }
            refreshProjects()
            if (wasCurrent) {
                val next = projects.firstOrNull()?.id
                if (next == null || !loadInto(next)) { startEmpty("My project"); saveNow() }
            }
        }
    }

    // ---------- importing (main & PiP) ----------
    private fun decodeBitmap(uri: Uri, maxDim: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / maxDim)
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    } catch (_: Exception) {
        null
    }

    fun addUris(uris: List<Uri>) {
        viewModelScope.launch {
            for (u in uris) {
                val loaded = withContext(Dispatchers.IO) { load(u) }
                if (loaded == null) { toast("Could not read media file"); continue }
                val (clip, thumb) = loaded
                record(true)
                clips = clips + clip
                if (thumb != null) thumbs[clip.id] = thumb
                selectedId = clip.id
            }
        }
    }

    fun addPipUris(uris: List<Uri>) {
        if (clips.isEmpty()) { toast("Add a main video or photo first before adding PiP"); return }
        viewModelScope.launch {
            for (u in uris) {
                if (pipClips.size >= 4) { toast("Up to 4 PiP overlay tracks"); break }
                val loaded = withContext(Dispatchers.IO) { load(u) }
                if (loaded == null) { toast("Could not read PiP media"); continue }
                val (base, thumb) = loaded
                record(true)
                val nextZ = (pipClips.maxOfOrNull { it.zIndex } ?: 0) + 1
                val offsetCorner = when (pipClips.size % 4) {
                    0 -> 0.45f to 0.45f
                    1 -> -0.45f to 0.45f
                    2 -> 0.45f to -0.45f
                    else -> -0.45f to -0.45f
                }
                val pip = PipClip(
                    id = base.id,
                    uri = base.uri,
                    label = displayName(base.uri).substringBeforeLast('.').take(16),
                    durationMs = base.durationMs,
                    width = base.width,
                    height = base.height,
                    startMs = 0L,
                    endMs = minOf(base.endMs, totalMs.coerceAtLeast(3000L)),
                    offsetMs = 0L,
                    isImage = base.isImage,
                    x = offsetCorner.first,
                    y = offsetCorner.second,
                    scale = 0.36f,
                    zIndex = nextZ
                )
                pipClips = pipClips + pip
                if (thumb != null) pipThumbs[pip.id] = thumb
                selectedPipId = pip.id
            }
        }
    }

    private fun load(uri: Uri): Pair<Clip, Bitmap?>? {
        val type = ctx.contentResolver.getType(uri) ?: ""
        if (type.startsWith("image/")) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            try {
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            } catch (_: Exception) { return null }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val thumb = decodeBitmap(uri, 320)
            return Clip(nextId++, uri, 60_000L, bounds.outWidth, bounds.outHeight, 0L, 3_000L, isImage = true) to thumb
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            val bmp = r.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)
            Clip(nextId++, uri, dur, w, h) to bmp
        } catch (_: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    // ---------- magnetic timeline snapping & clip operations ----------
    fun snapTimelineMs(candidateMs: Long, thresholdMs: Long = 250L): Long {
        if (!magneticSnap || clips.isEmpty()) return candidateMs.coerceAtLeast(0L)
        val anchors = mutableListOf(0L)
        var acc = 0L
        clips.forEach { acc += it.outputMs; anchors += acc }
        pipClips.forEach { anchors += it.offsetMs; anchors += it.timelineEndMs }
        audioTracks.forEach { anchors += it.offsetMs }
        val closest = anchors.minByOrNull { abs(it - candidateMs) } ?: return candidateMs.coerceAtLeast(0L)
        return if (abs(closest - candidateMs) <= thresholdMs) closest else candidateMs.coerceAtLeast(0L)
    }

    fun currentProjectCursorMs(): Long {
        if (previewAll) return projectPositionMs()
        val sel = selected ?: return 0L
        val before = clips.takeWhile { it.id != sel.id }.sumOf { it.outputMs }
        val local = if (sel.isImage) 0L else (player.currentPosition / sel.speed).toLong()
        return (before + local).coerceIn(0L, totalMs)
    }

    fun update(id: Long, f: (Clip) -> Clip) {
        record()
        clips = clips.map { if (it.id == id) f(it) else it }
    }

    fun split() {
        val c = selected ?: return
        if (c.isImage) { toast("Photos can't be split. Drag the handles to set duration."); return }
        val pos = player.currentPosition
        if (pos < 200 || pos > c.trimmedMs - 200) { toast("Move playhead inside the clip first"); return }
        record(true)
        val at = c.startMs + pos
        val splitFrac = pos.toFloat() / c.trimmedMs.coerceAtLeast(1L)
        val firstLayers = c.layers.filter { it.startFrac < splitFrac }.map {
            it.copy(
                startFrac = (it.startFrac / splitFrac).coerceIn(0f, 0.95f),
                endFrac = (minOf(it.endFrac, splitFrac) / splitFrac).coerceIn(0.05f, 1f)
            )
        }
        val secondLayers = c.layers.filter { it.endFrac > splitFrac }.map {
            val span = (1f - splitFrac).coerceAtLeast(0.05f)
            it.copy(
                id = nextId++,
                startFrac = ((maxOf(it.startFrac, splitFrac) - splitFrac) / span).coerceIn(0f, 0.95f),
                endFrac = ((it.endFrac - splitFrac) / span).coerceIn(0.05f, 1f)
            )
        }
        val first = c.copy(endMs = at, layers = firstLayers)
        val second = c.copy(id = nextId++, startMs = at, layers = secondLayers)
        thumbs[c.id]?.let { thumbs[second.id] = it }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { set(i, first); add(i + 1, second) }
        selectedId = second.id
    }

    fun trimToPlayhead(left: Boolean) {
        val c = selected ?: return
        if (c.isImage) { toast("Drag clip handles to change photo duration"); return }
        val pos = player.currentPosition
        if (pos < 200 || pos > c.trimmedMs - 200) { toast("Move playhead inside the clip first"); return }
        update(c.id) { if (left) it.copy(startMs = it.startMs + pos) else it.copy(endMs = it.startMs + pos) }
    }

    fun duplicate() {
        val c = selected ?: return
        record(true)
        val copy = c.copy(id = nextId++, groupId = null)
        thumbs[c.id]?.let { thumbs[copy.id] = it }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { add(i + 1, copy) }
        selectedId = copy.id
    }

    fun toggleGroupWithNext() {
        val c = selected ?: return
        val i = clips.indexOfFirst { it.id == c.id }
        if (c.groupId != null) {
            record(true)
            val gid = c.groupId
            clips = clips.map { if (it.groupId == gid) it.copy(groupId = null) else it }
            toast("Clip ungrouped")
            return
        }
        if (i < 0 || i >= clips.lastIndex) { toast("Select a clip with a next clip to group"); return }
        record(true)
        val gid = nextId++
        val next = clips[i + 1]
        clips = clips.map { if (it.id == c.id || it.id == next.id) it.copy(groupId = gid) else it }
        toast("Grouped 2 clips")
    }

    fun delete() {
        val c = selected ?: return
        record(true)
        val i = clips.indexOfFirst { it.id == c.id }
        clips = if (c.groupId != null) clips.filter { it.groupId != c.groupId } else clips.filter { it.id != c.id }
        selectedId = clips.getOrNull(minOf(i, clips.size - 1))?.id
        selectedLayerId = null
        if (clips.isEmpty()) { previewKey = null; previewImageId = -1L; previewBitmap = null; player.clearMediaItems() }
    }

    fun move(dir: Int) {
        val c = selected ?: return
        val gid = c.groupId
        if (gid != null) {
            val groupIndices = clips.mapIndexedNotNull { idx, cl -> if (cl.groupId == gid) idx else null }
            val firstIdx = groupIndices.first()
            val lastIdx = groupIndices.last()
            if (dir < 0 && firstIdx == 0) return
            if (dir > 0 && lastIdx == clips.lastIndex) return
            record(true)
            val mutable = clips.toMutableList()
            val group = groupIndices.map { mutable[it] }
            groupIndices.sortedDescending().forEach { mutable.removeAt(it) }
            val target = (firstIdx + dir).coerceIn(0, mutable.size)
            mutable.addAll(target, group)
            clips = mutable
            return
        }
        val i = clips.indexOfFirst { it.id == c.id }
        val j = i + dir
        if (j !in clips.indices) return
        record(true)
        clips = clips.toMutableList().apply { removeAt(i); add(j, c) }
    }

    // ---------- PiP track operations ----------
    fun updatePip(id: Long, f: (PipClip) -> PipClip) {
        record()
        pipClips = pipClips.map { if (it.id == id) f(it) else it }
    }

    fun deletePip(id: Long) {
        record(true)
        pipClips = pipClips.filter { it.id != id }
        if (selectedPipId == id) selectedPipId = pipClips.firstOrNull()?.id
    }

    fun duplicatePip(id: Long) {
        val p = pipClips.firstOrNull { it.id == id } ?: return
        if (pipClips.size >= 4) { toast("Up to 4 PiP tracks"); return }
        record(true)
        val copy = p.copy(
            id = nextId++,
            x = (p.x - 0.15f).coerceIn(-0.8f, 0.8f),
            y = (p.y - 0.15f).coerceIn(-0.8f, 0.8f),
            zIndex = (pipClips.maxOfOrNull { it.zIndex } ?: 0) + 1
        )
        pipThumbs[p.id]?.let { pipThumbs[copy.id] = it }
        pipClips = pipClips + copy
        selectedPipId = copy.id
    }

    fun reorderPipLayer(id: Long, up: Boolean) {
        val sorted = pipClips.sortedBy { it.zIndex }.toMutableList()
        val idx = sorted.indexOfFirst { it.id == id }
        val target = idx + if (up) 1 else -1
        if (idx < 0 || target !in sorted.indices) return
        record(true)
        val item = sorted.removeAt(idx)
        sorted.add(target, item)
        val reassigned = sorted.mapIndexed { i, p -> p.copy(zIndex = i + 1) }
        pipClips = reassigned
    }

    fun addPipKeyframe(id: Long, frac: Float) {
        val p = pipClips.firstOrNull { it.id == id } ?: return
        val t = frac.coerceIn(0f, 1f)
        val base = interpKeyframes(p.keyframes, t).copy(t = t)
        updatePip(id) { pc ->
            pc.copy(keyframes = (pc.keyframes.filter { abs(it.t - t) > 0.01f } + base).sortedBy { it.t })
        }
    }

    fun updatePipKeyframe(id: Long, index: Int, f: (Keyframe) -> Keyframe) {
        updatePip(id) { pc ->
            val l = pc.keyframes.toMutableList()
            if (index in l.indices) l[index] = f(l[index])
            pc.copy(keyframes = l.sortedBy { it.t })
        }
    }

    fun deletePipKeyframe(id: Long, index: Int) {
        record(true)
        pipClips = pipClips.map { pc ->
            if (pc.id == id) pc.copy(keyframes = pc.keyframes.filterIndexed { i, _ -> i != index }) else pc
        }
    }

    fun splitPipAtPlayhead() {
        val p = selectedPip ?: return
        val cursorMs = currentProjectCursorMs()
        if (cursorMs <= p.offsetMs + 250L || cursorMs >= p.timelineEndMs - 250L) {
            toast("Move playhead inside the selected PiP track to split")
            return
        }
        if (pipClips.size >= 4) {
            toast("Up to 4 PiP tracks supported")
            return
        }
        val elapsedOutMs = cursorMs - p.offsetMs
        record(true)
        if (p.isImage) {
            val first = p.copy(endMs = p.startMs + elapsedOutMs)
            val second = p.copy(
                id = nextId++,
                label = "${p.label}_2".take(16),
                startMs = 0L,
                endMs = (p.trimmedMs - elapsedOutMs).coerceAtLeast(250L),
                offsetMs = cursorMs,
                zIndex = (pipClips.maxOfOrNull { it.zIndex } ?: p.zIndex) + 1
            )
            pipThumbs[p.id]?.let { pipThumbs[second.id] = it }
            val idx = pipClips.indexOfFirst { it.id == p.id }
            pipClips = pipClips.toMutableList().apply { set(idx, first); add(idx + 1, second) }
            selectedPipId = second.id
        } else {
            val splitSourceMs = (p.startMs + (elapsedOutMs * p.speed).toLong()).coerceIn(p.startMs + 200L, p.endMs - 200L)
            val first = p.copy(endMs = splitSourceMs)
            val second = p.copy(
                id = nextId++,
                label = "${p.label}_2".take(16),
                startMs = splitSourceMs,
                endMs = p.endMs,
                offsetMs = cursorMs,
                zIndex = (pipClips.maxOfOrNull { it.zIndex } ?: p.zIndex) + 1
            )
            pipThumbs[p.id]?.let { pipThumbs[second.id] = it }
            val idx = pipClips.indexOfFirst { it.id == p.id }
            pipClips = pipClips.toMutableList().apply { set(idx, first); add(idx + 1, second) }
            selectedPipId = second.id
        }
        toast("Split PiP track at ${fmt(cursorMs)}")
    }

    fun toggleMuteAllMainClips() {
        if (clips.isEmpty()) return
        val allMuted = clips.all { it.isImage || it.muted }
        record(true)
        clips = clips.map { if (it.isImage) it else it.copy(muted = !allMuted) }
        selected?.let { applyClipSettings(it) }
        toast(if (!allMuted) "Main track audio muted" else "Main track audio unmuted")
    }

    fun extractAudioFromSelectedClip() {
        val c = selected ?: return
        if (c.isImage) { toast("Selected clip is a photo (no audio to extract)"); return }
        if (audioTracks.size >= 4) { toast("Up to 4 Audio Studio tracks"); return }
        val offsetBefore = clips.takeWhile { it.id != c.id }.sumOf { it.outputMs }
        record(true)
        val track = AudioTrack(
            id = nextId++,
            uri = c.uri,
            name = "Extracted ${displayName(c.uri).substringBeforeLast('.').take(14)}",
            volume = c.volume,
            offsetMs = offsetBefore,
            trimStartMs = c.startMs,
            trimEndMs = c.endMs,
            durationMs = c.outputMs,
            fadeInMs = c.fadeInMs,
            fadeOutMs = c.fadeOutMs
        )
        audioTracks = audioTracks + track
        clips = clips.map { if (it.id == c.id) it.copy(muted = true) else it }
        ensureWaveform(c.uri)
        selected?.let { applyClipSettings(it) }
        toast("Audio extracted to Audio Studio lane")
    }

    fun extractAudioFromSelectedPip() {
        val p = selectedPip ?: return
        if (p.isImage) { toast("Selected PiP is a photo (no audio to extract)"); return }
        if (audioTracks.size >= 4) { toast("Up to 4 Audio Studio tracks"); return }
        record(true)
        val track = AudioTrack(
            id = nextId++,
            uri = p.uri,
            name = "PiP ${p.label}",
            volume = p.volume,
            offsetMs = p.offsetMs,
            trimStartMs = p.startMs,
            trimEndMs = p.endMs,
            durationMs = p.outputMs
        )
        audioTracks = audioTracks + track
        pipClips = pipClips.map { if (it.id == p.id) it.copy(muted = true) else it }
        ensureWaveform(p.uri)
        selectedPip?.let { applyPipPreview(it) }
        toast("PiP audio extracted to Audio Studio lane")
    }

    fun activeVideoPip(timelineMs: Long): PipClip? {
        val sel = selectedPip
        if (sel != null && !sel.isImage && timelineMs in sel.offsetMs..sel.timelineEndMs) {
            return sel
        }
        val overlapping = pipClips
            .filter { !it.isImage && timelineMs in it.offsetMs..it.timelineEndMs }
            .maxByOrNull { it.zIndex }
        if (overlapping != null) return overlapping
        if (sel != null && !sel.isImage) return sel
        return pipClips.filter { !it.isImage }.maxByOrNull { it.zIndex }
    }

    fun applyPipPreview(pip: PipClip?) {
        if (pip == null || pip.isImage) {
            pipPlayer.pause()
            if (pipPreviewKey != null) { pipPlayer.clearMediaItems(); pipPreviewKey = null }
            return
        }
        val key = Triple(pip.id, pip.startMs, pip.endMs)
        if (key != pipPreviewKey) {
            pipPreviewKey = key
            val mi = MediaItem.Builder().setUri(pip.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(pip.startMs).setEndPositionMs(pip.endMs).build()
                ).build()
            pipPlayer.setMediaItem(mi)
            pipPlayer.prepare()
        }
        pipPlayer.volume = if (pip.muted) 0f else pip.volume.coerceIn(0f, 1f)
        pipPlayer.setPlaybackParameters(PlaybackParameters(pip.speed))
    }

    /**
     * Keeps [pipPlayer] (both PiP video frames and PiP audio) synchronized with the project timeline
     * clock [timelineMs] during playback and scrubbing.
     */
    fun syncPipPlayback(timelineMs: Long, mainIsPlaying: Boolean) {
        val target = activeVideoPip(timelineMs)
        if (target == null) {
            if (pipPlayer.isPlaying) pipPlayer.pause()
            return
        }
        applyPipPreview(target)
        val inWindow = timelineMs in target.offsetMs until target.timelineEndMs
        if (!inWindow) {
            if (pipPlayer.isPlaying) pipPlayer.pause()
            return
        }
        val expectedLocalMs = ((timelineMs - target.offsetMs) * target.speed).toLong()
            .coerceIn(0L, target.trimmedMs.coerceAtLeast(1L))
        val drift = abs(pipPlayer.currentPosition - expectedLocalMs)
        if (!mainIsPlaying) {
            if (pipPlayer.isPlaying) pipPlayer.pause()
            if (drift > 90L) pipPlayer.seekTo(expectedLocalMs)
        } else {
            if (pipPlayer.playbackState == Player.STATE_ENDED || drift > 320L) {
                pipPlayer.seekTo(expectedLocalMs)
            }
            if (!pipPlayer.isPlaying) {
                pipPlayer.play()
            }
        }
    }

    // ---------- LUT import ----------
    fun importLut(uri: Uri) {
        val c = selected ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = displayName(uri)
                    val raw = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return@runCatching null
                    val parsed = LutParser.parseCube(raw, name.substringBeforeLast('.')) ?: return@runCatching null
                    val dest = File(lutsDir, "lut_${System.currentTimeMillis()}.cube")
                    dest.writeText(raw)
                    dest.absolutePath to parsed.name
                }.getOrNull()
            }
            if (result == null) {
                toast("Invalid .cube 3D LUT file")
            } else {
                update(c.id) { it.copy(lutPath = result.first, lutName = result.second, lutIntensity = 1f) }
                toast("Applied LUT: ${result.second}")
            }
        }
    }

    // ---------- SRT import / export & speech captions ----------
    fun importSrt(uri: Uri) {
        if (clips.isEmpty()) { toast("Add a video clip first"); return }
        viewModelScope.launch {
            val cues = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return@runCatching emptyList()
                    SrtCodec.parse(raw)
                }.getOrDefault(emptyList())
            }
            if (cues.isEmpty()) { toast("No valid SRT cues found"); return@launch }
            record(true)
            var timelineAcc = 0L
            val updated = clips.map { c ->
                val clipStart = timelineAcc
                val clipEnd = timelineAcc + c.outputMs
                timelineAcc = clipEnd
                val matching = cues.filter { it.endMs > clipStart && it.startMs < clipEnd }
                if (matching.isEmpty()) c else {
                    val addedLayers = matching.map { cue ->
                        val sf = ((cue.startMs - clipStart).toFloat() / c.outputMs.coerceAtLeast(1L)).coerceIn(0f, 0.95f)
                        val ef = ((cue.endMs - clipStart).toFloat() / c.outputMs.coerceAtLeast(1L)).coerceIn(sf + 0.05f, 1f)
                        TextLayer(
                            id = nextId++,
                            text = cue.text,
                            y = -0.68f,
                            scale = 0.9f,
                            background = true,
                            template = CaptionTemplate.Boxed,
                            startFrac = sf,
                            endFrac = ef,
                            words = SrtCodec.buildWordTimings(cue.text)
                        )
                    }
                    c.copy(layers = c.layers + addedLayers)
                }
            }
            clips = updated
            toast("Imported ${cues.size} SRT subtitle(s)")
        }
    }

    fun exportSrt(uri: Uri) {
        val srt = SrtCodec.exportProjectSrt(clips)
        if (srt.isBlank()) { toast("No text or caption layers to export"); return }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(srt.toByteArray()) }
                    true
                }.getOrDefault(false)
            }
            toast(if (ok) "SRT subtitles exported" else "Failed to write SRT file")
        }
    }

    fun addDictatedCaption(spokenText: String) {
        val clean = spokenText.trim()
        if (clean.isEmpty()) return
        val c = selected ?: return
        val dur = c.trimmedMs.coerceAtLeast(1000L)
        val startFrac = if (c.isImage) 0f else (player.currentPosition.toFloat() / dur).coerceIn(0f, 0.85f)
        val estimatedDurFrac = ((clean.split(Regex("\\s+")).size * 420L).coerceIn(1200L, 6000L).toFloat() / dur)
        val endFrac = (startFrac + estimatedDurFrac).coerceIn(startFrac + 0.08f, 1f)
        val layer = TextLayer(
            id = nextId++,
            text = clean,
            y = -0.68f,
            scale = 0.95f,
            bold = true,
            background = true,
            template = CaptionTemplate.KaraokeHighlight,
            anim = TextAnim.Typewriter,
            startFrac = startFrac,
            endFrac = endFrac,
            words = SrtCodec.buildWordTimings(clean)
        )
        update(c.id) { it.copy(layers = it.layers + layer) }
        selectedLayerId = layer.id
        toast("Added timed caption")
    }

    // ---------- audio tracks ----------
    private fun displayName(uri: Uri): String = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "Audio"

    fun addAudio(uri: Uri, name: String? = null, offsetMs: Long = 0L, isVoiceover: Boolean = false) {
        if (audioTracks.size >= 6) { toast("Up to 6 audio tracks"); return }
        record(true)
        val first = audioTracks.isEmpty() && offsetMs == 0L && !isVoiceover
        val dur = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { runCatching { r.release() } }
        }.getOrDefault(0L)
        audioTracks = audioTracks + AudioTrack(
            id = nextId++,
            uri = uri,
            name = name ?: displayName(uri),
            loop = first,
            offsetMs = snapTimelineMs(offsetMs),
            durationMs = dur,
            isVoiceover = isVoiceover,
            voiceEnhance = isVoiceover
        )
        ensureWaveform(uri)
    }

    fun updateAudio(id: Long, f: (AudioTrack) -> AudioTrack) {
        record()
        audioTracks = audioTracks.map { if (it.id == id) f(it) else it }
    }

    fun removeAudio(id: Long) {
        record(true)
        audioTracks = audioTracks.filter { it.id != id }
    }

    fun addAudioVolumePoint(id: Long, frac: Float, gain: Float) {
        updateAudio(id) { t ->
            val pts = (t.volumePoints.filter { abs(it.t - frac) > 0.03f } + VolumePoint(frac.coerceIn(0f, 1f), gain.coerceIn(0f, 2f)))
                .sortedBy { it.t }
            t.copy(volumePoints = pts)
        }
    }

    fun ensureWaveform(uri: Uri) {
        val key = uri.toString()
        if (waves.containsKey(key) || !waveLoading.add(key)) return
        viewModelScope.launch {
            val w = withContext(Dispatchers.IO) { Waveform.compute(ctx, uri) } ?: FloatArray(0)
            waves[key] = w
            waveLoading.remove(key)
        }
    }

    // ---------- voice-over ----------
    fun startVoice(): Boolean {
        if (recording) return false
        val offset = currentProjectCursorMs()
        val f = File(ctx.filesDir, "voice_${System.currentTimeMillis()}.m4a")
        return try {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r; recordFile = f; recordOffsetMs = offset; recording = true
            if (clips.any { !it.isImage }) playAll()
            true
        } catch (_: Exception) {
            toast("Could not start recording")
            false
        }
    }

    fun stopVoice() {
        val r = recorder ?: return
        runCatching { r.stop() }
        r.release()
        recorder = null; recording = false
        player.pause()
        val f = recordFile ?: return
        if (f.exists() && f.length() > 1000) addAudio(Uri.fromFile(f), "Voiceover", recordOffsetMs, isVoiceover = true)
        else toast("Recording was too short")
    }

    // ---------- on-device smart analysis & AI Studio ----------
    fun runSilenceDetection() {
        val c = selected ?: return
        if (c.isImage) { toast("Select a video clip for silence detection"); return }
        viewModelScope.launch {
            aiBusy = true
            val peaks = waves[c.uri.toString()] ?: withContext(Dispatchers.IO) { Waveform.compute(ctx, c.uri) }
            if (peaks != null) {
                waves[c.uri.toString()] = peaks
                detectedSilences = MediaAnalyzer.detectSilencesFromPeaks(peaks)
                    .filter { it.endMs > c.startMs && it.startMs < c.endMs }
            }
            aiBusy = false
            toast("Found ${detectedSilences.size} silent section(s)")
        }
    }

    fun applyRemoveSilences() {
        val c = selected ?: return
        if (detectedSilences.isEmpty()) { toast("Run silence detection first"); return }
        val keepRanges = mutableListOf<Pair<Long, Long>>()
        var cursor = c.startMs
        for (s in detectedSilences.sortedBy { it.startMs }) {
            val segStart = maxOf(c.startMs, s.startMs)
            val segEnd = minOf(c.endMs, s.endMs)
            if (segStart - cursor >= 350L) keepRanges += cursor to segStart
            cursor = maxOf(cursor, segEnd)
        }
        if (c.endMs - cursor >= 350L) keepRanges += cursor to c.endMs
        if (keepRanges.isEmpty()) { toast("Entire clip is below silence threshold"); return }
        record(true)
        val newClips = keepRanges.mapIndexed { idx, (s, e) ->
            val nc = if (idx == 0) c.copy(startMs = s, endMs = e) else c.copy(id = nextId++, startMs = s, endMs = e, layers = emptyList())
            thumbs[c.id]?.let { thumbs[nc.id] = it }
            nc
        }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { removeAt(i); addAll(i, newClips) }
        selectedId = newClips.first().id
        detectedSilences = emptyList()
        toast("Removed silences -> ${newClips.size} tight clip(s)")
    }

    fun runHighlightDetection() {
        val c = selected ?: return
        if (c.isImage) { toast("Select a video clip for highlight detection"); return }
        viewModelScope.launch {
            aiBusy = true
            val peaks = waves[c.uri.toString()] ?: withContext(Dispatchers.IO) { Waveform.compute(ctx, c.uri) }
            if (peaks != null) {
                waves[c.uri.toString()] = peaks
                detectedHighlights = MediaAnalyzer.detectHighlightsFromPeaks(peaks)
                    .filter { it.timeMs in c.startMs..c.endMs }
            }
            aiBusy = false
            toast("Found ${detectedHighlights.size} highlight peak(s)")
        }
    }

    fun runSceneDetection() {
        val c = selected ?: return
        if (c.isImage) { toast("Select a video clip for scene detection"); return }
        viewModelScope.launch {
            aiBusy = true
            detectedSceneCuts = withContext(Dispatchers.IO) {
                MediaAnalyzer.detectSceneCuts(ctx, c.uri, c.startMs, c.endMs)
            }
            aiBusy = false
            toast("Found ${detectedSceneCuts.size} scene cut(s)")
        }
    }

    fun applySplitAtSceneCuts() {
        val c = selected ?: return
        val cuts = detectedSceneCuts.filter { it > c.startMs + 300L && it < c.endMs - 300L }.sorted()
        if (cuts.isEmpty()) { toast("No scene cuts to split"); return }
        record(true)
        val boundaries = listOf(c.startMs) + cuts + listOf(c.endMs)
        val parts = boundaries.zipWithNext().mapIndexed { idx, (s, e) ->
            val part = if (idx == 0) c.copy(startMs = s, endMs = e) else c.copy(id = nextId++, startMs = s, endMs = e, layers = emptyList())
            thumbs[c.id]?.let { thumbs[part.id] = it }
            part
        }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { removeAt(i); addAll(i, parts) }
        selectedId = parts.first().id
        detectedSceneCuts = emptyList()
        toast("Split into ${parts.size} scene(s)")
    }

    fun applySmartVerticalReframe() {
        val c = selected ?: return
        viewModelScope.launch {
            aiBusy = true
            val (cropL, cropR) = withContext(Dispatchers.IO) {
                MediaAnalyzer.computeSmartVerticalReframe(ctx, c.uri, c.startMs + c.trimmedMs / 2, c.width, c.height)
            }
            record(true)
            aspect = Aspect.R9x16
            fill = true
            clips = clips.map { if (it.id == c.id) it.copy(cropL = cropL, cropR = cropR) else it }
            aiBusy = false
            toast("Smart vertical reframe applied (9:16)")
        }
    }

    fun requestAiEdits() {
        viewModelScope.launch {
            aiBusy = true
            aiResponse = aiRepository.suggestEdits(clips, pipClips.size, audioTracks.size)
            aiBusy = false
        }
    }

    fun requestAiTitles() {
        viewModelScope.launch {
            aiBusy = true
            val captionText = clips.flatMap { it.layers }.joinToString("\n") { it.text }
            aiResponse = aiRepository.suggestTitles(projectName, totalMs, captionText)
            aiBusy = false
        }
    }

    fun requestAiClipOrder() {
        viewModelScope.launch {
            aiBusy = true
            aiResponse = aiRepository.suggestClipOrder(clips)
            aiBusy = false
        }
    }

    fun requestAiTranslateSubtitles(targetLanguage: String) {
        val srt = SrtCodec.exportProjectSrt(clips)
        val cues = SrtCodec.parse(srt)
        if (cues.isEmpty()) { toast("Add text or captions before translating"); return }
        viewModelScope.launch {
            aiBusy = true
            val (translated, resp) = aiRepository.translateSubtitles(cues, targetLanguage)
            aiResponse = resp
            if (translated.isNotEmpty()) {
                record(true)
                var idx = 0
                clips = clips.map { c ->
                    c.copy(layers = c.layers.map { l ->
                        val t = translated.getOrNull(idx++)
                        if (t != null) l.copy(text = t.text, words = SrtCodec.buildWordTimings(t.text)) else l
                    })
                }
            }
            aiBusy = false
        }
    }

    // ---------- keyframes, transitions, speed ramps ----------
    fun addKeyframe(frac: Float) {
        val c = selected ?: return
        val t = if (c.isImage) minOf(1f, (c.keyframes.maxOfOrNull { it.t }?.plus(0.25f)) ?: 0f) else frac.coerceIn(0f, 1f)
        val base = interpKeyframes(c.keyframes.sortedBy { it.t }, t).copy(t = t)
        update(c.id) { cl -> cl.copy(keyframes = (cl.keyframes.filter { abs(it.t - t) > 0.01f } + base).sortedBy { it.t }) }
    }

    fun updateKeyframe(index: Int, f: (Keyframe) -> Keyframe) {
        val c = selected ?: return
        update(c.id) { cl ->
            val l = cl.keyframes.toMutableList()
            if (index in l.indices) l[index] = f(l[index])
            cl.copy(keyframes = l.sortedBy { it.t })
        }
    }

    fun deleteKeyframe(index: Int) {
        val c = selected ?: return
        record(true)
        clips = clips.map { cl -> if (cl.id == c.id) cl.copy(keyframes = cl.keyframes.filterIndexed { i, _ -> i != index }) else cl }
    }

    fun clearKeyframes() {
        val c = selected ?: return
        update(c.id) { it.copy(keyframes = emptyList()) }
    }

    fun applyKfPreset(kind: Int) {
        val c = selected ?: return
        val kfs = when (kind) {
            0 -> listOf(Keyframe(0f, scale = 0.3f, opacity = 0f), Keyframe(0.18f, scale = 1.12f), Keyframe(0.3f))
            1 -> listOf(Keyframe(0f, x = -1.3f), Keyframe(0.2f))
            2 -> listOf(Keyframe(0f, scale = 0.2f, rotation = -90f, opacity = 0f), Keyframe(0.25f))
            else -> listOf(Keyframe(0f), Keyframe(1f, scale = 1.3f))
        }
        update(c.id) { it.copy(keyframes = kfs) }
    }

    fun setTransition(type: TransitionType, ms: Long) {
        val c = selected ?: return
        val i = clips.indexOfFirst { it.id == c.id }
        record(true)
        val fadeMs = if (type == TransitionType.None) 0L else ms
        clips = clips.mapIndexed { idx, cl ->
            when (idx) {
                i -> cl.copy(transitionType = type, transitionMs = fadeMs, fadeOutMs = if (type == TransitionType.DipBlack || type == TransitionType.Crossfade) fadeMs else 0L)
                i + 1 -> cl.copy(fadeInMs = if (type == TransitionType.DipBlack || type == TransitionType.Crossfade) fadeMs else 0L)
                else -> cl
            }
        }
    }

    fun speedRamp(kind: Int) {
        val c = selected ?: return
        if (c.isImage || c.trimmedMs < 1500) { toast("This clip is too short for a speed ramp"); return }
        record(true)
        val speeds = when (kind) {
            0 -> floatArrayOf(1f, 0.35f, 1f)
            1 -> floatArrayOf(1.8f, 0.4f, 1.8f)
            else -> floatArrayOf(0.5f, 2.0f, 0.75f)
        }
        val s1 = c.startMs + c.trimmedMs / 3
        val s2 = c.startMs + 2 * c.trimmedMs / 3
        val a = c.copy(endMs = s1, speed = speeds[0], fadeOutMs = 0L)
        val b = c.copy(id = nextId++, startMs = s1, endMs = s2, speed = speeds[1], layers = emptyList(), keyframes = emptyList(), fadeInMs = 0L, fadeOutMs = 0L)
        val d = c.copy(id = nextId++, startMs = s2, speed = speeds[2], layers = emptyList(), keyframes = emptyList(), fadeInMs = 0L)
        thumbs[c.id]?.let { thumbs[b.id] = it; thumbs[d.id] = it }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { removeAt(i); addAll(i, listOf(a, b, d)) }
        selectedId = b.id
    }

    // ---------- text & sticker layers ----------
    fun addLayer(text: String, scale: Float, y: Float, template: CaptionTemplate = CaptionTemplate.Classic) {
        val c = selected ?: return
        val layer = TextLayer(
            id = nextId++,
            text = text,
            scale = scale,
            y = y,
            template = template,
            words = SrtCodec.buildWordTimings(text)
        )
        update(c.id) { it.copy(layers = it.layers + layer) }
        selectedLayerId = layer.id
    }

    fun updateLayer(layerId: Long, f: (TextLayer) -> TextLayer) {
        val c = selected ?: return
        update(c.id) { cl ->
            cl.copy(layers = cl.layers.map {
                if (it.id == layerId) {
                    val updated = f(it)
                    if (updated.text != it.text) updated.copy(words = SrtCodec.buildWordTimings(updated.text)) else updated
                } else it
            })
        }
    }

    fun deleteLayer(layerId: Long) {
        val c = selected ?: return
        record(true)
        clips = clips.map { if (it.id == c.id) it.copy(layers = it.layers.filter { l -> l.id != layerId }) else it }
        selectedLayerId = null
    }

    private fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()

    // ---------- preview ----------
    private fun clipItem(c: Clip): MediaItem = MediaItem.Builder().setUri(c.uri)
        .setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()
        ).build()

    private fun applyClipSettings(c: Clip, kfFrac: Float = -1f) {
        player.setPlaybackParameters(PlaybackParameters(c.speed))
        player.volume = if (c.muted) 0f else c.volume.coerceAtMost(1f)
        player.setVideoEffects(buildVideoEffects(ctx, c, null, false, 0, kfFrac))
    }

    fun applyPreview(c: Clip, kfFrac: Float = -1f) {
        if (previewAll) return
        if (c.isImage) {
            pendingSeek = -1L
            player.pause()
            if (previewKey != null) { player.clearMediaItems(); previewKey = null }
            if (previewImageId != c.id) {
                previewImageId = c.id
                viewModelScope.launch { previewBitmap = withContext(Dispatchers.IO) { decodeBitmap(c.uri, 1600) } }
            }
            return
        }
        previewBitmap = null; previewImageId = -1L
        val key = Triple(c.id, c.startMs, c.endMs)
        if (key != previewKey) {
            previewKey = key
            player.setMediaItem(clipItem(c))
            player.prepare()
        }
        applyClipSettings(c, kfFrac)
        if (pendingSeek >= 0) { player.seekTo(pendingSeek); pendingSeek = -1L }
    }

    fun scrubTo(c: Clip, localMs: Long) {
        player.pause()
        pipPlayer.pause()
        if (previewAll) {
            previewAll = false; player.clearMediaItems(); previewKey = null
            if (c.id == selectedId) { selected?.let { applyPreview(it) } }
        }
        if (c.id != selectedId) {
            selectedId = c.id
            pendingSeek = localMs
        } else if (!c.isImage) {
            player.seekTo(localMs)
        }
        val before = clips.takeWhile { it.id != c.id }.sumOf { it.outputMs }
        val timelineMs = before + (localMs / c.speed).toLong()
        syncPipPlayback(timelineMs, mainIsPlaying = false)
    }

    fun playAll() {
        val vids = clips.filter { !it.isImage }
        if (vids.isEmpty()) { toast("Add a video first"); return }
        previewBitmap = null; previewImageId = -1L
        playlist = vids; previewAll = true; previewKey = null
        val start = vids.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        player.setMediaItems(vids.map { clipItem(it) }, start, 0L)
        player.prepare()
        applyClipSettings(vids[start])
        selectedId = vids[start].id
        player.play()
        val startTimelineMs = vids.take(start).sumOf { it.outputMs }
        syncPipPlayback(startTimelineMs, mainIsPlaying = true)
    }

    private fun syncPlaylistItem() {
        val c = playlist.getOrNull(player.currentMediaItemIndex) ?: return
        selectedId = c.id
        applyClipSettings(c)
    }

    fun stopPlayAll() {
        if (!previewAll) return
        previewAll = false
        player.pause(); player.clearMediaItems(); previewKey = null
        pipPlayer.pause()
        selected?.let { applyPreview(it) }
    }

    private fun leavePlayAll() {
        if (!previewAll) return
        previewAll = false
        player.pause(); player.clearMediaItems(); previewKey = null
        pipPlayer.pause()
        viewModelScope.launch { delay(150); selected?.let { applyPreview(it) } }
    }

    fun projectPositionMs(): Long {
        if (!previewAll) return 0L
        val idx = player.currentMediaItemIndex
        val before = playlist.take(idx).sumOf { it.outputMs }
        val c = playlist.getOrNull(idx)
        return before + (player.currentPosition / (c?.speed ?: 1f)).toLong()
    }

    fun playlistTotalMs(): Long = if (previewAll) playlist.sumOf { it.outputMs } else 0L

    fun seekProject(ms: Long) {
        var acc = 0L
        for ((i, c) in playlist.withIndex()) {
            if (ms < acc + c.outputMs || i == playlist.lastIndex) {
                player.seekTo(i, ((ms - acc) * c.speed).toLong().coerceAtLeast(0L))
                syncPipPlayback(ms, mainIsPlaying = player.isPlaying)
                return
            }
            acc += c.outputMs
        }
    }

    fun togglePlay() {
        if (!previewAll && selected?.isImage == true) return
        if (player.isPlaying) {
            player.pause()
            pipPlayer.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                if (previewAll) player.seekTo(0, 0L) else player.seekTo(0)
            }
            player.play()
            syncPipPlayback(currentProjectCursorMs(), mainIsPlaying = true)
        }
    }

    // ---------- professional export engine ----------
    fun applyPreset(kind: Int) {
        val maxQ = capabilities.supportedResolutions.last()
        when (kind) {
            0 -> { aspect = Aspect.R9x16; quality = minOf(1080, maxQ); fill = true; fps = 30; bitrateLevel = 2; customBitrateMbps = 0f }
            1 -> { aspect = Aspect.R16x9; quality = minOf(1080, maxQ); fill = true; fps = 0; bitrateLevel = 2; customBitrateMbps = 0f }
            2 -> { aspect = Aspect.R4x5; quality = minOf(1080, maxQ); fill = true; fps = 30; bitrateLevel = 1; customBitrateMbps = 0f }
            3 -> { aspect = Aspect.R9x16; quality = 720; fill = true; fps = 30; bitrateLevel = 1; customBitrateMbps = 0f }
        }
    }

    fun outputSize(): Pair<Int, Int> {
        val first = clips.first()
        val ratio = aspect.ratio ?: (first.width.toFloat() / first.height.coerceAtLeast(1).toFloat())
        val q = quality
        var w: Int
        var h: Int
        if (ratio >= 1f) { h = q; w = (q * ratio).roundToInt() } else { w = q; h = (q / ratio).roundToInt() }
        w -= w % 2; h -= h % 2
        return w.coerceAtLeast(256) to h.coerceAtLeast(256)
    }

    fun effectiveBitrateBps(w: Int, h: Int): Int {
        if (customBitrateMbps > 0.5f) {
            return (customBitrateMbps * 1_000_000f).toInt().coerceIn(1_000_000, 80_000_000)
        }
        val f = if (fps > 0) fps else 30
        val bpp = when (bitrateLevel) { 1 -> 0.10; 2 -> 0.16; 3 -> 0.24; else -> 0.09 }
        val codecFactor = if (videoCodec == VideoCodec.H265) 0.72 else 1.0
        return (w.toLong() * h * f * bpp * codecFactor).toInt().coerceIn(1_500_000, 60_000_000)
    }

    private fun preflight(): String? {
        clips.forEachIndexed { i, c ->
            if (!canOpen(c.uri)) return "Clip ${i + 1} is no longer available. Delete or re-import it."
        }
        pipClips.forEachIndexed { i, p ->
            if (!canOpen(p.uri)) return "PiP track ${i + 1} (“${p.label}”) is no longer available."
        }
        audioTracks.forEach {
            if (!canOpen(it.uri)) return "Audio track “${it.name}” is no longer available."
        }
        val (w, h) = outputSize()
        val need = (totalMs / 1000.0 * effectiveBitrateBps(w, h) / 8.0 * 2.2).toLong() + 30_000_000L
        val free = StatFs(ctx.cacheDir.path).availableBytes
        if (free < need) return "Not enough free storage. Free about ${need / 1_000_000} MB and retry."
        return null
    }

    fun startExport() {
        if (clips.isEmpty() || export is ExportState.Running) return
        player.pause()
        pipPlayer.pause()
        export = ExportState.Running(0f, "Checking media & encoder…")
        viewModelScope.launch {
            val problem = withContext(Dispatchers.IO) { preflight() }
            if (problem != null) { export = ExportState.Failed(problem); return@launch }
            runExport(useFallbackCodec = false)
        }
    }

    private fun runExport(useFallbackCodec: Boolean) {
        val (w, h) = outputSize()
        val layout = if (fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT
        val comp = buildComposition(
            ctx = ctx,
            clips = clips,
            presentation = Presentation.createForWidthAndHeight(w, h, layout),
            outputWidth = w,
            outputHeight = h,
            tracks = audioTracks,
            pipClips = pipClips,
            fps = fps,
            pipFallbacks = pipThumbs.toMap()
        )
        val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        activeExportFile = out

        val mime = if (useFallbackCodec || !capabilities.supportsH265) MimeTypes.VIDEO_H264 else videoCodec.mimeType
        val encoderFactory = DefaultEncoderFactory.Builder(ctx)
            .setEnableFallback(true)
            .apply {
                if (bitrateLevel > 0 || customBitrateMbps > 0.5f) {
                    setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(effectiveBitrateBps(w, h))
                            .build()
                    )
                }
            }
            .build()

        val t = Transformer.Builder(ctx)
            .setVideoMimeType(mime)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoderFactory)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    viewModelScope.launch {
                        export = ExportState.Running(0.98f, "Validating MP4 streams…")
                        val expectAudio = audioTracks.isNotEmpty() || clips.any { !it.isImage && !it.muted }
                        val validation = withContext(Dispatchers.IO) { ExportValidator.validate(out, expectAudio = false) }
                        if (!validation.valid) {
                            out.delete()
                            export = ExportState.Failed(validation.summary)
                            ExportService.stop(ctx)
                            return@launch
                        }
                        val uri = withContext(Dispatchers.IO) { saveToGallery(out) }
                        activeExportFile = null
                        export = if (uri != null) ExportState.Done(uri, validation)
                        else ExportState.Failed("Could not save to Movies/VideoEditor. Check free storage.")
                        ExportService.stop(ctx, if (uri != null) "Saved (${validation.summary})" else null)
                    }
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    out.delete()
                    activeExportFile = null
                    // Automatic recoverable fallback: retry H.264 if H.265 or hardware encoder failed
                    if (!useFallbackCodec && videoCodec == VideoCodec.H265) {
                        export = ExportState.Running(0f, "Retrying with H.264 fallback…")
                        runExport(useFallbackCodec = true)
                        return
                    }
                    export = ExportState.Failed(exportException.message ?: "Export failed")
                    ExportService.stop(ctx)
                }
            })
            .build()

        transformer = t
        ExportService.start(ctx)
        t.start(comp, out.absolutePath)

        viewModelScope.launch {
            val holder = ProgressHolder()
            while (export is ExportState.Running && transformer === t) {
                if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                    val pct = holder.progress.coerceIn(0, 97)
                    val label = if (pipClips.isNotEmpty()) "Compositing ${pipClips.size} PiP + main video… $pct%" else "Encoding video… $pct%"
                    export = ExportState.Running(pct / 100f, label)
                    ExportService.progress(ctx, pct, label)
                }
                delay(250)
            }
        }
    }

    fun cancelExport() {
        transformer?.cancel()
        transformer = null
        activeExportFile?.delete()
        activeExportFile = null
        export = ExportState.Idle
        ExportService.stop(ctx)
    }

    fun dismissExport() { export = ExportState.Idle }

    private fun saveToGallery(file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VideoEditor_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VideoEditor")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { o -> file.inputStream().use { it.copyTo(o) } }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            file.delete()
            uri
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }

    override fun onCleared() {
        runCatching { recorder?.stop() }
        recorder?.release()
        transformer?.cancel()
        activeExportFile?.delete()
        player.release()
        pipPlayer.release()
    }
}
