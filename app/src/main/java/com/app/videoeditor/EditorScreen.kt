@file:OptIn(androidx.media3.common.util.UnstableApi::class, ExperimentalMaterial3Api::class)

package com.app.videoeditor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
private fun toolAccentColor(tool: Tool): Color {
    val colors = LocalStudioColors.current
    return when (tool) {
        Tool.Pip -> colors.pipTrack
        Tool.Audio, Tool.Volume -> colors.audioTrack
        Tool.Text, Tool.Stickers -> colors.textTrack
        Tool.Keyframes, Tool.Effects, Tool.SmartAi -> colors.keyframeAccent
        Tool.Adjust, Tool.Filters, Tool.Canvas -> colors.tallyAccent
        else -> colors.videoTrack
    }
}

@Composable
fun EditorScreen(vm: EditorViewModel) {
    val colors = LocalStudioColors.current
    val ctx = LocalContext.current
    val haptic = LocalHapticFeedback.current
    var tool by remember { mutableStateOf<Tool?>(null) }
    var activeCategory by remember { mutableStateOf<DockCategory?>(null) }
    var inspectorDetent by remember { mutableStateOf(InspectorDetent.Standard) }
    var dpPerSec by remember { mutableFloatStateOf(44f) }
    var showProjects by remember { mutableStateOf(false) }
    var showMediaHub by remember { mutableStateOf(false) }
    var showMissingDialog by remember { mutableStateOf(false) }
    var multiSelectMode by remember { mutableStateOf(false) }
    var pendingRelink by remember { mutableStateOf<MissingMediaRef?>(null) }
    var kfSel by remember { mutableIntStateOf(0) }
    val clip = vm.selected
    val view = LocalView.current

    BackHandler(
        enabled = tool != null || activeCategory != null || showProjects || showMediaHub || showMissingDialog || multiSelectMode
    ) {
        when {
            showMissingDialog -> showMissingDialog = false
            showMediaHub -> showMediaHub = false
            showProjects -> showProjects = false
            multiSelectMode -> { multiSelectMode = false; vm.clearMultiSelection() }
            tool != null -> tool = null
            activeCategory != null -> activeCategory = null
        }
    }

    // Zero-idle-storm playback clock loop: ticks ONLY while actively playing.
    // While paused, 0 ticks/sec fire and EditorScreen performs 0 idle recompositions.
    val isPlaying = vm.playbackClock.isPlaying
    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            vm.syncPlaybackClock()
            return@LaunchedEffect
        }
        while (true) {
            if (vm.isPhotoPlaying) {
                // Photo playback ticker in EditorViewModel drives smooth 30fps clock, PiP & multi-audio sync
                delay(48)
                if (!vm.isPlaybackActive) break
                continue
            }
            val posNow = vm.player.currentPosition.coerceAtLeast(0L)
            val projNow = if (vm.previewAll) vm.projectPositionMs() else vm.currentProjectCursorMs()
            val playingNow = vm.isPlaybackActive
            vm.playbackClock.update(posNow, projNow, playingNow)
            vm.syncPipPlayback(projNow, playingNow)
            vm.syncAudioPreview(projNow, playingNow)
            if (!playingNow) break
            delay(48)
        }
    }

    LaunchedEffect(vm.export, isPlaying) {
        view.keepScreenOn = vm.export is ExportState.Running || isPlaying
    }

    // Apply clip preview & paused scrub keyframe evaluation (and live animations/transitions during playback)
    LaunchedEffect(clip, vm.bypassGrading) {
        if (clip != null) {
            delay(60)
            val posMs = vm.playbackClock.positionMs
            val frac = if (clip.keyframes.isNotEmpty() && !vm.playbackClock.isPlaying && !clip.isImage)
                (posMs.toFloat() / clip.trimmedMs.coerceAtLeast(1)).coerceIn(0f, 1f) else -1f
            vm.applyPreview(clip, frac, liveAnimate = vm.isPlaybackActive)
        }
    }
    LaunchedEffect(clip?.id, clip?.keyframes, isPlaying) {
        if (clip != null && clip.keyframes.isNotEmpty() && !isPlaying && !clip.isImage) {
            snapshotFlow { vm.playbackClock.positionMs / 80L }.collect {
                val posMs = vm.playbackClock.positionMs
                val frac = (posMs.toFloat() / clip.trimmedMs.coerceAtLeast(1)).coerceIn(0f, 1f)
                vm.applyPreview(clip, frac, liveAnimate = false)
            }
        }
    }
    LaunchedEffect(vm.pipClips, vm.selectedPip) {
        vm.applyPipPreview(vm.selectedPip)
    }
    LaunchedEffect(vm.audioTracks) {
        vm.syncAudioPreview(vm.currentProjectCursorMs(), vm.isPlaybackActive)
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
            .background(colors.bg)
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
        val availableHeight = maxHeight

        Column(Modifier.fillMaxSize()) {
            // ---------- Top Obsidian Studio Bar ----------
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.chrome)
                    .border(0.6.dp, colors.border)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { showProjects = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .testTag("projects_header_button"),
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(vm.projectName, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1)
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Open projects", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        if (vm.clips.isEmpty()) "Tap to switch projects or templates"
                        else "${vm.clips.size} clips · ${fmt(vm.totalMs)} · ${vm.quality}p · ${vm.videoCodec.label.substringBefore(' ')}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1
                    )
                }
                if (vm.missingMediaRefs.isNotEmpty()) {
                    IconButton(
                        onClick = { showMissingDialog = true },
                        modifier = Modifier.testTag("missing_media_alert_button")
                    ) {
                        Icon(Icons.Rounded.BrokenImage, contentDescription = "Relink missing media", tint = colors.danger)
                    }
                }
                IconButton(
                    onClick = { showMediaHub = true },
                    modifier = Modifier.testTag("media_hub_button")
                ) {
                    Icon(Icons.Rounded.PermMedia, contentDescription = "Media hub", tint = colors.textSecondary)
                }
                IconButton(
                    onClick = { vm.rippleEditEnabled = !vm.rippleEditEnabled },
                    modifier = Modifier.testTag("ripple_edit_toggle")
                ) {
                    Icon(
                        Icons.Rounded.LinearScale,
                        contentDescription = if (vm.rippleEditEnabled) "Ripple edit enabled" else "Ripple edit disabled",
                        tint = if (vm.rippleEditEnabled) colors.audioTrack else colors.textSecondary
                    )
                }
                IconButton(
                    onClick = { vm.magneticSnap = !vm.magneticSnap },
                    modifier = Modifier.testTag("magnetic_snap_toggle")
                ) {
                    Icon(
                        Icons.Rounded.AutoFixNormal,
                        contentDescription = if (vm.magneticSnap) "Magnetic snap enabled" else "Magnetic snap disabled",
                        tint = if (vm.magneticSnap) colors.keyframeAccent else colors.textSecondary
                    )
                }
                Button(
                    onClick = { requestExport() },
                    enabled = vm.clips.isNotEmpty(),
                    shape = RoundedCornerShape(18.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .testTag("export_button")
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Export")
                }
            }

            // ---------- Preview Stage + Canonical Tablet Docked Right Inspector ----------
            if (isWideTablet && tool != null) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        PreviewCanvas(
                            vm = vm,
                            clip = clip,
                            modifier = Modifier.weight(1f),
                            onAddMedia = { addMedia() },
                            onSelectPip = { pid ->
                                vm.selectedPipId = pid
                                vm.pipClips.firstOrNull { it.id == pid }?.let { vm.applyPipPreview(it) }
                                tool = Tool.Pip
                            },
                            onSelectCaption = { lid ->
                                vm.selectedLayerId = lid
                                tool = Tool.Text
                            }
                        )
                        TransportScrubBar(
                            vm = vm,
                            clip = clip,
                            dpPerSec = dpPerSec,
                            onZoomChange = { dpPerSec = it }
                        )
                    }
                    Column(
                        Modifier
                            .width(360.dp)
                            .fillMaxHeight()
                            .background(colors.chrome)
                            .border(0.8.dp, colors.border)
                            .testTag("tablet_inspector_rail")
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(colors.panel)
                                .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(tool!!.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                            TextButton(onClick = { tool = null }, modifier = Modifier.testTag("close_tool_panel_button")) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.tallyAccent)
                                Spacer(Modifier.width(4.dp))
                                Text("Done", color = colors.tallyAccent)
                            }
                        }
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            ActiveToolPanel(
                                vm = vm, tool = tool!!, clip = clip, kfSel = kfSel,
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
                    modifier = Modifier.weight(1f),
                    onAddMedia = { addMedia() },
                    onSelectPip = { pid ->
                        vm.selectedPipId = pid
                        vm.pipClips.firstOrNull { it.id == pid }?.let { vm.applyPipPreview(it) }
                        tool = Tool.Pip
                    },
                    onSelectCaption = { lid ->
                        vm.selectedLayerId = lid
                        tool = Tool.Text
                    }
                )
                TransportScrubBar(
                    vm = vm,
                    clip = clip,
                    dpPerSec = dpPerSec,
                    onZoomChange = { dpPerSec = it }
                )
            }

            // ---------- Animated Batch Multi-Select Action Bar ----------
            AnimatedVisibility(
                visible = multiSelectMode || vm.multiSelectedIds.isNotEmpty(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(colors.panel)
                        .border(0.6.dp, colors.tallyAccent.copy(alpha = 0.6f))
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${vm.multiSelectedIds.size} selected",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.tallyAccent,
                        fontWeight = FontWeight.Bold
                    )
                    AssistChip(onClick = { vm.batchMuteSelected(true) }, label = { Text("Mute") })
                    AssistChip(onClick = { vm.batchMuteSelected(false) }, label = { Text("Unmute") })
                    AssistChip(onClick = { vm.batchApplyFilter(Filter.Cinema) }, label = { Text("Cinema") })
                    if (vm.copiedAttributes != null) {
                        AssistChip(onClick = { vm.pasteAttributesToSelected() }, label = { Text("Paste Grade") })
                    }
                    AssistChip(onClick = { vm.batchDeleteSelected() }, label = { Text("Delete", color = colors.danger) })
                    TextButton(onClick = { multiSelectMode = false; vm.clearMultiSelection() }) { Text("Done") }
                }
            }

            // ---------- Multi-track Magnetic Timeline (with Pinch-to-Zoom) ----------
            TimelineView(
                vm = vm,
                dpPerSec = dpPerSec,
                onZoomChange = { dpPerSec = it },
                multiSelectMode = multiSelectMode,
                tick = { tick() },
                onAdd = { addMedia() },
                onAddPip = { addPipMedia() },
                openTool = { tool = it }
            )

            // ---------- Bottom: 2-Tier Command Dock or Animated 3-Detent Phone Inspector ----------
            AnimatedContent(
                targetState = if (isWideTablet) null else tool,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "bottomWorkspaceSwitch"
            ) { activePhoneTool ->
                if (activePhoneTool == null) {
                    TwoTierCommandDock(
                        vm = vm,
                        clip = clip,
                        activeCategory = activeCategory,
                        multiSelectMode = multiSelectMode,
                        onSelectCategory = { activeCategory = it },
                        onToggleMultiSelect = { tick(); multiSelectMode = !multiSelectMode; if (!multiSelectMode) vm.clearMultiSelection() },
                        onReplaceClip = { replaceClipLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                        openTool = { tick(); tool = it },
                        addMedia = { tick(); addMedia() },
                        addPipMedia = { tick(); addPipMedia() },
                        tick = { tick() }
                    )
                } else {
                    ResizableInspectorSheet(
                        title = activePhoneTool.title,
                        accentColor = toolAccentColor(activePhoneTool),
                        detent = inspectorDetent,
                        onDetentChange = { inspectorDetent = it },
                        onClose = { tool = null },
                        maxAvailableHeight = availableHeight
                    ) {
                        ActiveToolPanel(
                            vm = vm,
                            tool = activePhoneTool,
                            clip = clip,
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

/**
 * Isolated leaf transport bar: reads [EditorViewModel.playbackClock] locally so playback ticks
 * only recompose this narrow strip rather than the entire editor tree.
 */
@Composable
private fun TransportScrubBar(
    vm: EditorViewModel,
    clip: Clip?,
    dpPerSec: Float,
    onZoomChange: (Float) -> Unit
) {
    val colors = LocalStudioColors.current
    val pos = vm.playbackClock.positionMs
    val projPos = vm.playbackClock.projectPositionMs
    val playing = vm.playbackClock.isPlaying
    val totalAll = vm.playlistTotalMs().coerceAtLeast(1)

    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.chrome)
            .border(0.5.dp, colors.border)
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = { vm.togglePlay() },
            enabled = vm.previewAll || clip != null,
            modifier = Modifier.testTag("play_pause_button")
        ) {
            Icon(
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (playing) "Pause" else "Play",
                tint = colors.textPrimary
            )
        }
        IconButton(
            onClick = { vm.playAll() },
            enabled = vm.clips.isNotEmpty(),
            modifier = Modifier.testTag("play_all_button")
        ) {
            Icon(Icons.Rounded.SkipNext, contentDescription = "Play full timeline", tint = colors.tallyAccent)
        }
        if (vm.previewAll) {
            Slider(
                value = projPos.coerceIn(0, totalAll).toFloat() / totalAll,
                onValueChange = { vm.seekProject((it * totalAll).toLong()) },
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = colors.tallyAccent, activeTrackColor = colors.tallyAccent)
            )
        } else if (clip != null) {
            val dur = (if (clip.isImage) clip.outputMs else clip.trimmedMs).coerceAtLeast(1)
            Slider(
                value = pos.coerceIn(0, dur).toFloat() / dur,
                onValueChange = { vm.scrubTo(clip, (it * dur).toLong()) },
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = colors.tallyAccent, activeTrackColor = colors.tallyAccent)
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        IconButton(onClick = { onZoomChange((dpPerSec / 1.35f).coerceAtLeast(16f)) }) {
            Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out timeline", tint = colors.textSecondary)
        }
        IconButton(onClick = { onZoomChange((dpPerSec * 1.35f).coerceAtMost(220f)) }) {
            Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in timeline", tint = colors.textSecondary)
        }
        IconButton(onClick = { vm.undo() }, enabled = vm.undoCount > 0, modifier = Modifier.testTag("undo_button")) {
            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo")
        }
        IconButton(onClick = { vm.redo() }, enabled = vm.redoCount > 0, modifier = Modifier.testTag("redo_button")) {
            Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo")
        }
    }
}

@Composable
private fun ActiveToolPanel(
    vm: EditorViewModel,
    tool: Tool,
    clip: Clip?,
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
    val colors = LocalStudioColors.current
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
                    Slide("Playback speed", c.speed, 0.25f..4f, String.format(Locale.US, "%.2fx", c.speed), defaultValue = 1f) { v ->
                        vm.update(id) { it.copy(speed = (v * 20).toInt() / 20f) }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.5f, 1f, 1.5f, 2f, 3f).forEach { s ->
                            FilterChip(selected = c.speed == s, onClick = { vm.update(id) { it.copy(speed = s) } }, label = { Text("${s}x") })
                        }
                    }
                    Text("Speed ramps (splits clip into 3 ramped segments)", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = { vm.speedRamp(0) }, label = { Text("Slow-mo middle") })
                        AssistChip(onClick = { vm.speedRamp(1) }, label = { Text("Hero ramp") })
                        AssistChip(onClick = { vm.speedRamp(2) }, label = { Text("Fast rush") })
                    }
                    Text("Reverse & Slip Source Window", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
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
                    Slide("Volume", c.volume, 0f..2f, "${(c.volume * 100).toInt()}%", defaultValue = 1f) { v ->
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
                    Slide("Fade in", c.fadeInMs.toFloat(), 0f..3000f, "${c.fadeInMs} ms", defaultValue = 0f) { v ->
                        vm.update(id) { it.copy(fadeInMs = (v / 50).toLong() * 50) }
                    }
                    Slide("Fade out", c.fadeOutMs.toFloat(), 0f..3000f, "${c.fadeOutMs} ms", defaultValue = 0f) { v ->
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
                    Slide("Left", c.cropL, 0f..0.4f, "${(c.cropL * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(cropL = v) } }
                    Slide("Right", c.cropR, 0f..0.4f, "${(c.cropR * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(cropR = v) } }
                    Slide("Top", c.cropT, 0f..0.4f, "${(c.cropT * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(cropT = v) } }
                    Slide("Bottom", c.cropB, 0f..0.4f, "${(c.cropB * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(cropB = v) } }
                }
                Tool.Transform -> {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.update(id) { it.copy(rotation = (it.rotation + 90) % 360) } }) { Text("Rotate 90°") }
                        FilterChip(selected = c.flipH, onClick = { vm.update(id) { it.copy(flipH = !it.flipH) } }, label = { Text("Flip H") })
                        FilterChip(selected = c.flipV, onClick = { vm.update(id) { it.copy(flipV = !it.flipV) } }, label = { Text("Flip V") })
                    }
                    Slide("Zoom", c.zoom, 1f..3f, String.format(Locale.US, "%.2fx", c.zoom), defaultValue = 1f) { v -> vm.update(id) { it.copy(zoom = v) } }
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
                Tool.Keyframes -> KeyframePanel(vm, c, kfSel, onKfSel)
                else -> {}
            }
        }
    }
}

@Composable
private fun TransitionPanel(vm: EditorViewModel, c: Clip) {
    val colors = LocalStudioColors.current
    val activeMs = if (c.transitionMs > 0L) c.transitionMs else 500L
    Text("Transition into next clip", style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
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
        Slide("Duration", activeMs.toFloat(), 150f..1500f, "$activeMs ms", defaultValue = 500f) { v ->
            vm.setTransition(c.transitionType, (v / 50f).toLong() * 50L)
        }
    }
}

@Composable
private fun KeyframePanel(vm: EditorViewModel, c: Clip, sel: Int, onSel: (Int) -> Unit) {
    val pos = vm.playbackClock.positionMs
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
    Slide("Time", k.t, 0f..1f, String.format(Locale.US, "%.1fs", k.t * secs), defaultValue = 0f) { v -> vm.updateKeyframe(idx) { it.copy(t = v) } }
    Slide("Position X", k.x, -1.5f..1.5f, f2(k.x), defaultValue = 0f) { v -> vm.updateKeyframe(idx) { it.copy(x = v) } }
    Slide("Position Y", k.y, -1.5f..1.5f, f2(k.y), defaultValue = 0f) { v -> vm.updateKeyframe(idx) { it.copy(y = v) } }
    Slide("Scale", k.scale, 0.1f..3f, String.format(Locale.US, "%.2fx", k.scale), defaultValue = 1f) { v -> vm.updateKeyframe(idx) { it.copy(scale = v) } }
    Slide("Rotation", k.rotation, -180f..180f, "${k.rotation.toInt()}°", defaultValue = 0f) { v -> vm.updateKeyframe(idx) { it.copy(rotation = v) } }
    Slide("Opacity", k.opacity, 0f..1f, "${(k.opacity * 100).toInt()}%", defaultValue = 1f) { v -> vm.updateKeyframe(idx) { it.copy(opacity = v) } }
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
        Slide("Curve P1 X", k.cx1, 0f..1f, f2(k.cx1), defaultValue = 0.25f) { v -> vm.updateKeyframe(idx) { it.copy(cx1 = v) } }
        Slide("Curve P1 Y", k.cy1, -0.5f..1.5f, f2(k.cy1), defaultValue = 0.1f) { v -> vm.updateKeyframe(idx) { it.copy(cy1 = v) } }
        Slide("Curve P2 X", k.cx2, 0f..1f, f2(k.cx2), defaultValue = 0.25f) { v -> vm.updateKeyframe(idx) { it.copy(cx2 = v) } }
        Slide("Curve P2 Y", k.cy2, -0.5f..1.5f, f2(k.cy2), defaultValue = 1f) { v -> vm.updateKeyframe(idx) { it.copy(cy2 = v) } }
    }
}

@Composable
private fun ExportStatusDialog(vm: EditorViewModel) {
    val colors = LocalStudioColors.current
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
                    Text("Background foreground service is active — you can safely switch apps.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
            },
            confirmButton = {
                TextButton(onClick = { vm.cancelExport() }, modifier = Modifier.testTag("cancel_export_button")) { Text("Cancel Export", color = colors.danger) }
            }
        )
        is ExportState.Done -> AlertDialog(
            onDismissRequest = { vm.dismissExport() },
            title = { Text("Export Verified & Saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Saved to Movies/VideoEditor.")
                    s.validation?.let { v ->
                        Text(v.summary, style = MaterialTheme.typography.labelSmall, color = colors.audioTrack)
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
