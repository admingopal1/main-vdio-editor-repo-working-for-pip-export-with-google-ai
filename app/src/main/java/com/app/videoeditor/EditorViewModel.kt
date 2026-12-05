@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.app.videoeditor

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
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
import androidx.compose.runtime.mutableLongStateOf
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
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
    private val fontsDir = File(ctx.filesDir, "fonts").apply { mkdirs() }
    private val reversedDir = File(ctx.filesDir, "reversed").apply { mkdirs() }
    private val generatedMediaDir = File(ctx.filesDir, "generated_media").apply { mkdirs() }

    val thumbnailCache = MediaThumbnailCache(ctx)
    val playbackClock = PlaybackClock()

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
    var canvasBackground by mutableStateOf(CanvasBackground())
    var fps by mutableStateOf(0)            // 0 = keep original, else target fps from capabilities
    var bitrateLevel by mutableStateOf(0)   // 0 auto, 1 balanced, 2 high, 3 max
    var customBitrateMbps by mutableStateOf(0f) // >0 overrides preset
    var audioBitrateKbps by mutableIntStateOf(192)
    var videoCodec by mutableStateOf(VideoCodec.H264)
    var safeZone by mutableStateOf(false)
    var magneticSnap by mutableStateOf(true)
    var rippleEditEnabled by mutableStateOf(false)
    var bypassGrading by mutableStateOf(false)
    var previewQualityDraft by mutableStateOf(false)
    var trackLockedMain by mutableStateOf(false)
    var trackLockedPip by mutableStateOf(false)
    var trackLockedAudio by mutableStateOf(false)
    var markers by mutableStateOf(listOf<TimelineMarker>()); internal set
    var multiSelectedIds by mutableStateOf(setOf<Long>())
    var copiedAttributes by mutableStateOf<ClipAttributes?>(null); private set
    var copiedKeyframes by mutableStateOf<List<Keyframe>>(emptyList()); private set
    var customPresets by mutableStateOf<List<CustomGradePreset>>(emptyList()); private set
    var missingMediaRefs by mutableStateOf<List<MissingMediaRef>>(emptyList()); private set
    var mediaLibrary by mutableStateOf<List<MediaLibraryEntry>>(emptyList()); private set
    var exportHistory by mutableStateOf<List<ExportHistoryEntry>>(emptyList()); private set
    private val pendingMissingClipsJson = mutableMapOf<Long, JSONObject>()
    private val pendingMissingPipsJson = mutableMapOf<Long, JSONObject>()
    private val pendingMissingAudioJson = mutableMapOf<Long, JSONObject>()
    var audioTracks by mutableStateOf(listOf<AudioTrack>()); internal set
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
    val clipFilmstrips = mutableStateMapOf<Long, List<Bitmap>>()
    private val filmstripLoading = mutableSetOf<Long>()

    // ---------- smart analysis, beat sync & reverse state ----------
    var detectedSilences by mutableStateOf<List<SilenceSegment>>(emptyList()); private set
    var detectedHighlights by mutableStateOf<List<HighlightMoment>>(emptyList()); private set
    var detectedSceneCuts by mutableStateOf<List<Long>>(emptyList()); private set
    var lastBeatResult by mutableStateOf<BeatAnalysisResult?>(null); private set
    var speechLanguageTag by mutableStateOf("en-US")
    var reversingClip by mutableStateOf(false); private set
    var reverseProgress by mutableStateOf(0f); private set
    var aiBusy by mutableStateOf(false); private set
    var aiResponse by mutableStateOf<AiAssistantResponse?>(null); private set

    val player: ExoPlayer = ExoPlayer.Builder(ctx).build()
    val pipPlayer: ExoPlayer = ExoPlayer.Builder(ctx).build()
    val audioPreviewPlayer: ExoPlayer = ExoPlayer.Builder(ctx).build()
    val multiPipController = MultiPipPlaybackController(ctx, pipPlayer)
    val multiAudioEngine = MultiTrackAudioPreviewEngine(ctx, audioPreviewPlayer)

    var isPhotoPlaying by mutableStateOf(false); private set
    var photoLocalMs by mutableLongStateOf(0L); private set
    var activePlaylistIndex by mutableIntStateOf(0); private set
    private var photoTickerJob: Job? = null
    val isPlaybackActive: Boolean get() = player.isPlaying || isPhotoPlaying

    fun pipPlayerFor(pipId: Long): ExoPlayer? = multiPipController.playerFor(pipId)

    private var nextId = 1L
    private var previewKey: Triple<Long, Long, Long>? = null
    private var previewImageId = -1L
    private var pendingSeek = -1L
    private var playlist: List<Clip> = emptyList()
    private var transformer: Transformer? = null
    private var activeExportFile: File? = null
    private val activeTempExportFiles = mutableListOf<File>()

    private fun cleanupTempExportFiles() {
        activeTempExportFiles.forEach { runCatching { it.delete() } }
        activeTempExportFiles.clear()
    }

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
        ProjectSnapshot(
            clips = clips,
            pipClips = pipClips,
            audioTracks = audioTracks,
            markers = markers,
            aspect = aspect,
            fill = fill,
            canvasBackground = canvasBackground,
            selectedId = selectedId,
            selectedPipId = selectedPipId,
            selectedLayerId = selectedLayerId
        )

    private fun record(force: Boolean = false) {
        leavePlayAll()
        val now = SystemClock.uptimeMillis()
        if (force || lastRecord == 0L || now - lastRecord > 800) {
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
        markers = s.markers
        aspect = s.aspect
        fill = s.fill
        canvasBackground = s.canvasBackground
        if (s.selectedId != null) selectedId = s.selectedId
        if (s.selectedPipId != null) selectedPipId = s.selectedPipId
        selectedLayerId = s.selectedLayerId
        fixSelection()
    }

    private fun fixSelection() {
        leavePlayAll()
        if (clips.none { it.id == selectedId }) selectedId = clips.firstOrNull()?.id
        if (pipClips.none { it.id == selectedPipId }) selectedPipId = pipClips.firstOrNull()?.id
        multiSelectedIds = multiSelectedIds.filterTo(mutableSetOf()) { id -> clips.any { it.id == id } }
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
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (previewAll && playbackState == Player.STATE_ENDED && !isPhotoPlaying) {
                    val nextIdx = activePlaylistIndex + 1
                    if (nextIdx in playlist.indices) {
                        startPlaylistClipAt(nextIdx, 0L, autoPlay = true)
                    } else {
                        player.pause()
                        multiPipController.pauseAll()
                        multiAudioEngine.pauseAll()
                        syncPlaybackClock()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncPlaybackClock()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                syncPlaybackClock()
            }
        })
        viewModelScope.launch {
            val (loadedLib, loadedExportHistory, loadedPresets) = withContext(Dispatchers.IO) {
                ctx.cacheDir.listFiles { f ->
                    f.name.startsWith("export_") || f.name.startsWith("silence_")
                }?.forEach { it.delete() }
                migrateOldProject()
                Triple(
                    MediaLibraryStore.load(projectsDir),
                    ExportHistoryStore.load(projectsDir),
                    CustomPresetStore.load(projectsDir)
                )
            }
            mediaLibrary = loadedLib
            exportHistory = loadedExportHistory
            customPresets = loadedPresets
            refreshProjects()
            val last = prefs.getString("current", null)
            val target = projects.firstOrNull { it.id == last }?.id ?: projects.firstOrNull()?.id
            if (target == null || !loadInto(target)) { startEmpty("My project"); saveNow() }
            snapshotFlow {
                listOf<Any?>(
                    clips, pipClips, audioTracks, markers, aspect, quality, fill,
                    canvasBackground, fps, bitrateLevel, customBitrateMbps, audioBitrateKbps, videoCodec, projectName
                )
            }.debounce(600).collect { saveNow() }
        }
    }

    private fun migrateOldProject() {
        val old = prefs.getString("project", null) ?: return
        val hasProjects = projectsDir.listFiles { f -> f.extension == "json" }?.isNotEmpty() == true
        if (!hasProjects) {
            runCatching {
                val o = JSONObject(old).put("name", "My project").put("updated", System.currentTimeMillis())
                writeTextAtomic(File(projectsDir, "1.json"), o.toString())
            }
        }
        prefs.edit().remove("project").apply()
    }

    // ---------- projects ----------
    fun serializeProjectJson(): String {
        val o = JSONObject()
        o.put("schemaVersion", PROJECT_SCHEMA_VERSION)
        o.put("name", projectName); o.put("updated", System.currentTimeMillis())
        o.put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
        o.put("pips", JSONArray().apply { pipClips.forEach { put(it.toJson()) } })
        o.put("audio", JSONArray().apply { audioTracks.forEach { put(it.toJson()) } })
        o.put("markers", JSONArray().apply { markers.forEach { put(it.toJson()) } })
        o.put("aspect", aspect.name); o.put("quality", quality); o.put("fill", fill)
        o.put("bgMode", canvasBackground.mode.name)
        o.put("bgCol1", canvasBackground.primaryColor)
        o.put("bgCol2", canvasBackground.secondaryColor)
        o.put("fps", fps); o.put("bitrate", bitrateLevel)
        o.put("customMbps", customBitrateMbps.toDouble())
        o.put("audioKbps", audioBitrateKbps)
        o.put("codec", videoCodec.name)
        return o.toString()
    }

    private suspend fun saveNow() {
        val id = projectId
        if (id.isEmpty()) return
        val nowMs = System.currentTimeMillis()
        val json = serializeProjectJson()
        val thumb = clips.firstOrNull()?.let { thumbs[it.id] }
        val clipCountSnap = clips.size
        val durationSnap = totalMs
        val nameSnap = projectName
        withContext(Dispatchers.IO) {
            val recoveryFile = File(projectsDir, "$id.autosave.tmp")
            writeTextAtomic(recoveryFile, json)
            writeTextAtomic(File(projectsDir, "$id.json"), json)
            recoveryFile.delete()
            val jpg = File(projectsDir, "$id.jpg")
            if (thumb != null && !thumb.isRecycled) {
                runCatching { jpg.outputStream().use { thumb.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            } else {
                jpg.delete()
            }
        }
        // Update only this project's summary in memory instead of re-reading every JSON file on disk
        val updated = ProjectInfo(id, nameSnap, nowMs, clipCountSnap, durationSnap)
        projects = (listOf(updated) + projects.filterNot { it.id == id }).sortedByDescending { it.updated }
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
        val missing: List<MissingMediaRef>,
        val missingClipsJson: Map<Long, JSONObject>,
        val missingPipsJson: Map<Long, JSONObject>,
        val missingAudioJson: Map<Long, JSONObject>,
        val audio: List<AudioTrack>,
        val markers: List<TimelineMarker>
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
        val missing = mutableListOf<MissingMediaRef>()
        val mClips = mutableMapOf<Long, JSONObject>()
        val mPips = mutableMapOf<Long, JSONObject>()
        val mAudio = mutableMapOf<Long, JSONObject>()

        for (i in 0 until arr.length()) {
            val cJson = arr.getJSONObject(i)
            val c = clipFromJson(cJson)
            if (c.isImage) {
                val b = decodeBitmap(c.uri, 320)
                if (b != null) { list += c; th[c.id] = b } else {
                    missing += MissingMediaRef("Clip", c.id, c.uri.lastPathSegment ?: "Photo ${i + 1}", c.uri.toString())
                    mClips[c.id] = cJson
                }
            } else {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, c.uri)
                    r.getScaledFrameAtTime(c.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)?.let { th[c.id] = it }
                    list += c
                } catch (_: Exception) {
                    missing += MissingMediaRef("Clip", c.id, c.uri.lastPathSegment ?: "Clip ${i + 1}", c.uri.toString())
                    mClips[c.id] = cJson
                } finally { runCatching { r.release() } }
            }
        }
        val pips = mutableListOf<PipClip>()
        val pTh = mutableMapOf<Long, Bitmap>()
        val pArr = o.optJSONArray("pips")
        if (pArr != null) {
            for (i in 0 until pArr.length()) {
                val pJson = pArr.getJSONObject(i)
                val p = pipFromJson(pJson)
                if (p.isImage) {
                    val b = decodeBitmap(p.uri, 320)
                    if (b != null) { pips += p; pTh[p.id] = b } else {
                        missing += MissingMediaRef("PiP", p.id, p.label, p.uri.toString())
                        mPips[p.id] = pJson
                    }
                } else {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(ctx, p.uri)
                        r.getScaledFrameAtTime(p.startMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)?.let { pTh[p.id] = it }
                        pips += p
                    } catch (_: Exception) {
                        missing += MissingMediaRef("PiP", p.id, p.label, p.uri.toString())
                        mPips[p.id] = pJson
                    } finally { runCatching { r.release() } }
                }
            }
        }
        val tracks = mutableListOf<AudioTrack>()
        val aArr = o.optJSONArray("audio")
        if (aArr != null) {
            for (i in 0 until aArr.length()) {
                val aJson = aArr.getJSONObject(i)
                val t = audioFromJson(aJson)
                if (canOpen(t.uri)) tracks += t else {
                    missing += MissingMediaRef("Audio", t.id, t.name, t.uri.toString())
                    mAudio[t.id] = aJson
                }
            }
        } else {
            val ms = o.optString("music", "")
            if (ms.isNotBlank() && ms != "null") {
                val u = Uri.parse(ms)
                if (canOpen(u)) tracks += AudioTrack(900_000L, u, displayName(u), o.optDouble("musicVolume", 1.0).toFloat(), loop = true)
            }
        }
        val loadedMarkers = mutableListOf<TimelineMarker>()
        val mArr = o.optJSONArray("markers")
        if (mArr != null) {
            for (i in 0 until mArr.length()) loadedMarkers += markerFromJson(mArr.getJSONObject(i))
        }
        Loaded(o, list, pips, th, pTh, missing, mClips, mPips, mAudio, tracks, loadedMarkers.sortedBy { it.timeMs })
    }.getOrNull()

    private fun resetPlayback() {
        previewAll = false
        stopPhotoTicker()
        photoLocalMs = 0L
        previewKey = null
        previewImageId = -1L; previewBitmap = null; pendingSeek = -1L
        player.pause(); player.clearMediaItems()
        multiPipController.clearAll()
        multiAudioEngine.clearAll()
    }

    private fun applyLoaded(id: String, l: Loaded) {
        resetPlayback()
        projectId = id
        projectName = l.o.optString("name", "My project")
        thumbs.clear(); thumbs.putAll(l.thumbs)
        pipThumbs.clear(); pipThumbs.putAll(l.pipThumbs)
        clipFilmstrips.clear(); filmstripLoading.clear()
        thumbnailCache.clearMemory()
        l.thumbs.forEach { (k, b) -> thumbnailCache.put("thumb_$k", b) }
        l.pipThumbs.forEach { (k, b) -> thumbnailCache.put("pip_$k", b) }
        undoStack.clear(); redoStack.clear(); undoCount = 0; redoCount = 0
        multiSelectedIds = emptySet()
        pendingMissingClipsJson.clear(); pendingMissingClipsJson.putAll(l.missingClipsJson)
        pendingMissingPipsJson.clear(); pendingMissingPipsJson.putAll(l.missingPipsJson)
        pendingMissingAudioJson.clear(); pendingMissingAudioJson.putAll(l.missingAudioJson)
        missingMediaRefs = l.missing
        clips = l.clips
        pipClips = l.pips
        markers = l.markers
        nextId = maxOf(
            clips.maxOfOrNull { c -> maxOf(c.id, c.layers.maxOfOrNull { it.id } ?: 0L) } ?: 0L,
            pipClips.maxOfOrNull { it.id } ?: 0L,
            l.audio.maxOfOrNull { it.id } ?: 0L,
            markers.maxOfOrNull { it.id } ?: 0L
        ) + 1
        selectedId = clips.firstOrNull()?.id
        selectedPipId = pipClips.firstOrNull()?.id
        selectedLayerId = null
        audioTracks = l.audio
        aspect = runCatching { Aspect.valueOf(l.o.getString("aspect")) }.getOrDefault(Aspect.Original)
        val savedQ = l.o.optInt("quality", 720)
        quality = if (savedQ in capabilities.supportedResolutions) savedQ else capabilities.supportedResolutions.last()
        fill = l.o.optBoolean("fill", false)
        val bgMode = runCatching { CanvasBackgroundMode.valueOf(l.o.optString("bgMode", "Black")) }.getOrDefault(CanvasBackgroundMode.Black)
        canvasBackground = CanvasBackground(
            mode = bgMode,
            primaryColor = l.o.optInt("bgCol1", 0xFF000000.toInt()),
            secondaryColor = l.o.optInt("bgCol2", 0xFF1A2342.toInt())
        )
        val savedFps = l.o.optInt("fps", 0)
        fps = if (savedFps == 0 || savedFps in capabilities.supportedFps) savedFps else 0
        bitrateLevel = l.o.optInt("bitrate", 0)
        customBitrateMbps = l.o.optDouble("customMbps", 0.0).toFloat()
        audioBitrateKbps = l.o.optInt("audioKbps", 192).coerceIn(128, 320)
        val savedCodec = runCatching { VideoCodec.valueOf(l.o.optString("codec", "H264")) }.getOrDefault(VideoCodec.H264)
        videoCodec = if (savedCodec == VideoCodec.H265 && !capabilities.supportsH265) VideoCodec.H264 else savedCodec
        prefs.edit().putString("current", id).apply()
        if (l.missing.isNotEmpty()) toast("${l.missing.size} missing media file(s) need relinking")
    }

    private suspend fun loadInto(id: String): Boolean {
        val mainFile = File(projectsDir, "$id.json")
        val crashDraft = File(projectsDir, "$id.autosave.tmp")
        val targetFile = if (crashDraft.exists() && crashDraft.lastModified() > mainFile.lastModified()) crashDraft else mainFile
        val raw = withContext(Dispatchers.IO) { runCatching { targetFile.readText() }.getOrNull() } ?: return false
        val l = withContext(Dispatchers.IO) { loadFromJson(raw) } ?: return false
        applyLoaded(id, l)
        if (targetFile == crashDraft) toast("Recovered unsaved session draft")
        return true
    }

    private fun startEmpty(name: String) {
        resetPlayback()
        projectId = System.currentTimeMillis().toString()
        projectName = name
        thumbs.clear(); pipThumbs.clear(); clipFilmstrips.clear(); filmstripLoading.clear()
        thumbnailCache.clearMemory()
        undoStack.clear(); redoStack.clear(); undoCount = 0; redoCount = 0
        multiSelectedIds = emptySet()
        pendingMissingClipsJson.clear(); pendingMissingPipsJson.clear(); pendingMissingAudioJson.clear()
        missingMediaRefs = emptyList()
        clips = emptyList(); pipClips = emptyList(); markers = emptyList()
        canvasBackground = CanvasBackground()
        selectedId = null; selectedPipId = null; selectedLayerId = null; audioTracks = emptyList()
        detectedSilences = emptyList(); detectedHighlights = emptyList(); detectedSceneCuts = emptyList(); lastBeatResult = null; aiResponse = null
        prefs.edit().putString("current", projectId).apply()
    }

    fun newProject() {
        viewModelScope.launch {
            saveNow()
            startEmpty("Project ${projects.size + 1}")
            saveNow()
        }
    }

    fun applyProjectTemplate(template: ProjectTemplate) {
        viewModelScope.launch {
            saveNow()
            startEmpty(template.title.substringBefore(' '))
            aspect = template.aspect
            fps = if (template.targetFps == 0 || template.targetFps in capabilities.supportedFps) template.targetFps else 0
            fill = template.fill
            canvasBackground = template.canvasBackground
            saveNow()
            toast("Started template: ${template.title}")
        }
    }

    fun exportProjectBackup(uri: Uri) {
        val backupText = ProjectBackupCodec.exportBackupJson(serializeProjectJson())
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(backupText.toByteArray()) }
                    true
                }.getOrDefault(false)
            }
            toast(if (ok) "Project backup exported (.vproj)" else "Failed to write backup")
        }
    }

    fun importProjectBackup(uri: Uri) {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val raw = runCatching {
                    ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull() ?: return@withContext null
                val innerJson = ProjectBackupCodec.importBackupJson(raw) ?: return@withContext null
                loadFromJson(innerJson)
            }
            if (loaded == null) {
                toast("Invalid project backup file")
                return@launch
            }
            saveNow()
            val newId = System.currentTimeMillis().toString()
            applyLoaded(newId, loaded)
            saveNow()
            toast("Imported project backup")
        }
    }

    fun relinkMedia(kind: String, itemId: Long, newUri: Uri) {
        viewModelScope.launch {
            when (kind) {
                "Clip" -> {
                    val origJson = pendingMissingClipsJson[itemId]
                    val loaded = withContext(Dispatchers.IO) { load(newUri) }
                    if (loaded == null) { toast("Could not read replacement file"); return@launch }
                    val (fresh, bmp) = loaded
                    val restored = if (origJson != null) {
                        val base = clipFromJson(origJson)
                        val clampedEnd = minOf(base.endMs, fresh.durationMs).coerceAtLeast(100L)
                        base.copy(
                            uri = newUri,
                            durationMs = fresh.durationMs,
                            width = fresh.width,
                            height = fresh.height,
                            isImage = fresh.isImage,
                            startMs = minOf(base.startMs, clampedEnd - 100L).coerceAtLeast(0L),
                            endMs = clampedEnd
                        )
                    } else fresh
                    clips = clips + restored
                    if (bmp != null) thumbs[restored.id] = bmp
                    selectedId = restored.id
                    pendingMissingClipsJson.remove(itemId)
                }
                "PiP" -> {
                    val origJson = pendingMissingPipsJson[itemId]
                    val loaded = withContext(Dispatchers.IO) { load(newUri) }
                    if (loaded == null) { toast("Could not read PiP replacement"); return@launch }
                    val (fresh, bmp) = loaded
                    val restored = if (origJson != null) {
                        val base = pipFromJson(origJson)
                        val clampedEnd = minOf(base.endMs, fresh.durationMs).coerceAtLeast(100L)
                        base.copy(
                            uri = newUri,
                            durationMs = fresh.durationMs,
                            width = fresh.width,
                            height = fresh.height,
                            isImage = fresh.isImage,
                            startMs = minOf(base.startMs, clampedEnd - 100L).coerceAtLeast(0L),
                            endMs = clampedEnd
                        )
                    } else PipClip(itemId, newUri, displayName(newUri), fresh.durationMs, fresh.width, fresh.height)
                    pipClips = pipClips + restored
                    if (bmp != null) pipThumbs[restored.id] = bmp
                    selectedPipId = restored.id
                    pendingMissingPipsJson.remove(itemId)
                }
                "Audio" -> {
                    val origJson = pendingMissingAudioJson[itemId]
                    if (origJson != null) {
                        val restored = audioFromJson(origJson).copy(uri = newUri)
                        audioTracks = audioTracks + restored
                        ensureWaveform(newUri)
                        pendingMissingAudioJson.remove(itemId)
                    }
                }
            }
            missingMediaRefs = missingMediaRefs.filterNot { it.kind == kind && it.itemId == itemId }
            toast("Media relinked")
        }
    }

    fun dismissMissingMedia(itemId: Long) {
        pendingMissingClipsJson.remove(itemId)
        pendingMissingPipsJson.remove(itemId)
        pendingMissingAudioJson.remove(itemId)
        missingMediaRefs = missingMediaRefs.filterNot { it.itemId == itemId }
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
                    writeTextAtomic(f, JSONObject(f.readText()).put("name", clean).toString())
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
                    writeTextAtomic(File(projectsDir, "$newId.json"), o.toString())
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
                File(projectsDir, "$id.json").delete()
                File(projectsDir, "$id.autosave.tmp").delete()
                File(projectsDir, "$id.jpg").delete()
                cleanupOrphanedGeneratedMedia()
            }
            refreshProjects()
            if (wasCurrent) {
                val next = projects.firstOrNull()?.id
                if (next == null || !loadInto(next)) { startEmpty("My project"); saveNow() }
            }
        }
    }

    /** Removes generated freeze-frame PNGs, reversed MP4s, and voiceover files unreferenced by any saved project. */
    internal fun cleanupOrphanedGeneratedMedia(): Int {
        val referenced = HashSet<String>()
        (projectsDir.listFiles { f -> f.extension == "json" } ?: emptyArray()).forEach { f ->
            runCatching {
                val raw = f.readText()
                // Collect any referenced file paths inside saved project JSONs
                val o = JSONObject(raw)
                val cArr = o.optJSONArray("clips")
                if (cArr != null) for (i in 0 until cArr.length()) {
                    val cj = cArr.getJSONObject(i)
                    cj.optString("uri", "").takeIf { it.isNotBlank() }?.let { referenced += it }
                    cj.optString("origUri", "").takeIf { it.isNotBlank() }?.let { referenced += it }
                }
                val pArr = o.optJSONArray("pips")
                if (pArr != null) for (i in 0 until pArr.length()) {
                    pArr.getJSONObject(i).optString("uri", "").takeIf { it.isNotBlank() }?.let { referenced += it }
                }
                val aArr = o.optJSONArray("audio")
                if (aArr != null) for (i in 0 until aArr.length()) {
                    aArr.getJSONObject(i).optString("uri", "").takeIf { it.isNotBlank() }?.let { referenced += it }
                }
            }
        }
        // Also keep anything currently open in memory
        clips.forEach { referenced += it.uri.toString(); it.originalUriBeforeReverse?.let { o -> referenced += o } }
        pipClips.forEach { referenced += it.uri.toString() }
        audioTracks.forEach { referenced += it.uri.toString() }

        var deleted = 0
        val candidateDirs = listOf(generatedMediaDir, reversedDir)
        for (dir in candidateDirs) {
            (dir.listFiles() ?: emptyArray()).forEach { file ->
                val uriStr = Uri.fromFile(file).toString()
                if (uriStr !in referenced && file.absolutePath !in referenced) {
                    if (runCatching { file.delete() }.getOrDefault(false)) deleted++
                }
            }
        }
        // Clean legacy freeze_*.png mistakenly written into projectsDir in earlier versions
        (projectsDir.listFiles { f -> f.name.startsWith("freeze_") && f.extension == "png" } ?: emptyArray()).forEach { file ->
            val uriStr = Uri.fromFile(file).toString()
            if (uriStr !in referenced && file.absolutePath !in referenced) {
                if (runCatching { file.delete() }.getOrDefault(false)) deleted++
            }
        }
        return deleted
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

    fun registerMediaLibraryEntry(
        uri: Uri,
        label: String,
        type: MediaItemType,
        durationMs: Long,
        w: Int,
        h: Int
    ) {
        val uStr = uri.toString()
        val existingFav = mediaLibrary.firstOrNull { it.uriString == uStr }?.isFavorite ?: false
        val entry = MediaLibraryEntry(
            uriString = uStr,
            label = label,
            type = type,
            durationMs = durationMs,
            width = w,
            height = h,
            addedAtMs = System.currentTimeMillis(),
            isFavorite = existingFav
        )
        mediaLibrary = (listOf(entry) + mediaLibrary.filterNot { it.uriString == uStr }).take(120)
        MediaLibraryStore.save(projectsDir, mediaLibrary)
    }

    fun toggleMediaFavorite(uriString: String) {
        mediaLibrary = mediaLibrary.map { if (it.uriString == uriString) it.copy(isFavorite = !it.isFavorite) else it }
        MediaLibraryStore.save(projectsDir, mediaLibrary)
    }

    fun removeMediaLibraryEntry(uriString: String) {
        mediaLibrary = mediaLibrary.filterNot { it.uriString == uriString }
        MediaLibraryStore.save(projectsDir, mediaLibrary)
    }

    fun addUris(uris: List<Uri>) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        viewModelScope.launch {
            for (u in uris) {
                val loaded = withContext(Dispatchers.IO) { load(u) }
                if (loaded == null) { toast("Could not read media file"); continue }
                val (clip, thumb) = loaded
                record(true)
                clips = clips + clip
                if (thumb != null) thumbs[clip.id] = thumb
                selectedId = clip.id
                registerMediaLibraryEntry(
                    uri = u,
                    label = displayName(u),
                    type = if (clip.isImage) MediaItemType.Image else MediaItemType.Video,
                    durationMs = if (clip.isImage) 0L else clip.durationMs,
                    w = clip.width,
                    h = clip.height
                )
            }
        }
    }

    fun addPipUris(uris: List<Uri>) {
        if (trackLockedPip) { toast("PiP tracks are locked"); return }
        if (clips.isEmpty()) { toast("Add a main video or photo first before adding PiP"); return }
        viewModelScope.launch {
            for (u in uris) {
                if (pipClips.size >= 6) { toast("Up to 6 PiP overlay tracks"); break }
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
                registerMediaLibraryEntry(
                    uri = u,
                    label = displayName(u),
                    type = if (base.isImage) MediaItemType.Image else MediaItemType.Video,
                    durationMs = if (base.isImage) 0L else base.durationMs,
                    w = base.width,
                    h = base.height
                )
            }
        }
    }

    private fun load(uri: Uri): Pair<Clip, Bitmap?>? {
        val type = ctx.contentResolver.getType(uri) ?: ""
        if (type.startsWith("image/") || uri.toString().endsWith(".png", ignoreCase = true) || uri.toString().endsWith(".jpg", ignoreCase = true)) {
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

    // ---------- magnetic timeline snapping, markers, batch & clip operations ----------
    fun snapTimelineMs(candidateMs: Long, thresholdMs: Long = 250L): Long {
        if (!magneticSnap || clips.isEmpty()) return candidateMs.coerceAtLeast(0L)
        val anchors = mutableListOf(0L)
        var acc = 0L
        clips.forEach { acc += it.outputMs; anchors += acc }
        pipClips.forEach { anchors += it.offsetMs; anchors += it.timelineEndMs }
        audioTracks.forEach { anchors += it.offsetMs }
        markers.forEach { anchors += it.timeMs }
        val closest = anchors.minByOrNull { abs(it - candidateMs) } ?: return candidateMs.coerceAtLeast(0L)
        return if (abs(closest - candidateMs) <= thresholdMs) closest else candidateMs.coerceAtLeast(0L)
    }

    fun currentProjectCursorMs(): Long {
        if (previewAll) return projectPositionMs()
        val sel = selected ?: return 0L
        val before = clips.takeWhile { it.id != sel.id }.sumOf { it.outputMs }
        val local = if (sel.isImage) photoLocalMs.coerceIn(0L, sel.outputMs)
        else (player.currentPosition / sel.speed).toLong()
        return (before + local).coerceIn(0L, totalMs)
    }

    fun stepFrame(delta: Int) {
        val c = selected ?: return
        val frameMs = (1000L / (if (fps > 0) fps else 30).coerceAtLeast(15)).coerceAtLeast(16L)
        val maxMs = if (c.isImage) c.outputMs else c.trimmedMs
        val curMs = if (c.isImage) photoLocalMs else player.currentPosition
        val target = (curMs + delta * frameMs).coerceIn(0L, maxMs)
        scrubTo(c, target)
    }

    fun addMarkerAtPlayhead(label: String = "Marker") {
        if (clips.isEmpty()) return
        val tMs = currentProjectCursorMs()
        record(true)
        val m = TimelineMarker(
            id = nextId++,
            timeMs = tMs,
            label = label.ifBlank { "Marker ${markers.size + 1}" }
        )
        markers = (markers + m).sortedBy { it.timeMs }
        toast("Added marker at ${fmt(tMs)}")
    }

    fun removeMarker(id: Long) {
        record(true)
        markers = markers.filterNot { it.id == id }
    }

    fun jumpToMarker(m: TimelineMarker) {
        if (previewAll) { seekProject(m.timeMs); return }
        var acc = 0L
        for (c in clips) {
            if (m.timeMs <= acc + c.outputMs || c == clips.last()) {
                val local = ((m.timeMs - acc).coerceAtLeast(0L) * c.speed).toLong().coerceIn(0L, c.trimmedMs)
                scrubTo(c, local)
                return
            }
            acc += c.outputMs
        }
    }

    fun toggleMultiSelectClip(id: Long) {
        multiSelectedIds = if (id in multiSelectedIds) multiSelectedIds - id else multiSelectedIds + id
    }

    fun clearMultiSelection() {
        multiSelectedIds = emptySet()
    }

    fun batchApplyFilter(filter: Filter) {
        if (multiSelectedIds.isEmpty()) return
        if (trackLockedMain) { toast("Main track is locked"); return }
        record(true)
        clips = clips.map { if (it.id in multiSelectedIds) it.copy(filter = filter) else it }
        selected?.let { applyClipSettings(it) }
        toast("Applied ${filter.label} to ${multiSelectedIds.size} clip(s)")
    }

    fun batchMuteSelected(muted: Boolean) {
        if (multiSelectedIds.isEmpty()) return
        if (trackLockedMain) { toast("Main track is locked"); return }
        record(true)
        clips = clips.map { if (it.id in multiSelectedIds && !it.isImage) it.copy(muted = muted) else it }
        selected?.let { applyClipSettings(it) }
    }

    fun batchDeleteSelected() {
        if (multiSelectedIds.isEmpty()) return
        if (trackLockedMain) { toast("Main track is locked"); return }
        record(true)
        val removedIds = multiSelectedIds.toSet()
        clips = clips.filterNot { it.id in removedIds }
        removedIds.forEach { delId ->
            thumbs.remove(delId)
            clipFilmstrips.remove(delId)
            thumbnailCache.remove("thumb_$delId")
        }
        multiSelectedIds = emptySet()
        fixSelection()
    }

    fun copySelectedAttributes() {
        val c = selected ?: return
        copiedAttributes = c.extractAttributes()
        toast("Copied color & FX attributes")
    }

    fun pasteAttributesToSelected() {
        val attrs = copiedAttributes ?: return
        val targets = if (multiSelectedIds.isNotEmpty()) multiSelectedIds else setOfNotNull(selectedId)
        if (targets.isEmpty() || trackLockedMain) return
        record(true)
        clips = clips.map { if (it.id in targets) it.applyAttributes(attrs) else it }
        selected?.let { applyClipSettings(it) }
        toast("Pasted attributes to ${targets.size} clip(s)")
    }

    fun saveCustomPreset(name: String) {
        val c = selected ?: return
        val clean = name.trim().ifBlank { "Look ${customPresets.size + 1}" }
        val preset = CustomGradePreset(
            id = System.currentTimeMillis(),
            name = clean,
            attributes = c.extractAttributes()
        )
        customPresets = (listOf(preset) + customPresets).take(40)
        viewModelScope.launch(Dispatchers.IO) { CustomPresetStore.save(projectsDir, customPresets) }
        toast("Saved preset \"$clean\"")
    }

    fun applyCustomPreset(preset: CustomGradePreset) {
        val targets = if (multiSelectedIds.isNotEmpty()) multiSelectedIds else setOfNotNull(selectedId)
        if (targets.isEmpty() || trackLockedMain) return
        record(true)
        clips = clips.map { if (it.id in targets) it.applyAttributes(preset.attributes) else it }
        selected?.let { applyClipSettings(it) }
        toast("Applied preset \"${preset.name}\"")
    }

    fun deleteCustomPreset(id: Long) {
        customPresets = customPresets.filterNot { it.id == id }
        viewModelScope.launch(Dispatchers.IO) { CustomPresetStore.save(projectsDir, customPresets) }
    }

    fun ensureClipFilmstrip(clip: Clip) {
        if (clip.isImage || clipFilmstrips.containsKey(clip.id) || !filmstripLoading.add(clip.id)) return
        viewModelScope.launch {
            val frames = withContext(Dispatchers.IO) {
                thumbnailCache.loadOrExtractFilmstrip(clip, count = 5, thumbPx = 144)
            }
            if (frames.isNotEmpty() && clips.any { it.id == clip.id }) {
                clipFilmstrips[clip.id] = frames
            }
            filmstripLoading.remove(clip.id)
        }
    }

    fun slipSelectedClip(deltaMs: Long) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        if (c.isImage) { toast("Photos don't have source range to slip"); return }
        val window = c.trimmedMs
        val maxStart = (c.durationMs - window).coerceAtLeast(0L)
        val newStart = (c.startMs + deltaMs).coerceIn(0L, maxStart)
        val newEnd = (newStart + window).coerceAtMost(c.durationMs)
        if (newStart == c.startMs) return
        record()
        clips = clips.map { if (it.id == c.id) it.copy(startMs = newStart, endMs = newEnd) else it }
        clipFilmstrips.remove(c.id)
    }

    fun reverseSelectedClip() {
        if (trackLockedMain) { toast("Main track is locked"); return }
        if (reversingClip) return
        val c = selected ?: return
        if (c.isImage) { toast("Photos cannot be reversed"); return }
        if (c.reversed && !c.originalUriBeforeReverse.isNullOrBlank()) {
            val origUri = Uri.parse(c.originalUriBeforeReverse)
            if (canOpen(origUri)) {
                record(true)
                clips = clips.map {
                    if (it.id == c.id) it.copy(uri = origUri, reversed = false, originalUriBeforeReverse = null) else it
                }
                clipFilmstrips.remove(c.id)
                selected?.let { applyPreview(it) }
                toast("Restored original forward clip")
                return
            }
        }
        viewModelScope.launch {
            reversingClip = true
            reverseProgress = 0f
            val outFile = File(reversedDir, "rev_${c.id}_${System.currentTimeMillis()}.mp4")
            val ok = withContext(Dispatchers.IO) {
                ReverseVideoProcessor.renderReversedClip(
                    ctx = ctx,
                    sourceUri = c.uri,
                    startMs = c.startMs,
                    endMs = c.endMs,
                    outFile = outFile,
                    onProgress = { p -> reverseProgress = p }
                )
            }
            reversingClip = false
            reverseProgress = 0f
            if (!ok) {
                toast("Could not reverse clip on this device")
                return@launch
            }
            val revUri = Uri.fromFile(outFile)
            val revDur = (c.endMs - c.startMs).coerceIn(250L, ReverseVideoProcessor.MAX_REVERSE_DURATION_MS)
            val revThumb = withContext(Dispatchers.IO) {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, revUri)
                    r.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 240)
                } catch (_: Exception) { null } finally { runCatching { r.release() } }
            }
            record(true)
            clips = clips.map {
                if (it.id == c.id) it.copy(
                    uri = revUri,
                    durationMs = revDur,
                    startMs = 0L,
                    endMs = revDur,
                    reversed = true,
                    originalUriBeforeReverse = c.originalUriBeforeReverse ?: c.uri.toString()
                ) else it
            }
            if (revThumb != null) thumbs[c.id] = revThumb
            clipFilmstrips.remove(c.id)
            selected?.let { applyPreview(it) }
            toast("Clip reversed")
        }
    }

    fun update(id: Long, f: (Clip) -> Clip) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        record()
        clips = clips.map { if (it.id == id) f(it) else it }
    }

    fun split() {
        if (trackLockedMain) { toast("Main track is locked"); return }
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

    fun freezeFrameAtPlayhead() {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        if (c.isImage) { toast("Selected clip is already a photo"); return }
        val localMs = player.currentPosition.coerceIn(0L, c.trimmedMs)
        val absTimeMs = c.startMs + localMs
        viewModelScope.launch {
            val stillFile = File(generatedMediaDir, "freeze_${System.currentTimeMillis()}.png")
            val ok = withContext(Dispatchers.IO) { extractFreezeFramePng(ctx, c.uri, absTimeMs, stillFile) }
            if (!ok) { toast("Could not capture frame at playhead"); return@launch }
            val stillUri = Uri.fromFile(stillFile)
            val bmp = withContext(Dispatchers.IO) { decodeBitmap(stillUri, 320) }
            val freezeClip = Clip(
                id = nextId++,
                uri = stillUri,
                durationMs = 60_000L,
                width = c.width,
                height = c.height,
                startMs = 0L,
                endMs = 2_500L,
                isImage = true
            )
            record(true)
            val idx = clips.indexOfFirst { it.id == c.id }
            val mutable = clips.toMutableList()
            if (localMs > 300L && localMs < c.trimmedMs - 300L) {
                val at = c.startMs + localMs
                val first = c.copy(endMs = at)
                val second = c.copy(id = nextId++, startMs = at)
                thumbs[c.id]?.let { thumbs[second.id] = it }
                mutable[idx] = first
                mutable.add(idx + 1, freezeClip)
                mutable.add(idx + 2, second)
            } else {
                mutable.add(idx + 1, freezeClip)
            }
            if (bmp != null) thumbs[freezeClip.id] = bmp
            clips = mutable
            selectedId = freezeClip.id
            toast("Inserted 2.5s freeze frame")
        }
    }

    fun replaceSelectedClipMedia(uri: Uri) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { load(uri) }
            if (loaded == null) { toast("Could not load replacement media"); return@launch }
            val (fresh, bmp) = loaded
            record(true)
            val newEnd = minOf(c.trimmedMs, fresh.durationMs).coerceAtLeast(250L)
            val replaced = c.copy(
                uri = uri,
                durationMs = fresh.durationMs,
                width = fresh.width,
                height = fresh.height,
                isImage = fresh.isImage,
                startMs = 0L,
                endMs = newEnd
            )
            if (bmp != null) thumbs[c.id] = bmp
            clips = clips.map { if (it.id == c.id) replaced else it }
            applyClipSettings(replaced)
            toast("Clip media replaced")
        }
    }

    fun trimToPlayhead(left: Boolean) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        if (c.isImage) { toast("Drag clip handles to change photo duration"); return }
        val pos = player.currentPosition
        if (pos < 200 || pos > c.trimmedMs - 200) { toast("Move playhead inside the clip first"); return }
        update(c.id) { if (left) it.copy(startMs = it.startMs + pos) else it.copy(endMs = it.startMs + pos) }
    }

    fun duplicate() {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        record(true)
        // Regenerate unique IDs for all copied text/caption layers to avoid duplicate Compose keys & edits
        val clonedLayers = c.layers.map { it.copy(id = nextId++) }
        val copy = c.copy(id = nextId++, groupId = null, layers = clonedLayers)
        thumbs[c.id]?.let { thumbs[copy.id] = it }
        val i = clips.indexOfFirst { it.id == c.id }
        clips = clips.toMutableList().apply { add(i + 1, copy) }
        selectedId = copy.id
    }

    fun toggleGroupWithNext() {
        if (trackLockedMain) { toast("Main track is locked"); return }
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

    fun rippleDeleteSelected(forceRipple: Boolean = rippleEditEnabled) {
        if (trackLockedMain) { toast("Main track is locked"); return }
        val c = selected ?: return
        val gid = c.groupId
        val deletedIds = if (gid != null) clips.filter { it.groupId == gid }.map { it.id }.toSet() else setOf(c.id)
        val clipStartMs = clips.takeWhile { it.id !in deletedIds }.sumOf { it.outputMs }
        val removedMs = clips.filter { it.id in deletedIds }.sumOf { it.outputMs }
        record(true)
        val i = clips.indexOfFirst { it.id in deletedIds }.coerceAtLeast(0)
        clips = clips.filterNot { it.id in deletedIds }
        deletedIds.forEach { delId ->
            thumbs.remove(delId)
            clipFilmstrips.remove(delId)
            thumbnailCache.remove("thumb_$delId")
        }
        if (forceRipple) {
            pipClips = pipClips.map { p ->
                if (p.offsetMs > clipStartMs) p.copy(offsetMs = (p.offsetMs - removedMs).coerceAtLeast(0L)) else p
            }
            audioTracks = audioTracks.map { a ->
                if (a.offsetMs > clipStartMs) a.copy(offsetMs = (a.offsetMs - removedMs).coerceAtLeast(0L)) else a
            }
            markers = markers.map { m ->
                if (m.timeMs > clipStartMs) m.copy(timeMs = (m.timeMs - removedMs).coerceAtLeast(0L)) else m
            }
        }
        selectedId = clips.getOrNull(minOf(i, clips.size - 1))?.id
        selectedLayerId = null
        if (clips.isEmpty()) { previewKey = null; previewImageId = -1L; previewBitmap = null; player.clearMediaItems() }
    }

    fun delete() = rippleDeleteSelected(forceRipple = rippleEditEnabled)

    fun move(dir: Int) {
        if (trackLockedMain) { toast("Main track is locked"); return }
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
        if (trackLockedPip) { toast("PiP tracks are locked"); return }
        record()
        pipClips = pipClips.map { if (it.id == id) f(it) else it }
    }

    fun deletePip(id: Long) {
        if (trackLockedPip) { toast("PiP tracks are locked"); return }
        record(true)
        pipClips = pipClips.filter { it.id != id }
        pipThumbs.remove(id)
        thumbnailCache.remove("pip_$id")
        if (selectedPipId == id) selectedPipId = pipClips.firstOrNull()?.id
    }

    fun duplicatePip(id: Long) {
        val p = pipClips.firstOrNull { it.id == id } ?: return
        if (pipClips.size >= 6) { toast("Up to 6 PiP tracks"); return }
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
        upsertPipKeyframe(id, frac)
    }

    fun upsertPipKeyframe(id: Long, frac: Float): Int {
        val p = pipClips.firstOrNull { it.id == id } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.upsertAt(p.keyframes, frac)
        updatePip(id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun updatePipKeyframe(id: Long, index: Int, f: (Keyframe) -> Keyframe) {
        updatePipKeyframeTracked(id, index, f)
    }

    fun updatePipKeyframeTracked(id: Long, index: Int, f: (Keyframe) -> Keyframe): Int {
        val p = pipClips.firstOrNull { it.id == id } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.updateAt(p.keyframes, index, f)
        updatePip(id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun duplicatePipKeyframe(id: Long, index: Int): Int {
        val p = pipClips.firstOrNull { it.id == id } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.duplicateAt(p.keyframes, index)
        updatePip(id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun deletePipKeyframe(id: Long, index: Int) {
        deletePipKeyframeTracked(id, index)
    }

    fun deletePipKeyframeTracked(id: Long, index: Int): Int {
        val p = pipClips.firstOrNull { it.id == id } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.deleteAt(p.keyframes, index)
        record(true)
        pipClips = pipClips.map { pc -> if (pc.id == id) pc.copy(keyframes = nextList) else pc }
        return nextIdx
    }

    fun reversePipKeyframes(id: Long) {
        val p = pipClips.firstOrNull { it.id == id } ?: return
        if (p.keyframes.size < 2) return
        updatePip(id) { it.copy(keyframes = KeyframeGraphEngine.reverseList(it.keyframes)) }
        toast("Reversed PiP keyframes")
    }

    fun clearPipKeyframes(id: Long) {
        updatePip(id) { it.copy(keyframes = emptyList()) }
    }

    fun copyPipKeyframes(id: Long) {
        val p = pipClips.firstOrNull { it.id == id } ?: return
        copiedKeyframes = p.keyframes
        toast("Copied ${p.keyframes.size} keyframe(s)")
    }

    fun pastePipKeyframes(id: Long) {
        if (copiedKeyframes.isEmpty()) return
        updatePip(id) { it.copy(keyframes = copiedKeyframes.sortedBy { k -> k.t }) }
        toast("Pasted ${copiedKeyframes.size} keyframe(s)")
    }

    fun splitPipAtPlayhead() {
        val p = selectedPip ?: return
        val cursorMs = currentProjectCursorMs()
        if (cursorMs <= p.offsetMs + 250L || cursorMs >= p.timelineEndMs - 250L) {
            toast("Move playhead inside the selected PiP track to split")
            return
        }
        if (pipClips.size >= 6) {
            toast("Up to 6 PiP tracks supported")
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
        if (audioTracks.size >= 8) { toast("Up to 8 Audio Studio tracks"); return }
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
        if (audioTracks.size >= 8) { toast("Up to 8 Audio Studio tracks"); return }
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

    fun activeVideoPip(timelineMs: Long): PipClip? =
        PlaybackSyncEngine.selectActiveVideoPips(pipClips, timelineMs, selectedPipId, maxSlots = 1).firstOrNull()

    fun applyPipPreview(pip: PipClip?) {
        val timelineMs = currentProjectCursorMs()
        if (pip == null && pipClips.none { it.visible && !it.isImage }) {
            multiPipController.clearAll()
            return
        }
        multiPipController.syncAll(
            pipClips = pipClips,
            timelineMs = timelineMs,
            selectedPipId = pip?.id ?: selectedPipId,
            mainIsPlaying = isPlaybackActive
        )
    }

    /**
     * Synchronizes up to 3 overlapping video PiP layers (frames, GPU chroma key, and audio)
     * simultaneously with the project timeline clock [timelineMs] during playback and scrubbing.
     */
    fun syncPipPlayback(timelineMs: Long, mainIsPlaying: Boolean) {
        multiPipController.syncAll(
            pipClips = pipClips,
            timelineMs = timelineMs,
            selectedPipId = selectedPipId,
            mainIsPlaying = mainIsPlaying
        )
    }

    /**
     * Synchronizes up to 4 overlapping unmuted Audio Studio tracks simultaneously with real-time
     * fade-in/out, volume automation curve, voice ducking, solo/mute, speed, and pitch.
     */
    fun syncAudioPreview(timelineMs: Long, mainIsPlaying: Boolean) {
        val waveDurations = waves.mapValues { it.value.size * 100L }
        multiAudioEngine.syncAll(
            clips = clips,
            tracks = audioTracks,
            timelineMs = timelineMs,
            projectTotalMs = totalMs.coerceAtLeast(1L),
            waveDurationsMs = waveDurations,
            mainIsPlaying = mainIsPlaying
        )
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
        val dur = (if (c.isImage) c.outputMs else c.trimmedMs).coerceAtLeast(1000L)
        val curLocal = if (c.isImage) photoLocalMs else player.currentPosition
        val startFrac = (curLocal.toFloat() / dur).coerceIn(0f, 0.85f)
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
        if (trackLockedAudio) { toast("Audio tracks are locked"); return }
        if (audioTracks.size >= 8) { toast("Up to 8 audio tracks"); return }
        record(true)
        val first = audioTracks.isEmpty() && offsetMs == 0L && !isVoiceover
        val dur = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(ctx, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            } finally { runCatching { r.release() } }
        }.getOrDefault(0L)
        val trackLabel = name ?: displayName(uri)
        audioTracks = audioTracks + AudioTrack(
            id = nextId++,
            uri = uri,
            name = trackLabel,
            loop = first,
            offsetMs = snapTimelineMs(offsetMs),
            durationMs = dur,
            isVoiceover = isVoiceover,
            voiceEnhance = isVoiceover
        )
        ensureWaveform(uri)
        registerMediaLibraryEntry(uri, trackLabel, MediaItemType.Audio, dur, 0, 0)
    }

    fun updateAudio(id: Long, f: (AudioTrack) -> AudioTrack) {
        if (trackLockedAudio) { toast("Audio tracks are locked"); return }
        record()
        audioTracks = audioTracks.map { if (it.id == id) f(it) else it }
    }

    fun removeAudio(id: Long) {
        if (trackLockedAudio) { toast("Audio tracks are locked"); return }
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

    fun addBuiltInSfx(sfx: BuiltInSfx) {
        if (trackLockedAudio) { toast("Audio tracks are locked"); return }
        if (audioTracks.size >= 8) { toast("Up to 8 audio tracks"); return }
        val insertAt = currentProjectCursorMs()
        viewModelScope.launch {
            val wav = withContext(Dispatchers.IO) { BuiltInSfxGenerator.ensureSfxFile(ctx, sfx) }
            addAudio(Uri.fromFile(wav), name = "SFX: ${sfx.label}", offsetMs = insertAt, isVoiceover = false)
            toast("Added ${sfx.label} at ${fmt(insertAt)}")
        }
    }

    fun runBeatDetection() {
        val targetAudio = audioTracks.firstOrNull { !it.muted }
        val targetClip = selected?.takeIf { !it.isImage }
        val uri = targetAudio?.uri ?: targetClip?.uri
        val baseOffsetMs = targetAudio?.offsetMs ?: if (targetClip != null) clips.takeWhile { it.id != targetClip.id }.sumOf { it.outputMs } else 0L
        if (uri == null) { toast("Add an audio track or video clip first"); return }
        viewModelScope.launch {
            aiBusy = true
            val peaks = waves[uri.toString()] ?: withContext(Dispatchers.IO) { Waveform.compute(ctx, uri) }
            if (peaks != null && peaks.isNotEmpty()) {
                waves[uri.toString()] = peaks
                val result = MediaAnalyzer.detectBeatsFromPeaks(peaks)
                lastBeatResult = result
                if (result.beatsMs.isNotEmpty()) {
                    record(true)
                    val nonBeat = markers.filterNot { it.isBeat }
                    val newBeatMarkers = result.beatsMs.take(80).mapIndexed { idx, bMs ->
                        TimelineMarker(
                            id = nextId++,
                            timeMs = (baseOffsetMs + bMs).coerceAtMost(totalMs.coerceAtLeast(1000L)),
                            label = "B${idx + 1}",
                            color = 0xFF00E5FF.toInt(),
                            isBeat = true
                        )
                    }
                    markers = (nonBeat + newBeatMarkers).sortedBy { it.timeMs }
                    toast("Detected ${newBeatMarkers.size} beats (~${result.bpm} BPM)")
                } else {
                    toast("No strong rhythmic beats detected")
                }
            } else {
                toast("Could not decode audio peaks for beat detection")
            }
            aiBusy = false
        }
    }

    fun clearBeatMarkers() {
        if (markers.none { it.isBeat }) return
        record(true)
        markers = markers.filterNot { it.isBeat }
        lastBeatResult = null
        toast("Cleared beat markers")
    }

    fun ensureWaveform(uri: Uri) {
        val key = uri.toString()
        if (waves.containsKey(key) || !waveLoading.add(key)) return
        viewModelScope.launch {
            val w = withContext(Dispatchers.IO) {
                thumbnailCache.withDecodePermit { Waveform.computeCached(ctx, uri) }
            } ?: FloatArray(0)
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
            if (clips.isNotEmpty()) playAll()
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
        stopPhotoTicker()
        player.pause()
        multiPipController.pauseAll()
        multiAudioEngine.pauseAll()
        syncPlaybackClock()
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

    fun applySmartReframe(targetAspect: Aspect = Aspect.R9x16) {
        val c = selected ?: return
        val ratio = targetAspect.ratio ?: (9f / 16f)
        viewModelScope.launch {
            aiBusy = true
            val (cropL, cropR) = withContext(Dispatchers.IO) {
                MediaAnalyzer.computeSmartReframe(ctx, c.uri, c.startMs + c.trimmedMs / 2, c.width, c.height, ratio)
            }
            record(true)
            aspect = targetAspect
            fill = true
            clips = clips.map { if (it.id == c.id) it.copy(cropL = cropL, cropR = cropR) else it }
            aiBusy = false
            toast("Smart reframe applied (${targetAspect.label})")
        }
    }

    fun applySmartVerticalReframe() = applySmartReframe(Aspect.R9x16)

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
        upsertClipKeyframe(frac)
    }

    fun upsertClipKeyframe(frac: Float): Int {
        val c = selected ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.upsertAt(c.keyframes, frac)
        update(c.id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun updateKeyframe(index: Int, f: (Keyframe) -> Keyframe) {
        updateClipKeyframeTracked(index, f)
    }

    fun updateClipKeyframeTracked(index: Int, f: (Keyframe) -> Keyframe): Int {
        val c = selected ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.updateAt(c.keyframes, index, f)
        update(c.id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun deleteKeyframe(index: Int) {
        deleteClipKeyframeTracked(index)
    }

    fun deleteClipKeyframeTracked(index: Int): Int {
        val c = selected ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.deleteAt(c.keyframes, index)
        record(true)
        clips = clips.map { cl -> if (cl.id == c.id) cl.copy(keyframes = nextList) else cl }
        return nextIdx
    }

    fun clearKeyframes() {
        val c = selected ?: return
        update(c.id) { it.copy(keyframes = emptyList()) }
    }

    fun duplicateKeyframe(index: Int) {
        duplicateClipKeyframeTracked(index)
    }

    fun duplicateClipKeyframeTracked(index: Int): Int {
        val c = selected ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.duplicateAt(c.keyframes, index)
        update(c.id) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun reverseKeyframes() {
        val c = selected ?: return
        if (c.keyframes.size < 2) return
        update(c.id) { cl ->
            cl.copy(keyframes = KeyframeGraphEngine.reverseList(cl.keyframes))
        }
        toast("Reversed keyframes")
    }

    fun copyClipKeyframes() {
        val c = selected ?: return
        copiedKeyframes = c.keyframes
        toast("Copied ${c.keyframes.size} keyframe(s)")
    }

    fun pasteClipKeyframes() {
        val c = selected ?: return
        if (copiedKeyframes.isEmpty()) return
        update(c.id) { it.copy(keyframes = copiedKeyframes.sortedBy { k -> k.t }) }
        toast("Pasted ${copiedKeyframes.size} keyframe(s)")
    }

    fun applyKfPreset(kind: Int) {
        val c = selected ?: return
        val kfs = when (kind) {
            0 -> listOf(Keyframe(0f, scale = 0.3f, opacity = 0f, ease = Ease.EaseOut), Keyframe(0.18f, scale = 1.12f, ease = Ease.Smooth), Keyframe(0.3f))
            1 -> listOf(Keyframe(0f, x = -1.3f, ease = Ease.EaseOut), Keyframe(0.2f))
            2 -> listOf(Keyframe(0f, scale = 0.2f, rotation = -90f, opacity = 0f, ease = Ease.EaseOut), Keyframe(0.25f))
            else -> listOf(Keyframe(0f, ease = Ease.Linear), Keyframe(1f, scale = 1.3f))
        }
        update(c.id) { it.copy(keyframes = kfs) }
    }

    /** Seeks playhead precisely to normalized fraction [frac] of a clip (works for both video and photo clips). */
    fun seekToClipFrac(clip: Clip, frac: Float) {
        val dur = if (clip.isImage) clip.outputMs else clip.trimmedMs
        val targetMs = KeyframeGraphEngine.fracToTimestampMs(frac, dur)
        scrubTo(clip, targetMs)
    }

    /** Seeks project playhead precisely to normalized fraction [frac] of a PiP track's active window. */
    fun seekToPipFrac(pip: PipClip, frac: Float) {
        val timelineMs = pip.offsetMs + KeyframeGraphEngine.fracToTimestampMs(frac, pip.outputMs)
        val resolved = PlaybackSyncEngine.resolveTimelineCursor(clips, timelineMs)
        if (resolved != null) {
            val targetClip = resolved.clip
            val localMs = if (targetClip.isImage) {
                resolved.localOutputMs
            } else {
                (resolved.localOutputMs * targetClip.speed).toLong().coerceIn(0L, targetClip.trimmedMs)
            }
            scrubTo(targetClip, localMs)
        } else {
            playbackClock.update(playbackClock.positionMs, timelineMs, playing = false)
            syncPipPlayback(timelineMs, mainIsPlaying = false)
            syncAudioPreview(timelineMs, mainIsPlaying = false)
        }
    }

    /** Seeks playhead precisely to normalized fraction [frac] within a caption layer's active window. */
    fun seekToCaptionFrac(clip: Clip, layer: TextLayer, frac: Float) {
        val start = layer.startFrac.coerceIn(0f, 1f)
        val end = layer.endFrac.coerceIn(start + 0.001f, 1f)
        val clipFrac = (start + (end - start) * frac.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        seekToClipFrac(clip, clipFrac)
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

    fun addTitlePreset(preset: TitlePreset) {
        val c = selected ?: return
        val layer = buildTitlePresetLayer(nextId++, preset)
        update(c.id) { it.copy(layers = it.layers + layer) }
        selectedLayerId = layer.id
        toast("Added ${preset.label} title")
    }

    fun importCustomFont(uri: Uri) {
        val layerId = selectedLayerId ?: selected?.layers?.lastOrNull()?.id ?: run {
            toast("Select a text layer first")
            return
        }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = displayName(uri)
                    val ext = name.substringAfterLast('.', "ttf").lowercase().take(4)
                    val dest = File(fontsDir, "font_${System.currentTimeMillis()}.$ext")
                    ctx.contentResolver.openInputStream(uri)?.use { inp ->
                        dest.outputStream().use { out -> inp.copyTo(out) }
                    } ?: return@runCatching null
                    // Validate font file loads cleanly
                    Typeface.createFromFile(dest)
                    dest.absolutePath to name.substringBeforeLast('.').take(18)
                }.getOrNull()
            }
            if (result == null) {
                toast("Invalid TTF/OTF font file")
            } else {
                updateLayer(layerId) { it.copy(customFontPath = result.first, customFontName = result.second) }
                toast("Loaded font: ${result.second}")
            }
        }
    }

    fun addTextKeyframe(layerId: Long, frac: Float) {
        upsertTextKeyframe(layerId, frac)
    }

    fun upsertTextKeyframe(layerId: Long, frac: Float): Int {
        val c = selected ?: return 0
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.upsertAt(layer.keyframes, frac)
        updateLayer(layerId) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun updateTextKeyframe(layerId: Long, index: Int, f: (Keyframe) -> Keyframe) {
        updateTextKeyframeTracked(layerId, index, f)
    }

    fun updateTextKeyframeTracked(layerId: Long, index: Int, f: (Keyframe) -> Keyframe): Int {
        val c = selected ?: return 0
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.updateAt(layer.keyframes, index, f)
        updateLayer(layerId) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun duplicateTextKeyframe(layerId: Long, index: Int): Int {
        val c = selected ?: return 0
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.duplicateAt(layer.keyframes, index)
        updateLayer(layerId) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun deleteTextKeyframe(layerId: Long, index: Int) {
        deleteTextKeyframeTracked(layerId, index)
    }

    fun deleteTextKeyframeTracked(layerId: Long, index: Int): Int {
        val c = selected ?: return 0
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return 0
        val (nextList, nextIdx) = KeyframeGraphEngine.deleteAt(layer.keyframes, index)
        updateLayer(layerId) { it.copy(keyframes = nextList) }
        return nextIdx
    }

    fun reverseTextKeyframes(layerId: Long) {
        val c = selected ?: return
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return
        if (layer.keyframes.size < 2) return
        updateLayer(layerId) { it.copy(keyframes = KeyframeGraphEngine.reverseList(it.keyframes)) }
        toast("Reversed text keyframes")
    }

    fun clearTextKeyframes(layerId: Long) {
        updateLayer(layerId) { it.copy(keyframes = emptyList()) }
    }

    fun copyTextKeyframes(layerId: Long) {
        val c = selected ?: return
        val layer = c.layers.firstOrNull { it.id == layerId } ?: return
        copiedKeyframes = layer.keyframes
        toast("Copied ${layer.keyframes.size} keyframe(s)")
    }

    fun pasteTextKeyframes(layerId: Long) {
        if (copiedKeyframes.isEmpty()) return
        updateLayer(layerId) { it.copy(keyframes = copiedKeyframes.sortedBy { k -> k.t }) }
        toast("Pasted ${copiedKeyframes.size} keyframe(s)")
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

    private fun stopPhotoTicker() {
        photoTickerJob?.cancel()
        photoTickerJob = null
        isPhotoPlaying = false
    }

    private fun loadPhotoPreviewImmediate(c: Clip) {
        if (previewImageId == c.id && previewBitmap != null) return
        previewImageId = c.id
        // Immediately show cached thumbnail so mixed-media transitions never flash black while full-res decodes
        thumbs[c.id]?.let { previewBitmap = it }
        viewModelScope.launch {
            val decoded = withContext(Dispatchers.IO) { decodeBitmap(c.uri, 1600) }
            if (previewImageId == c.id && decoded != null) {
                previewBitmap = decoded
            }
        }
    }

    private fun applyClipSettings(
        c: Clip,
        kfFrac: Float = -1f,
        liveAnimate: Boolean = isPlaybackActive,
        liveStartFrac: Float = 0f
    ) {
        player.setPlaybackParameters(PlaybackParameters(c.speed))
        player.volume = if (c.muted) 0f else c.volume.coerceAtMost(1f)
        player.setVideoEffects(
            buildVideoEffects(
                ctx = ctx,
                c = c,
                presentation = null,
                forExport = false,
                fps = 0,
                kfFrac = kfFrac,
                bypassGrading = bypassGrading,
                canvasBackground = canvasBackground,
                fillFrame = fill,
                liveAnimatePreview = liveAnimate,
                liveStartFrac = liveStartFrac
            )
        )
    }

    fun applyPreview(c: Clip, kfFrac: Float = -1f, liveAnimate: Boolean = isPlaybackActive) {
        if (previewAll) return
        if (c.isImage) {
            pendingSeek = -1L
            player.pause()
            if (previewKey != null) { player.clearMediaItems(); previewKey = null }
            photoLocalMs = photoLocalMs.coerceIn(0L, c.outputMs.coerceAtLeast(1L))
            loadPhotoPreviewImmediate(c)
            return
        }
        stopPhotoTicker()
        previewBitmap = null; previewImageId = -1L
        val key = Triple(c.id, c.startMs, c.endMs)
        if (key != previewKey) {
            previewKey = key
            player.setMediaItem(clipItem(c))
            player.prepare()
        }
        val startFrac = if (liveAnimate && kfFrac < 0f) {
            val basePos = if (pendingSeek >= 0L) pendingSeek else player.currentPosition.coerceAtLeast(0L)
            (basePos.toFloat() / c.trimmedMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        } else 0f
        applyClipSettings(c, kfFrac, liveAnimate, liveStartFrac = startFrac)
        if (pendingSeek >= 0) { player.seekTo(pendingSeek); pendingSeek = -1L }
    }

    fun scrubTo(c: Clip, localMs: Long) {
        stopPhotoTicker()
        player.pause()
        multiPipController.pauseAll()
        multiAudioEngine.pauseAll()
        if (previewAll) {
            previewAll = false; player.clearMediaItems(); previewKey = null
            if (c.id == selectedId) { selected?.let { applyPreview(it, liveAnimate = false) } }
        }
        val clampedLocal = if (c.isImage) {
            localMs.coerceIn(0L, c.outputMs.coerceAtLeast(1L))
        } else {
            localMs.coerceIn(0L, c.trimmedMs.coerceAtLeast(1L))
        }
        if (c.id != selectedId) {
            selectedId = c.id
            if (c.isImage) {
                photoLocalMs = clampedLocal
                loadPhotoPreviewImmediate(c)
            } else {
                pendingSeek = clampedLocal
            }
        } else if (c.isImage) {
            photoLocalMs = clampedLocal
        } else {
            player.seekTo(clampedLocal)
        }
        val before = clips.takeWhile { it.id != c.id }.sumOf { it.outputMs }
        val localOutput = if (c.isImage) clampedLocal else (clampedLocal / c.speed).toLong()
        val timelineMs = before + localOutput
        playbackClock.update(clampedLocal, timelineMs, playing = false)
        syncPipPlayback(timelineMs, mainIsPlaying = false)
        syncAudioPreview(timelineMs, mainIsPlaying = false)
    }

    fun playAll() {
        if (clips.isEmpty()) { toast("Add a video or photo first"); return }
        stopPhotoTicker()
        playlist = clips.toList()
        previewAll = true
        previewKey = null
        val start = playlist.indexOfFirst { it.id == selectedId }.coerceAtLeast(0)
        startPlaylistClipAt(start, 0L, autoPlay = true)
    }

    private fun startPlaylistClipAt(index: Int, localOutputMs: Long, autoPlay: Boolean) {
        if (index !in playlist.indices) {
            stopPhotoTicker()
            player.pause()
            multiPipController.pauseAll()
            multiAudioEngine.pauseAll()
            val endTotal = playlistTotalMs()
            val lastClip = playlist.lastOrNull()
            val lastPos = if (lastClip?.isImage == true) lastClip.outputMs else player.currentPosition.coerceAtLeast(0L)
            playbackClock.update(lastPos, endTotal, playing = false)
            return
        }
        activePlaylistIndex = index
        val c = playlist[index]
        selectedId = c.id
        val clipStartMs = playlist.take(index).sumOf { it.outputMs }
        val clampedOut = localOutputMs.coerceIn(0L, c.outputMs.coerceAtLeast(1L))
        val timelineMs = clipStartMs + clampedOut

        if (c.isImage) {
            player.pause()
            player.clearMediaItems()
            previewKey = null
            loadPhotoPreviewImmediate(c)
            photoLocalMs = clampedOut
            playbackClock.update(clampedOut, timelineMs, playing = autoPlay)
            syncPipPlayback(timelineMs, mainIsPlaying = autoPlay)
            syncAudioPreview(timelineMs, mainIsPlaying = autoPlay)
            if (autoPlay) {
                startPhotoPlaybackTicker(c, clipStartMs, inPlayAll = true)
            } else {
                stopPhotoTicker()
            }
        } else {
            stopPhotoTicker()
            previewBitmap = null
            previewImageId = -1L
            val localSrcMs = (clampedOut * c.speed).toLong().coerceIn(0L, c.trimmedMs.coerceAtLeast(1L))
            player.setMediaItem(clipItem(c), localSrcMs)
            player.prepare()
            val startFrac = (localSrcMs.toFloat() / c.trimmedMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            applyClipSettings(
                c,
                kfFrac = if (autoPlay) -1f else startFrac,
                liveAnimate = autoPlay,
                liveStartFrac = startFrac
            )
            if (autoPlay) player.play() else player.pause()
            playbackClock.update(localSrcMs, timelineMs, playing = autoPlay)
            syncPipPlayback(timelineMs, mainIsPlaying = autoPlay)
            syncAudioPreview(timelineMs, mainIsPlaying = autoPlay)
        }
    }

    private fun startPhotoPlaybackTicker(clip: Clip, clipStartTimelineMs: Long, inPlayAll: Boolean) {
        photoTickerJob?.cancel()
        isPhotoPlaying = true
        val clipDur = clip.outputMs.coerceAtLeast(100L)
        val startLocal = photoLocalMs.coerceIn(0L, clipDur)
        val startWall = SystemClock.elapsedRealtime()
        photoTickerJob = viewModelScope.launch {
            while (isActive && isPhotoPlaying) {
                val elapsed = (SystemClock.elapsedRealtime() - startWall).coerceAtLeast(0L)
                val nextLocal = (startLocal + elapsed).coerceAtMost(clipDur)
                photoLocalMs = nextLocal
                val projNow = clipStartTimelineMs + nextLocal
                playbackClock.update(nextLocal, projNow, playing = true)
                syncPipPlayback(projNow, mainIsPlaying = true)
                syncAudioPreview(projNow, mainIsPlaying = true)
                if (nextLocal >= clipDur) {
                    isPhotoPlaying = false
                    photoTickerJob = null
                    if (inPlayAll && previewAll) {
                        startPlaylistClipAt(activePlaylistIndex + 1, 0L, autoPlay = true)
                    } else {
                        playbackClock.update(clipDur, clipStartTimelineMs + clipDur, playing = false)
                        multiPipController.pauseAll()
                        multiAudioEngine.pauseAll()
                    }
                    break
                }
                delay(33L)
            }
        }
    }

    fun stopPlayAll() {
        if (!previewAll) return
        previewAll = false
        stopPhotoTicker()
        player.pause(); player.clearMediaItems(); previewKey = null
        multiPipController.pauseAll()
        multiAudioEngine.pauseAll()
        selected?.let { applyPreview(it, liveAnimate = false) }
        syncPlaybackClock()
    }

    private fun leavePlayAll() {
        if (!previewAll) return
        previewAll = false
        stopPhotoTicker()
        player.pause(); player.clearMediaItems(); previewKey = null
        multiPipController.pauseAll()
        multiAudioEngine.pauseAll()
        viewModelScope.launch { delay(150); selected?.let { applyPreview(it, liveAnimate = false) } }
    }

    fun projectPositionMs(): Long {
        if (!previewAll || playlist.isEmpty()) return 0L
        val idx = activePlaylistIndex.coerceIn(0, playlist.lastIndex)
        val before = playlist.take(idx).sumOf { it.outputMs }
        val c = playlist[idx]
        val localOut = if (c.isImage) {
            photoLocalMs.coerceIn(0L, c.outputMs)
        } else {
            (player.currentPosition.coerceAtLeast(0L) / c.speed).toLong().coerceIn(0L, c.outputMs)
        }
        return before + localOut
    }

    fun playlistTotalMs(): Long = if (previewAll) playlist.sumOf { it.outputMs } else 0L

    fun syncPlaybackClock() {
        val activeClip = if (previewAll) playlist.getOrNull(activePlaylistIndex) else selected
        val p = if (activeClip?.isImage == true) photoLocalMs.coerceAtLeast(0L) else player.currentPosition.coerceAtLeast(0L)
        val proj = if (previewAll) projectPositionMs() else currentProjectCursorMs()
        playbackClock.update(p, proj, isPlaybackActive)
    }

    fun seekProject(ms: Long) {
        if (!previewAll || playlist.isEmpty()) return
        val resolved = PlaybackSyncEngine.resolveTimelineCursor(playlist, ms) ?: return
        val wasPlaying = isPlaybackActive
        startPlaylistClipAt(resolved.clipIndex, resolved.localOutputMs, autoPlay = wasPlaying)
    }

    fun togglePlay() {
        if (isPlaybackActive) {
            stopPhotoTicker()
            player.pause()
            multiPipController.pauseAll()
            multiAudioEngine.pauseAll()
            syncPlaybackClock()
            return
        }
        if (previewAll && playlist.isNotEmpty()) {
            val cur = playlist.getOrNull(activePlaylistIndex)
            if (cur == null) {
                startPlaylistClipAt(0, 0L, autoPlay = true)
            } else if (cur.isImage) {
                val atEnd = activePlaylistIndex == playlist.lastIndex && photoLocalMs >= cur.outputMs
                if (atEnd) startPlaylistClipAt(0, 0L, autoPlay = true)
                else startPlaylistClipAt(activePlaylistIndex, if (photoLocalMs >= cur.outputMs) 0L else photoLocalMs, autoPlay = true)
            } else {
                if (player.playbackState == Player.STATE_ENDED) {
                    startPlaylistClipAt(0, 0L, autoPlay = true)
                } else {
                    val curFrac = (player.currentPosition.coerceAtLeast(0L).toFloat() / cur.trimmedMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                    applyClipSettings(cur, kfFrac = -1f, liveAnimate = true, liveStartFrac = curFrac)
                    player.play()
                    val posNow = currentProjectCursorMs()
                    playbackClock.update(player.currentPosition.coerceAtLeast(0L), posNow, playing = true)
                    syncPipPlayback(posNow, mainIsPlaying = true)
                    syncAudioPreview(posNow, mainIsPlaying = true)
                }
            }
            return
        }
        val sel = selected ?: return
        if (sel.isImage) {
            if (photoLocalMs >= sel.outputMs) photoLocalMs = 0L
            loadPhotoPreviewImmediate(sel)
            val before = clips.takeWhile { it.id != sel.id }.sumOf { it.outputMs }
            startPhotoPlaybackTicker(sel, before, inPlayAll = false)
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            val curFrac = (player.currentPosition.coerceAtLeast(0L).toFloat() / sel.trimmedMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            applyClipSettings(sel, kfFrac = -1f, liveAnimate = true, liveStartFrac = curFrac)
            player.play()
            val cur = currentProjectCursorMs()
            playbackClock.update(player.currentPosition.coerceAtLeast(0L), cur, playing = true)
            syncPipPlayback(cur, mainIsPlaying = true)
            syncAudioPreview(cur, mainIsPlaying = true)
        }
    }

    // ---------- professional export engine ----------
    fun applyPreset(kind: Int) {
        val maxQ = capabilities.supportedResolutions.last()
        when (kind) {
            0 -> { aspect = Aspect.R9x16; quality = minOf(1080, maxQ); fill = true; fps = 30; bitrateLevel = 2; customBitrateMbps = 0f; audioBitrateKbps = 192 }
            1 -> { aspect = Aspect.R16x9; quality = minOf(1080, maxQ); fill = true; fps = 0; bitrateLevel = 2; customBitrateMbps = 0f; audioBitrateKbps = 256 }
            2 -> { aspect = Aspect.R4x5; quality = minOf(1080, maxQ); fill = true; fps = 30; bitrateLevel = 1; customBitrateMbps = 0f; audioBitrateKbps = 192 }
            3 -> { aspect = Aspect.R9x16; quality = 720; fill = true; fps = 30; bitrateLevel = 1; customBitrateMbps = 0f; audioBitrateKbps = 128 }
            4 -> { aspect = Aspect.R16x9; quality = minOf(1440, maxQ); fill = true; fps = 60.takeIf { it in capabilities.supportedFps } ?: 0; bitrateLevel = 3; customBitrateMbps = 0f; audioBitrateKbps = 320 }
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

    private fun preflight(
        clipsSnapshot: List<Clip>,
        pipsSnapshot: List<PipClip>,
        tracksSnapshot: List<AudioTrack>,
        needBytes: Long
    ): String? {
        clipsSnapshot.forEachIndexed { i, c ->
            if (!canOpen(c.uri)) return "Clip ${i + 1} is no longer available. Delete or re-import it."
        }
        pipsSnapshot.forEachIndexed { i, p ->
            if (!canOpen(p.uri)) return "PiP track ${i + 1} (“${p.label}”) is no longer available."
        }
        tracksSnapshot.forEach {
            if (!canOpen(it.uri)) return "Audio track “${it.name}” is no longer available."
        }
        val free = StatFs(ctx.cacheDir.path).availableBytes
        if (free < needBytes) return "Not enough free storage. Free about ${needBytes / 1_000_000} MB and retry."
        return null
    }

    private fun releasePreviewDecodersForExport() {
        runCatching {
            stopPhotoTicker()
            previewAll = false
            previewKey = null
            player.pause()
            player.stop()
            player.clearMediaItems()
        }
        runCatching {
            multiPipController.clearAll()
            pipPlayer.stop()
        }
        runCatching {
            multiAudioEngine.clearAll()
            audioPreviewPlayer.stop()
        }
    }

    private fun restorePreviewAfterExport() {
        selected?.let { c ->
            runCatching { applyPreview(c) }
        }
    }

    private fun logExportDiagnostic(detail: String) {
        runCatching {
            val f = File(ctx.filesDir, "last_export_error.log")
            f.writeText("${System.currentTimeMillis()}: $detail\n")
        }
    }

    fun startExport() {
        if (clips.isEmpty() || export is ExportState.Running) return
        releasePreviewDecodersForExport()
        val clipsSnap = clips.toList()
        val pipsSnap = pipClips.toList()
        val tracksSnap = audioTracks.toList()
        val (w, h) = outputSize()
        val needBytes = (totalMs / 1000.0 * effectiveBitrateBps(w, h) / 8.0 * 2.2).toLong() + 30_000_000L
        export = ExportState.Running(0f, "Checking media & freeing decoders…")
        viewModelScope.launch {
            val problem = withContext(Dispatchers.IO) { preflight(clipsSnap, pipsSnap, tracksSnap, needBytes) }
            if (problem != null) {
                export = ExportState.Failed(problem)
                restorePreviewAfterExport()
                return@launch
            }
            runExport(useFallbackCodec = false, includePipAudio = true)
        }
    }

    private fun runExport(
        useFallbackCodec: Boolean,
        includePipAudio: Boolean,
        preExtractPipAudio: Boolean = true
    ) {
        val clipsSnap = clips.toList()
        val pipsSnap = pipClips.toList()
        val tracksSnap = audioTracks.toList()
        val thumbsSnap = pipThumbs.toMap()
        val bgSnap = canvasBackground
        val fillSnap = fill
        val fpsSnap = fps
        val (w, h) = outputSize()
        val layout = if (fillSnap) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT

        cleanupTempExportFiles()

        viewModelScope.launch {
            var tempPipAudioFiles: Map<Long, File> = emptyMap()
            val comp = try {
                val hasActiveUnmutedVideoPip = includePipAudio &&
                    pipsSnap.any { it.visible && !it.isImage && !it.muted && it.volume > 0.001f }
                if (hasActiveUnmutedVideoPip && preExtractPipAudio) {
                    export = ExportState.Running(0.01f, "Preparing PiP audio mix…")
                    val projTotalMs = clipsSnap.sumOf { it.outputMs }.coerceAtLeast(100L)
                    tempPipAudioFiles = withContext(Dispatchers.IO) {
                        preExtractPipAudioTracks(ctx, pipsSnap, projTotalMs)
                    }
                    activeTempExportFiles.addAll(tempPipAudioFiles.values)
                }

                if (export !is ExportState.Running) {
                    cleanupTempExportFiles()
                    restorePreviewAfterExport()
                    return@launch
                }

                export = ExportState.Running(0.03f, "Preparing timeline & PiP layers…")
                withContext(Dispatchers.IO) {
                    buildComposition(
                        ctx = ctx,
                        clips = clipsSnap,
                        presentation = Presentation.createForWidthAndHeight(w, h, layout),
                        outputWidth = w,
                        outputHeight = h,
                        tracks = tracksSnap,
                        pipClips = pipsSnap,
                        fps = fpsSnap,
                        pipFallbacks = thumbsSnap,
                        canvasBackground = bgSnap,
                        fillFrame = fillSnap,
                        includePipAudio = includePipAudio,
                        preExtractedPipAudio = tempPipAudioFiles
                    )
                }
            } catch (err: Throwable) {
                cleanupTempExportFiles()
                val msg = "Export setup error: ${err.javaClass.simpleName}: ${err.message ?: "unknown"}"
                logExportDiagnostic(msg)
                export = ExportState.Failed(msg)
                restorePreviewAfterExport()
                return@launch
            }

            if (export !is ExportState.Running) {
                cleanupTempExportFiles()
                restorePreviewAfterExport()
                return@launch
            }

            val out = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
            activeExportFile = out

            val mime = if (useFallbackCodec || !capabilities.supportsH265) MimeTypes.VIDEO_H264 else videoCodec.mimeType
            val baseEncoderFactory = DefaultEncoderFactory.Builder(ctx)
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
            val encoderFactory = AudioBitrateEncoderFactory(baseEncoderFactory, audioBitrateKbps * 1000)

            val t = Transformer.Builder(ctx)
                .setVideoMimeType(mime)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        viewModelScope.launch onCompletedLaunch@{
                            transformer = null
                            export = ExportState.Running(0.98f, "Validating MP4 streams…")
                            val validation = withContext(Dispatchers.IO) {
                                val expectAudio = hasExpectedExportAudio(
                                    ctx = ctx,
                                    clips = clipsSnap,
                                    pipClips = pipsSnap,
                                    tracks = tracksSnap,
                                    includePipAudio = includePipAudio,
                                    preExtractedPipAudio = tempPipAudioFiles
                                )
                                ExportValidator.validate(out, expectAudio = expectAudio)
                            }
                            cleanupTempExportFiles()
                            if (!validation.valid) {
                                out.delete()
                                activeExportFile = null
                                export = ExportState.Failed(validation.summary)
                                ExportService.stop(ctx)
                                restorePreviewAfterExport()
                                return@onCompletedLaunch
                            }
                            val uri = withContext(Dispatchers.IO) { saveToGallery(out) }
                            activeExportFile = null
                            if (uri != null) {
                                val entry = ExportHistoryEntry(
                                    id = System.currentTimeMillis(),
                                    projectName = projectName,
                                    uriString = uri.toString(),
                                    summary = validation.summary
                                )
                                exportHistory = (listOf(entry) + exportHistory).take(30)
                                ExportHistoryStore.save(projectsDir, exportHistory)
                            }
                            export = if (uri != null) ExportState.Done(uri, validation)
                            else ExportState.Failed("Could not save to Movies/VideoEditor. Check free storage.")
                            ExportService.stop(ctx, if (uri != null) "Saved (${validation.summary})" else null)
                            restorePreviewAfterExport()
                        }
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        transformer = null
                        out.delete()
                        activeExportFile = null
                        cleanupTempExportFiles()
                        val causeMsg = exportException.cause?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: ""
                        logExportDiagnostic(
                            "Transformer onError [${exportException.errorCodeName}] res=${w}x${h} pips=${pipsSnap.size} " +
                                "fallback=$useFallbackCodec pipAudio=$includePipAudio preExtract=$preExtractPipAudio " +
                                "msg=${exportException.message} cause=$causeMsg"
                        )
                        // Stage 1 fallback: retry with H.264 if H.265 or hardware encoder rejected settings
                        if (!useFallbackCodec && videoCodec == VideoCodec.H265) {
                            export = ExportState.Running(0f, "Retrying with H.264 fallback…")
                            runExport(
                                useFallbackCodec = true,
                                includePipAudio = includePipAudio,
                                preExtractPipAudio = preExtractPipAudio
                            )
                            return
                        }
                        // Stage 2 fallback: try direct normalized PiP audio mixing before ever dropping PiP audio
                        val hasUnmutedVideoPip = pipsSnap.any { !it.isImage && it.visible && !it.muted && it.volume > 0.001f }
                        if (includePipAudio && preExtractPipAudio && hasUnmutedVideoPip) {
                            export = ExportState.Running(0f, "Retrying PiP export with direct audio mix…")
                            runExport(
                                useFallbackCodec = true,
                                includePipAudio = true,
                                preExtractPipAudio = false
                            )
                            return
                        }
                        // Stage 3 last-resort fallback: if both pre-extracted WAV and direct PiP audio failed, keep video-only PiP
                        if (includePipAudio && hasUnmutedVideoPip) {
                            export = ExportState.Running(0f, "Retrying PiP export with safe audio mix…")
                            runExport(
                                useFallbackCodec = true,
                                includePipAudio = false,
                                preExtractPipAudio = false
                            )
                            return
                        }
                        val userMsg = buildString {
                            append(exportException.message ?: "Export failed")
                            append(" (${exportException.errorCodeName})")
                            if (causeMsg.isNotBlank()) append("\n$causeMsg")
                        }
                        export = ExportState.Failed(userMsg)
                        ExportService.stop(ctx)
                        restorePreviewAfterExport()
                    }
                })
                .build()

            transformer = t
            try {
                ExportService.start(ctx)
                t.start(comp, out.absolutePath)
            } catch (err: Throwable) {
                transformer = null
                out.delete()
                activeExportFile = null
                cleanupTempExportFiles()
                val msg = "Could not start encoder: ${err.javaClass.simpleName}: ${err.message ?: "unknown"}"
                logExportDiagnostic(msg)
                export = ExportState.Failed(msg)
                ExportService.stop(ctx)
                restorePreviewAfterExport()
                return@launch
            }

            val holder = ProgressHolder()
            while (export is ExportState.Running && transformer === t) {
                runCatching {
                    if (t.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) {
                        val pct = holder.progress.coerceIn(0, 97)
                        val label = if (pipsSnap.isNotEmpty()) "Compositing ${pipsSnap.size} PiP + main video… $pct%" else "Encoding video… $pct%"
                        export = ExportState.Running(pct / 100f, label)
                        ExportService.progress(ctx, pct, label)
                    }
                }
                delay(250)
            }
        }
    }

    fun cancelExport() {
        runCatching { transformer?.cancel() }
        transformer = null
        activeExportFile?.delete()
        activeExportFile = null
        cleanupTempExportFiles()
        export = ExportState.Idle
        ExportService.stop(ctx)
        restorePreviewAfterExport()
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
        stopPhotoTicker()
        runCatching { recorder?.stop() }
        recorder?.release()
        if (transformer != null || export is ExportState.Running) {
            runCatching { transformer?.cancel() }
            runCatching { ExportService.stop(ctx) }
        }
        transformer = null
        activeExportFile?.delete()
        cleanupTempExportFiles()
        thumbnailCache.clearMemory()
        multiPipController.releaseExtraPlayers()
        multiAudioEngine.releaseExtraPlayers()
        player.release()
        pipPlayer.release()
        audioPreviewPlayer.release()
    }
}
