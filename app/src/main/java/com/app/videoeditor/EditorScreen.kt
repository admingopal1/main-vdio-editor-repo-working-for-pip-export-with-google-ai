@file:OptIn(androidx.media3.common.util.UnstableApi::class, ExperimentalMaterial3Api::class)

package com.app.videoeditor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.app.videoeditor.ui.*
import com.app.videoeditor.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Locale

enum class Tool(val title: String) {
    Pip("PiP Studio"),
    Effects("Effects & LUT"),
    Text("Text & Captions"),
    Audio("Audio Studio"),
    SmartAi("Smart Tools"),
    Speed("Speed"),
    Volume("Clip Audio"),
    Filters("Color Presets"),
    Adjust("Color Grade"),
    Transition("Transitions"),
    Keyframes("Keyframes"),
    Animate("Motion"),
    Fade("Fade"),
    Crop("Crop"),
    Transform("Transform"),
    Stickers("Stickers"),
    Canvas("Canvas & Export")
}

private val stickerList = listOf(
    "😀", "😂", "😍", "🥳", "😎", "🤩", "😱", "🙌", "🔥", "✨", "💯", "❤️", "👍", "👏", "🎉", "⭐",
    "🌈", "💥", "🎵", "🎬", "📸", "🚀", "💡", "✅", "⚡", "🌟", "👀", "💪", "🍿", "🎁", "👑", "🌹",
    "☀️", "🌙", "🦋", "🐶", "🐱", "🏆", "➡️", "📍"
)

fun fmt(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var tool by remember { mutableStateOf<Tool?>(null) }
    var dpPerSec by remember { mutableFloatStateOf(42f) }
    var showProjects by remember { mutableStateOf(false) }
    var showMediaHub by remember { mutableStateOf(false) }
    var showMissingDialog by remember { mutableStateOf(false) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var pendingRelink by remember { mutableStateOf<MissingMediaRef?>(null) }
    var kfSel by remember { mutableIntStateOf(0) }
    val clip = vm.selected
    var pos by remember { mutableLongStateOf(0L) }
    var projPos by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    val view = LocalView.current

    BackHandler(enabled = tool != null || showProjects || showMediaHub || showMissingDialog || multiSelectMode) {
        when {
            showMissingDialog -> showMissingDialog = false
            showMediaHub -> showMediaHub = false
            showProjects -> showProjects = false
            multiSelectMode -> { multiSelectMode = false; vm.clearMultiSelection() }
            tool != null -> tool = null
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            pos = vm.player.currentPosition
            projPos = vm.projectPositionMs()
            playing = vm.player.isPlaying
            val activeTimelineMs = if (vm.previewAll) projPos else vm.currentProjectCursorMs()
            vm.syncPipPlayback(activeTimelineMs, playing)
            vm.syncAudioPreview(activeTimelineMs, playing)
            delay(80)
        }
    }
    LaunchedEffect(vm.export, playing) {
        view.keepScreenOn = vm.export is ExportState.Running || playing
    }
    val kfKey = if (clip != null && clip.keyframes.isNotEmpty() && !playing) pos / 80 else -1L
    LaunchedEffect(clip, kfKey, vm.bypassGrading) {
        if (clip != null) {
            delay(80)
            val frac = if (clip.keyframes.isNotEmpty() && !playing && !clip.isImage)
                (pos.toFloat() / clip.trimmedMs.coerceAtLeast(1)).coerceIn(0f, 1f) else -1f
            vm.applyPreview(clip, frac)
        }
    }
    LaunchedEffect(vm.selectedPip) {
        vm.applyPipPreview(vm.selectedPip)
    }
    LaunchedEffect(vm.clips.map { Triple(it.id, it.startMs, it.endMs) }, vm.audioTracks.map { it.uri }, vm.pipClips.map { it.uri }) {
        vm.clips.filter { !it.isImage }.forEach {
            vm.ensureWaveform(it.uri)
            vm.ensureClipFilmstrip(it)
        }
        vm.audioTracks.forEach { vm.ensureWaveform(it.uri) }
        vm.pipClips.filter { !it.isImage }.forEach { vm.ensureWaveform(it.uri) }
    }
    LaunchedEffect(clip == null) {
        if (clip == null && tool != null && tool != Tool.Audio && tool != Tool.Canvas && tool != Tool.SmartAi) {
            tool = null
        }
    }

    val pickMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { u -> runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        vm.addUris(uris)
    }
    val replaceClipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u ->
        if (u != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            vm.replaceSelectedClipMedia(u)
        }
    }
    val pickPipMedia = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uris.forEach { u -> runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
        vm.addPipUris(uris)
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            vm.addAudio(u)
        }
    }
    val relinkDocLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        val ref = pendingRelink
        pendingRelink = null
        if (u != null && ref != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            vm.relinkMedia(ref.kind, ref.itemId, u)
        }
    }
    val backupExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { u ->
        if (u != null) vm.exportProjectBackup(u)
    }
    val backupImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.importProjectBackup(u)
    }
    val pickLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.importLut(u)
    }
    val pickFont = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.importCustomFont(u)
    }
    val pickSrt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) vm.importSrt(u)
    }
    val exportSrtLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { u ->
        if (u != null) vm.exportSrt(u)
    }
    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) vm.addDictatedCaption(spoken)
        }
    }
    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.startExport() }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startVoice()
    }

    fun recordVoice() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startVoice()
        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
    }
    fun dictateCaption() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, vm.speechLanguageTag)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak caption (${vm.speechLanguageTag})")
        }
        runCatching { speechLauncher.launch(intent) }
            .onFailure { Toast.makeText(ctx, "Speech recognition service unavailable on this device", Toast.LENGTH_SHORT).show() }
    }
    fun requestExport() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.startExport()
    }
    fun addMedia() = pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    fun addPipMedia() = pickPipMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
    fun tick() = haptic.performHapticFeedback(HapticFeedbackType.LongPress)

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(StudioBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.Spacebar -> { vm.togglePlay(); true }
                    Key.DirectionLeft -> { vm.stepFrame(-1); true }
                    Key.DirectionRight -> { vm.stepFrame(1); true }
                    Key.S -> { vm.split(); true }
                    Key.Z -> if (ev.isCtrlPressed) { vm.undo(); true } else false
                    Key.Y -> if (ev.isCtrlPressed) { vm.redo(); true } else false
                    else -> false
                }
            }
    ) {
        val isWideTablet = maxWidth >= 840.dp

        Column(Modifier.fillMaxSize()) {
            // ---------- Top studio bar ----------
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(StudioSurface)
                    .border(0.5.dp, StudioBorder)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showProjects = true }
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                        .testTag("projects_header_button")
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(vm.projectName, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Open projects", tint = StudioTextSecondary, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        if (vm.clips.isEmpty()) "Tap to switch projects or templates"
                        else "${vm.clips.size} clips · ${fmt(vm.totalMs)} · ${vm.quality}p · ${vm.videoCodec.label.substringBefore(' ')}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioTextSecondary,
                        maxLines = 1
                    )
                }
                if (vm.missingMediaRefs.isNotEmpty()) {
                    IconButton(
                        onClick = { showMissingDialog = true },
                        modifier = Modifier.testTag("missing_media_alert_button")
                    ) {
                        Icon(Icons.Rounded.BrokenImage, contentDescription = "Relink missing media", tint = StudioPipCoral)
                    }
                }
                IconButton(
                    onClick = { showMediaHub = true },
                    modifier = Modifier.testTag("media_hub_button")
                ) {
                    Icon(Icons.Rounded.PermMedia, contentDescription = "Media hub", tint = StudioTextSecondary)
                }
                IconButton(
                    onClick = { vm.rippleEditEnabled = !vm.rippleEditEnabled },
                    modifier = Modifier.testTag("ripple_edit_toggle")
                ) {
                    Icon(
                        Icons.Rounded.LinearScale,
                        contentDescription = if (vm.rippleEditEnabled) "Ripple edit enabled" else "Ripple edit disabled",
                        tint = if (vm.rippleEditEnabled) StudioAudioEmerald else StudioTextSecondary
                    )
                }
                IconButton(
                    onClick = { vm.magneticSnap = !vm.magneticSnap },
                    modifier = Modifier.testTag("magnetic_snap_toggle")
                ) {
                    Icon(
                        Icons.Rounded.AutoFixNormal,
                        contentDescription = if (vm.magneticSnap) "Magnetic snap enabled" else "Magnetic snap disabled",
                        tint = if (vm.magneticSnap) StudioAccentAmber else StudioTextSecondary
                    )
                }
                Button(
                    onClick = { requestExport() },
                    enabled = vm.clips.isNotEmpty(),
                    shape = RoundedCornerShape(18.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.testTag("export_button")
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export")
                }
            }

            // ---------- Preview + Tablet Two-Pane Inspector ----------
            if (isWideTablet && tool != null) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    PreviewCanvas(
                        vm = vm,
                        clip = clip,
                        pos = pos,
                        projPos = projPos,
                        modifier = Modifier.weight(1.25f).fillMaxHeight(),
                        onAddMedia = { addMedia() },
                        onSelectPip = { pid ->
                            vm.selectedPipId = pid
                            vm.pipClips.firstOrNull { it.id == pid }?.let { vm.applyPipPreview(it) }
                            tool = Tool.Pip
                        }
                    )
                    Column(
                        Modifier
                            .weight(0.95f)
                            .fillMaxHeight()
                            .background(StudioSurface)
                            .border(0.5.dp, StudioBorder)
                    ) {
                        ToolInspectorHeader(tool!!, onClose = { tool = null })
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            ActiveToolPanel(
                                vm = vm, tool = tool!!, clip = clip, pos = pos, kfSel = kfSel,
                                onKfSel = { kfSel = it }, onPickPip = { addPipMedia() },
                                onPickAudio = { pickAudio.launch(arrayOf("audio/*")) },
                                onRecordVoice = { recordVoice() },
                                onImportLut = { pickLut.launch(arrayOf("*/*")) },
                                onImportFont = { pickFont.launch(arrayOf("*/*")) },
                                onDictateCaption = { dictateCaption() },
                                onImportSrt = { pickSrt.launch(arrayOf("*/*")) },
                                onExportSrt = { exportSrtLauncher.launch("${vm.projectName.replace(' ', '_')}.srt") }
                            )
                        }
                    }
                }
            } else {
                PreviewCanvas(
                    vm = vm,
                    clip = clip,
                    pos = pos,
                    projPos = projPos,
                    modifier = Modifier.weight(1f),
                    onAddMedia = { addMedia() },
                    onSelectPip = { pid ->
                        vm.selectedPipId = pid
                        vm.pipClips.firstOrNull { it.id == pid }?.let { vm.applyPipPreview(it) }
                        tool = Tool.Pip
                    }
                )
            }

            // ---------- Transport & timeline zoom/undo bar ----------
            val totalAll = vm.playlistTotalMs().coerceAtLeast(1)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(StudioSurface)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { vm.togglePlay() },
                    enabled = vm.previewAll || (clip != null && !clip.isImage),
                    modifier = Modifier.testTag("play_pause_button")
                ) {
                    Icon(
                        if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playing) "Pause" else "Play",
                        tint = Color.White
                    )
                }
                IconButton(
                    onClick = { vm.playAll() },
                    enabled = vm.clips.any { !it.isImage },
                    modifier = Modifier.testTag("play_all_button")
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Play full timeline", tint = StudioPrimary)
                }
                if (vm.previewAll) {
                    Slider(
                        value = projPos.coerceIn(0, totalAll).toFloat() / totalAll,
                        onValueChange = { vm.seekProject((it * totalAll).toLong()) },
                        modifier = Modifier.weight(1f)
                    )
                } else if (clip != null && !clip.isImage) {
                    val dur = clip.trimmedMs.coerceAtLeast(1)
                    Slider(
                        value = pos.coerceIn(0, dur).toFloat() / dur,
                        onValueChange = { vm.scrubTo(clip, (it * dur).toLong()) },
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                IconButton(onClick = { dpPerSec = (dpPerSec / 1.35f).coerceAtLeast(12f) }) {
                    Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out timeline", tint = StudioTextSecondary)
                }
                IconButton(onClick = { dpPerSec = (dpPerSec * 1.35f).coerceAtMost(160f) }) {
                    Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in timeline", tint = StudioTextSecondary)
                }
                IconButton(onClick = { vm.undo() }, enabled = vm.undoCount > 0, modifier = Modifier.testTag("undo_button")) {
                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
                }
                IconButton(onClick = { vm.redo() }, enabled = vm.redoCount > 0, modifier = Modifier.testTag("redo_button")) {
                    Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
                }
            }

            // ---------- Batch Multi-Select Action Bar ----------
            if (multiSelectMode || vm.multiSelectedIds.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(StudioSurfaceElevated)
                        .border(0.5.dp, StudioAccentAmber.copy(alpha = 0.6f))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${vm.multiSelectedIds.size} selected",
                        style = MaterialTheme.typography.labelMedium,
                        color = StudioAccentAmber,
                        fontWeight = FontWeight.Bold
                    )
                    AssistChip(onClick = { vm.batchMuteSelected(true) }, label = { Text("Mute") })
                    AssistChip(onClick = { vm.batchMuteSelected(false) }, label = { Text("Unmute") })
                    AssistChip(onClick = { vm.batchApplyFilter(Filter.Cinema) }, label = { Text("Cinema") })
                    if (vm.copiedAttributes != null) {
                        AssistChip(onClick = { vm.pasteAttributesToSelected() }, label = { Text("Paste Grade") })
                    }
                    AssistChip(onClick = { vm.batchDeleteSelected() }, label = { Text("Delete", color = StudioDanger) })
                    TextButton(onClick = { multiSelectMode = false; vm.clearMultiSelection() }) { Text("Done") }
                }
            }

            // ---------- Multi-track magnetic timeline ----------
            TimelineView(
                vm = vm,
                pos = pos,
                dpPerSec = dpPerSec,
                multiSelectMode = multiSelectMode,
                tick = { tick() },
                onAdd = { addMedia() },
                onAddPip = { addPipMedia() },
                openTool = { tool = it }
            )

            // ---------- Bottom: Studio toolbar or phone active inspector ----------
            if (tool == null || isWideTablet) {
                StudioToolbar(
                    vm = vm,
                    clip = clip,
                    multiSelectMode = multiSelectMode,
                    onToggleMultiSelect = { tick(); multiSelectMode = !multiSelectMode; if (!multiSelectMode) vm.clearMultiSelection() },
                    onReplaceClip = { replaceClipLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    openTool = { tick(); tool = it },
                    addMedia = { tick(); addMedia() },
                    tick = { tick() }
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(270.dp)
                        .background(StudioSurface)
                        .border(0.5.dp, StudioBorder)
                ) {
                    ToolInspectorHeader(tool!!, onClose = { tool = null })
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        ActiveToolPanel(
                            vm = vm,
                            tool = tool!!,
                            clip = clip,
                            pos = pos,
                            kfSel = kfSel,
                            onKfSel = { kfSel = it },
                            onPickPip = { addPipMedia() },
                            onPickAudio = { pickAudio.launch(arrayOf("audio/*")) },
                            onRecordVoice = { recordVoice() },
                            onImportLut = { pickLut.launch(arrayOf("*/*")) },
                            onImportFont = { pickFont.launch(arrayOf("*/*")) },
                            onDictateCaption = { dictateCaption() },
                            onImportSrt = { pickSrt.launch(arrayOf("*/*")) },
                            onExportSrt = { exportSrtLauncher.launch("${vm.projectName.replace(' ', '_')}.srt") }
                        )
                    }
                }
            }
        }
    }

    if (showProjects) {
        ProjectsProDialog(
            vm = vm,
            onBackupExport = { backupExportLauncher.launch("${vm.projectName.replace(' ', '_')}.vproj") },
            onBackupImport = { backupImportLauncher.launch(arrayOf("application/json", "*/*")) },
            onOpenMediaLibrary = { showMediaHub = true },
            onDismiss = { showProjects = false }
        )
    }
    if (showMediaHub) {
        MediaLibraryDialog(vm = vm, onDismiss = { showMediaHub = false })
    }
    if (showMissingDialog && vm.missingMediaRefs.isNotEmpty()) {
        MissingMediaDialog(
            vm = vm,
            onRelink = { ref ->
                pendingRelink = ref
                val mime = if (ref.kind == "Audio") arrayOf("audio/*") else arrayOf("video/*", "image/*", "*/*")
                relinkDocLauncher.launch(mime)
            },
            onDismiss = { showMissingDialog = false }
        )
    }
    ExportStatusDialog(vm)
}

@Composable
private fun ToolInspectorHeader(tool: Tool, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(StudioSurfaceElevated)
            .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(tool.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = onClose, modifier = Modifier.testTag("close_tool_panel_button")) {
            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Done")
        }
    }
}

@Composable
private fun StudioToolbar(
    vm: EditorViewModel,
    clip: Clip?,
    multiSelectMode: Boolean,
    onToggleMultiSelect: () -> Unit,
    onReplaceClip: () -> Unit,
    openTool: (Tool) -> Unit,
    addMedia: () -> Unit,
    tick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(StudioSurface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ToolBtn(Icons.Rounded.Add, "Add", true, StudioPrimary, "tool_add_media") { addMedia() }
        ToolBtn(Icons.Rounded.PictureInPictureAlt, "PiP", clip != null, StudioPipCoral, "tool_pip") { openTool(Tool.Pip) }
        ToolBtn(Icons.Rounded.ContentCut, "Split", clip != null && !clip.isImage, StudioTextPrimary, "tool_split") { tick(); vm.split() }
        ToolBtn(Icons.Rounded.Replay, if (clip?.reversed == true) "Un-Rev" else "Reverse", clip != null && !clip.isImage && !vm.reversingClip, StudioPipCoral, "tool_reverse") { tick(); vm.reverseSelectedClip() }
        ToolBtn(Icons.Rounded.AcUnit, "Freeze", clip != null && !clip.isImage, StudioAccentAmber, "tool_freeze") { tick(); vm.freezeFrameAtPlayhead() }
        ToolBtn(Icons.Rounded.SwapHorizontalCircle, "Replace", clip != null, StudioTextPrimary, "tool_replace") { tick(); onReplaceClip() }
        ToolBtn(Icons.Rounded.BookmarkAdd, "Marker", clip != null, StudioAccentAmber, "tool_marker") { tick(); vm.addMarkerAtPlayhead() }
        ToolBtn(Icons.Rounded.Checklist, if (multiSelectMode) "Selecting" else "Batch", vm.clips.size > 1, if (multiSelectMode) StudioAccentAmber else StudioTextPrimary, "tool_batch") { onToggleMultiSelect() }
        ToolBtn(Icons.Rounded.Audiotrack, "Extract Aud", clip != null && !clip.isImage, StudioAudioEmerald, "tool_extract_audio") { tick(); vm.extractAudioFromSelectedClip() }
        ToolBtn(Icons.Rounded.AutoFixHigh, "Effects", clip != null, StudioPrimary, "tool_effects") { openTool(Tool.Effects) }
        ToolBtn(Icons.Rounded.Subtitles, "Captions", clip != null, StudioTextIndigo, "tool_text") { openTool(Tool.Text) }
        ToolBtn(Icons.Rounded.GraphicEq, "Audio", true, StudioAudioEmerald, "tool_audio") { openTool(Tool.Audio) }
        ToolBtn(Icons.Rounded.AutoAwesome, "Smart", true, StudioAccentAmber, "tool_smart") { openTool(Tool.SmartAi) }
        ToolBtn(Icons.AutoMirrored.Rounded.CompareArrows, "Trans.", clip != null, StudioTextPrimary, "tool_transition") { openTool(Tool.Transition) }
        ToolBtn(Icons.Rounded.Speed, "Speed", clip != null && !clip.isImage, StudioTextPrimary, "tool_speed") { openTool(Tool.Speed) }
        ToolBtn(Icons.Rounded.Tune, "Grade", clip != null, StudioTextPrimary, "tool_adjust") { openTool(Tool.Adjust) }
        ToolBtn(Icons.Rounded.ColorLens, "Presets", clip != null, StudioTextPrimary, "tool_filters") { openTool(Tool.Filters) }
        ToolBtn(Icons.Rounded.Diamond, "Keyframes", clip != null, StudioAccentAmber, "tool_keyframes") { openTool(Tool.Keyframes) }
        ToolBtn(Icons.Rounded.Animation, "Motion", clip != null, StudioTextPrimary, "tool_animate") { openTool(Tool.Animate) }
        ToolBtn(Icons.AutoMirrored.Rounded.VolumeUp, "Clip Vol", clip != null && !clip.isImage, StudioTextPrimary, "tool_volume") { openTool(Tool.Volume) }
        ToolBtn(Icons.Rounded.Gradient, "Fade", clip != null, StudioTextPrimary, "tool_fade") { openTool(Tool.Fade) }
        ToolBtn(Icons.Rounded.Crop, "Crop", clip != null, StudioTextPrimary, "tool_crop") { openTool(Tool.Crop) }
        ToolBtn(Icons.Rounded.CropRotate, "Transform", clip != null, StudioTextPrimary, "tool_transform") { openTool(Tool.Transform) }
        ToolBtn(Icons.Rounded.EmojiEmotions, "Stickers", clip != null, StudioTextPrimary, "tool_stickers") { openTool(Tool.Stickers) }
        ToolBtn(Icons.Rounded.AspectRatio, "Export Set", true, StudioPrimary, "tool_canvas") { openTool(Tool.Canvas) }
        ToolBtn(Icons.Rounded.Link, if (clip?.groupId != null) "Ungroup" else "Group", clip != null, StudioTextPrimary, "tool_group") { tick(); vm.toggleGroupWithNext() }
        ToolBtn(Icons.Rounded.ContentCopy, "Copy", clip != null, StudioTextPrimary, "tool_duplicate") { tick(); vm.duplicate() }
        ToolBtn(Icons.Rounded.DeleteOutline, "Delete", clip != null, StudioDanger, "tool_delete") { tick(); vm.delete() }
    }
}

@Composable
private fun ToolBtn(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color,
    tag: String,
    onClick: () -> Unit
) {
    Column(
        Modifier
            .widthIn(min = 56.dp)
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (enabled) StudioSurfaceElevated else StudioSurface)
            .border(0.5.dp, if (enabled) StudioBorder else Color.Transparent, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) tint else StudioTextSecondary.copy(alpha = 0.35f),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) StudioTextPrimary else StudioTextSecondary.copy(alpha = 0.4f),
            maxLines = 1
        )
    }
}

@Composable
private fun ActiveToolPanel(
    vm: EditorViewModel,
    tool: Tool,
    clip: Clip?,
    pos: Long,
    kfSel: Int,
    onKfSel: (Int) -> Unit,
    onPickPip: () -> Unit,
    onPickAudio: () -> Unit,
    onRecordVoice: () -> Unit,
    onImportLut: () -> Unit,
    onImportFont: () -> Unit = {},
    onDictateCaption: () -> Unit,
    onImportSrt: () -> Unit,
    onExportSrt: () -> Unit
) {
    when (tool) {
        Tool.Pip -> PipStudioPanel(vm, onPickPip)
        Tool.Audio -> AudioStudioPanel(vm, onPickAudio, onRecordVoice)
        Tool.Canvas -> CanvasBackgroundAndExportPanel(vm)
        Tool.SmartAi -> SmartAiPanel(vm, clip)
        else -> {
            val c = clip ?: return
            val id = c.id
            when (tool) {
                Tool.Effects -> EffectsPanel(vm, c, onImportLut)
                Tool.Text -> TextAndCaptionsPanel(vm, c, onDictateCaption, onImportSrt, onExportSrt, onImportFont)
                Tool.Speed -> {
                    Slide("Playback speed", c.speed, 0.25f..4f, String.format(Locale.US, "%.2fx", c.speed)) { v ->
                        vm.update(id) { it.copy(speed = (v * 20).toInt() / 20f) }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.5f, 1f, 1.5f, 2f, 3f).forEach { s ->
                            FilterChip(selected = c.speed == s, onClick = { vm.update(id) { it.copy(speed = s) } }, label = { Text("${s}x") })
                        }
                    }
                    Text("Speed ramps (splits clip into 3 ramped segments)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = { vm.speedRamp(0) }, label = { Text("Slow-mo middle") })
                        AssistChip(onClick = { vm.speedRamp(1) }, label = { Text("Hero ramp") })
                        AssistChip(onClick = { vm.speedRamp(2) }, label = { Text("Fast rush") })
                    }
                    Text("Reverse & Slip Source Window", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.reverseSelectedClip() },
                            enabled = !vm.reversingClip,
                            modifier = Modifier.testTag("speed_reverse_button")
                        ) {
                            Text(if (vm.reversingClip) "Reversing ${(vm.reverseProgress * 100).toInt()}%" else if (c.reversed) "Restore Forward" else "Reverse Clip")
                        }
                        AssistChip(onClick = { vm.slipSelectedClip(-250L) }, label = { Text("Slip -0.25s") })
                        AssistChip(onClick = { vm.slipSelectedClip(250L) }, label = { Text("Slip +0.25s") })
                    }
                }
                Tool.Volume -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Mute clip audio", Modifier.weight(1f))
                        Switch(checked = c.muted, onCheckedChange = { m -> vm.update(id) { it.copy(muted = m) } })
                    }
                    Slide("Volume", c.volume, 0f..2f, "${(c.volume * 100).toInt()}%") { v ->
                        vm.update(id) { it.copy(volume = v, muted = false) }
                    }
                }
                Tool.Animate -> {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Anim.values().forEach { a ->
                            FilterChip(selected = c.anim == a, onClick = { vm.update(id) { it.copy(anim = a) } }, label = { Text(a.label) })
                        }
                    }
                }
                Tool.Fade -> {
                    Slide("Fade in", c.fadeInMs.toFloat(), 0f..3000f, "${c.fadeInMs} ms") { v ->
                        vm.update(id) { it.copy(fadeInMs = (v / 50).toLong() * 50) }
                    }
                    Slide("Fade out", c.fadeOutMs.toFloat(), 0f..3000f, "${c.fadeOutMs} ms") { v ->
                        vm.update(id) { it.copy(fadeOutMs = (v / 50).toLong() * 50) }
                    }
                }
                Tool.Filters -> {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Filter.values().forEach { f ->
                            FilterChip(selected = c.filter == f, onClick = { vm.update(id) { it.copy(filter = f) } }, label = { Text(f.label) })
                        }
                    }
                }
                Tool.Adjust -> ProColorGradePanel(vm, c)
                Tool.Crop -> {
                    Slide("Left", c.cropL, 0f..0.4f, "${(c.cropL * 100).toInt()}%") { v -> vm.update(id) { it.copy(cropL = v) } }
                    Slide("Right", c.cropR, 0f..0.4f, "${(c.cropR * 100).toInt()}%") { v -> vm.update(id) { it.copy(cropR = v) } }
                    Slide("Top", c.cropT, 0f..0.4f, "${(c.cropT * 100).toInt()}%") { v -> vm.update(id) { it.copy(cropT = v) } }
                    Slide("Bottom", c.cropB, 0f..0.4f, "${(c.cropB * 100).toInt()}%") { v -> vm.update(id) { it.copy(cropB = v) } }
                }
                Tool.Transform -> {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.update(id) { it.copy(rotation = (it.rotation + 90) % 360) } }) { Text("Rotate 90°") }
                        FilterChip(selected = c.flipH, onClick = { vm.update(id) { it.copy(flipH = !it.flipH) } }, label = { Text("Flip H") })
                        FilterChip(selected = c.flipV, onClick = { vm.update(id) { it.copy(flipV = !it.flipV) } }, label = { Text("Flip V") })
                    }
                    Slide("Zoom", c.zoom, 1f..3f, String.format(Locale.US, "%.2fx", c.zoom)) { v -> vm.update(id) { it.copy(zoom = v) } }
                }
                Tool.Stickers -> {
                    stickerList.chunked(8).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            row.forEach { emoji ->
                                TextButton(onClick = { vm.addLayer(emoji, 2.2f, 0f) }, contentPadding = PaddingValues(2.dp)) {
                                    Text(emoji, fontSize = 24.sp)
                                }
                            }
                        }
                    }
                }
                Tool.Transition -> TransitionPanel(vm, c)
                Tool.Keyframes -> KeyframePanel(vm, c, pos, kfSel, onKfSel)
                else -> {}
            }
        }
    }
}

@Composable
private fun TransitionPanel(vm: EditorViewModel, c: Clip) {
    val activeMs = if (c.transitionMs > 0L) c.transitionMs else 500L
    Text("Transition into next clip", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TransitionType.values().forEach { tr ->
            FilterChip(
                selected = c.transitionType == tr,
                onClick = { vm.setTransition(tr, if (tr == TransitionType.None) 0L else activeMs) },
                label = { Text(tr.label) }
            )
        }
    }
    if (c.transitionType != TransitionType.None) {
        Slide("Duration", activeMs.toFloat(), 150f..1500f, "$activeMs ms") { v ->
            vm.setTransition(c.transitionType, (v / 50f).toLong() * 50L)
        }
    }
}

@Composable
private fun KeyframePanel(vm: EditorViewModel, c: Clip, pos: Long, sel: Int, onSel: (Int) -> Unit) {
    val frac = if (c.isImage) 0f else (pos.toFloat() / c.trimmedMs.coerceAtLeast(1)).coerceIn(0f, 1f)
    val secs = c.outputMs / 1000f
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { vm.addKeyframe(frac); onSel(c.keyframes.size) }) { Text("+ Keyframe") }
        AssistChip(onClick = { vm.copyClipKeyframes() }, enabled = c.keyframes.isNotEmpty(), label = { Text("Copy KFs") })
        AssistChip(onClick = { vm.pasteClipKeyframes(); onSel(0) }, enabled = vm.copiedKeyframes.isNotEmpty(), label = { Text("Paste KFs") })
        AssistChip(onClick = { vm.reverseKeyframes(); onSel(0) }, enabled = c.keyframes.size >= 2, label = { Text("Reverse") })
        OutlinedButton(onClick = { vm.clearKeyframes(); onSel(0) }, enabled = c.keyframes.isNotEmpty()) { Text("Clear") }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Pop in", "Slide in", "Spin in", "Slow zoom").forEachIndexed { i, n ->
            AssistChip(onClick = { vm.applyKfPreset(i); onSel(0) }, label = { Text(n) })
        }
    }
    if (c.keyframes.isEmpty()) return
    val idx = sel.coerceIn(0, c.keyframes.lastIndex)
    val k = c.keyframes[idx]
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        c.keyframes.forEachIndexed { i, kf ->
            FilterChip(
                selected = i == idx,
                onClick = { onSel(i); if (!c.isImage) vm.scrubTo(c, (kf.t * c.trimmedMs).toLong()) },
                label = { Text(String.format(Locale.US, "%.1fs", kf.t * secs)) }
            )
        }
    }
    Slide("Time", k.t, 0f..1f, String.format(Locale.US, "%.1fs", k.t * secs)) { v -> vm.updateKeyframe(idx) { it.copy(t = v) } }
    Slide("Position X", k.x, -1.5f..1.5f, f2(k.x)) { v -> vm.updateKeyframe(idx) { it.copy(x = v) } }
    Slide("Position Y", k.y, -1.5f..1.5f, f2(k.y)) { v -> vm.updateKeyframe(idx) { it.copy(y = v) } }
    Slide("Scale", k.scale, 0.1f..3f, String.format(Locale.US, "%.2fx", k.scale)) { v -> vm.updateKeyframe(idx) { it.copy(scale = v) } }
    Slide("Rotation", k.rotation, -180f..180f, "${k.rotation.toInt()}°") { v -> vm.updateKeyframe(idx) { it.copy(rotation = v) } }
    Slide("Opacity", k.opacity, 0f..1f, "${(k.opacity * 100).toInt()}%") { v -> vm.updateKeyframe(idx) { it.copy(opacity = v) } }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Ease.values().forEach { e ->
            FilterChip(selected = k.ease == e, onClick = { vm.updateKeyframe(idx) { it.copy(ease = e) } }, label = { Text(e.label) })
        }
        AssistChip(onClick = { vm.duplicateKeyframe(idx) }, label = { Text("Duplicate") })
        OutlinedButton(onClick = { vm.deleteKeyframe(idx); onSel(0) }) { Text("Delete") }
    }
    if (k.ease == Ease.Bezier) {
        Spacer(Modifier.height(6.dp))
        BezierCurvePreview(k.cx1, k.cy1, k.cx2, k.cy2)
        Slide("Curve P1 X", k.cx1, 0f..1f, f2(k.cx1)) { v -> vm.updateKeyframe(idx) { it.copy(cx1 = v) } }
        Slide("Curve P1 Y", k.cy1, -0.5f..1.5f, f2(k.cy1)) { v -> vm.updateKeyframe(idx) { it.copy(cy1 = v) } }
        Slide("Curve P2 X", k.cx2, 0f..1f, f2(k.cx2)) { v -> vm.updateKeyframe(idx) { it.copy(cx2 = v) } }
        Slide("Curve P2 Y", k.cy2, -0.5f..1.5f, f2(k.cy2)) { v -> vm.updateKeyframe(idx) { it.copy(cy2 = v) } }
    }
}

@Composable
private fun ExportStatusDialog(vm: EditorViewModel) {
    val ctx = LocalContext.current
    when (val s = vm.export) {
        is ExportState.Idle -> {}
        is ExportState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Exporting MP4") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    Text(s.statusLabel, style = MaterialTheme.typography.bodyMedium)
                    Text("Background foreground service is active — you can safely switch apps.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.cancelExport() }, modifier = Modifier.testTag("cancel_export_button")) { Text("Cancel Export", color = StudioDanger) }
            }
        )
        is ExportState.Done -> AlertDialog(
            onDismissRequest = { vm.dismissExport() },
            title = { Text("Export Verified & Saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Saved to Movies/VideoEditor.")
                    s.validation?.let { v ->
                        Text(v.summary, style = MaterialTheme.typography.labelSmall, color = StudioAudioEmerald)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val i = Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, s.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(i, "Share exported video"))
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { vm.dismissExport() }) { Text("Close") } }
        )
        is ExportState.Failed -> AlertDialog(
            onDismissRequest = { vm.dismissExport() },
            title = { Text("Export Failed") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = { vm.dismissExport(); vm.startExport() }) { Text("Retry") } },
            dismissButton = { TextButton(onClick = { vm.dismissExport() }) { Text("Close") } }
        )
    }
}
