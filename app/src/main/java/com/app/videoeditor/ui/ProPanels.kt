package com.app.videoeditor.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.app.videoeditor.Aspect
import com.app.videoeditor.CanvasBackground
import com.app.videoeditor.CanvasBackgroundMode
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.MediaItemType
import com.app.videoeditor.MediaLibraryStore
import com.app.videoeditor.MissingMediaRef
import com.app.videoeditor.ProjectInfo
import com.app.videoeditor.ProjectTemplate
import com.app.videoeditor.VideoCodec
import com.app.videoeditor.canLosslessTransmux
import com.app.videoeditor.estimateExportBytes
import com.app.videoeditor.evalCubicBezier
import com.app.videoeditor.fmt
import com.app.videoeditor.ui.theme.StudioAccentAmber
import com.app.videoeditor.ui.theme.StudioAudioEmerald
import com.app.videoeditor.ui.theme.StudioBorder
import com.app.videoeditor.ui.theme.StudioDanger
import com.app.videoeditor.ui.theme.StudioPipCoral
import com.app.videoeditor.ui.theme.StudioPrimary
import com.app.videoeditor.ui.theme.StudioSurfaceElevated
import com.app.videoeditor.ui.theme.StudioTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val canvasPalette = listOf(
    0xFF000000.toInt(),
    0xFF101836.toInt(),
    0xFF28122B.toInt(),
    0xFF0D2B24.toInt(),
    0xFF2B2112.toInt(),
    0xFFF4F6FA.toInt(),
    0xFF5B8CFF.toInt(),
    0xFFE84C88.toInt()
)

@Composable
fun ProColorGradePanel(vm: EditorViewModel, c: Clip) {
    val id = c.id
    var showSavePreset by remember { mutableStateOf(false) }
    var presetName by remember { mutableStateOf("") }
    var gradeTab by remember { mutableIntStateOf(0) }

    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(
            selected = vm.bypassGrading,
            onClick = { vm.bypassGrading = !vm.bypassGrading },
            leadingIcon = { Icon(Icons.Rounded.Compare, null, Modifier.size(14.dp)) },
            label = { Text(if (vm.bypassGrading) "Original (Bypassed)" else "Compare Orig") }
        )
        AssistChip(
            onClick = { presetName = "Look ${vm.customPresets.size + 1}"; showSavePreset = true },
            label = { Text("Save Preset") },
            modifier = Modifier.testTag("save_custom_preset_button")
        )
        AssistChip(
            onClick = { vm.copySelectedAttributes() },
            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(14.dp)) },
            label = { Text("Copy Grade") }
        )
        AssistChip(
            onClick = { vm.pasteAttributesToSelected() },
            enabled = vm.copiedAttributes != null,
            leadingIcon = { Icon(Icons.Rounded.ContentPaste, null, Modifier.size(14.dp)) },
            label = { Text("Paste Grade") }
        )
        OutlinedButton(onClick = {
            vm.update(id) {
                it.copy(
                    brightness = 0f, contrast = 0f, saturation = 0f, warmth = 0f, hue = 0f,
                    exposure = 0f, highlights = 0f, shadows = 0f, whites = 0f, blacks = 0f,
                    vibrance = 0f, tint = 0f, gamma = 1f, grain = 0f, colorFade = 0f,
                    redGain = 1f, greenGain = 1f, blueGain = 1f,
                    shadowTintWarmth = 0f, highlightTintWarmth = 0f
                )
            }
        }) { Text("Reset All") }
    }

    Spacer(Modifier.height(6.dp))
    StudioSegmentedTabs(
        tabs = listOf("Tone", "Color", "RGB & Split", "Looks"),
        selectedIndex = gradeTab,
        onSelect = { gradeTab = it },
        tagPrefix = "grade_tab"
    )
    Spacer(Modifier.height(6.dp))

    when (gradeTab) {
        0 -> {
            Slide("Exposure", c.exposure, -1f..1f, f2(c.exposure), defaultValue = 0f) { v -> vm.update(id) { it.copy(exposure = v) } }
            Slide("Brightness", c.brightness, -0.5f..0.5f, f2(c.brightness), defaultValue = 0f) { v -> vm.update(id) { it.copy(brightness = v) } }
            Slide("Contrast", c.contrast, -0.5f..0.5f, f2(c.contrast), defaultValue = 0f) { v -> vm.update(id) { it.copy(contrast = v) } }
            Slide("Highlights", c.highlights, -1f..1f, f2(c.highlights), defaultValue = 0f) { v -> vm.update(id) { it.copy(highlights = v) } }
            Slide("Shadows", c.shadows, -1f..1f, f2(c.shadows), defaultValue = 0f) { v -> vm.update(id) { it.copy(shadows = v) } }
            Slide("Whites", c.whites, -1f..1f, f2(c.whites), defaultValue = 0f) { v -> vm.update(id) { it.copy(whites = v) } }
            Slide("Blacks", c.blacks, -1f..1f, f2(c.blacks), defaultValue = 0f) { v -> vm.update(id) { it.copy(blacks = v) } }
            Slide("Gamma", c.gamma, 0.5f..2.0f, f2(c.gamma), defaultValue = 1f) { v -> vm.update(id) { it.copy(gamma = v) } }
        }
        1 -> {
            Slide("Saturation", c.saturation, -1f..1f, f2(c.saturation), defaultValue = 0f) { v -> vm.update(id) { it.copy(saturation = v) } }
            Slide("Vibrance", c.vibrance, -1f..1f, f2(c.vibrance), defaultValue = 0f) { v -> vm.update(id) { it.copy(vibrance = v) } }
            Slide("Temperature", c.warmth, -1f..1f, f2(c.warmth), defaultValue = 0f) { v -> vm.update(id) { it.copy(warmth = v) } }
            Slide("Tint (G / M)", c.tint, -1f..1f, f2(c.tint), defaultValue = 0f) { v -> vm.update(id) { it.copy(tint = v) } }
            Slide("Hue Shift", c.hue, -0.5f..0.5f, f2(c.hue), defaultValue = 0f) { v -> vm.update(id) { it.copy(hue = v) } }
            Slide("Film Grain", c.grain, 0f..1f, "${(c.grain * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(grain = v) } }
            Slide("Faded Film", c.colorFade, 0f..1f, "${(c.colorFade * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(colorFade = v) } }
        }
        2 -> {
            Text("RGB Channel Gains", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
            Slide("Red Gain", c.redGain, 0.5f..1.5f, f2(c.redGain), defaultValue = 1f) { v -> vm.update(id) { it.copy(redGain = v) } }
            Slide("Green Gain", c.greenGain, 0.5f..1.5f, f2(c.greenGain), defaultValue = 1f) { v -> vm.update(id) { it.copy(greenGain = v) } }
            Slide("Blue Gain", c.blueGain, 0.5f..1.5f, f2(c.blueGain), defaultValue = 1f) { v -> vm.update(id) { it.copy(blueGain = v) } }
            Text("Split Toning (Teal ↔ Amber)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
            Slide("Shadow Tone", c.shadowTintWarmth, -1f..1f, f2(c.shadowTintWarmth), defaultValue = 0f) { v -> vm.update(id) { it.copy(shadowTintWarmth = v) } }
            Slide("Highlight Tone", c.highlightTintWarmth, -1f..1f, f2(c.highlightTintWarmth), defaultValue = 0f) { v -> vm.update(id) { it.copy(highlightTintWarmth = v) } }
        }
        else -> {
            if (vm.customPresets.isEmpty()) {
                Text(
                    "No saved custom looks yet. Dial in a color grade in Tone/Color/RGB and tap Save Preset above to reuse across projects.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
            } else {
                Text("My Saved Looks (${vm.customPresets.size})", style = MaterialTheme.typography.labelMedium, color = StudioAccentAmber)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    vm.customPresets.forEach { preset ->
                        AssistChip(
                            onClick = { vm.applyCustomPreset(preset) },
                            label = { Text(preset.name) },
                            trailingIcon = {
                                Text(
                                    "×",
                                    color = StudioDanger,
                                    modifier = Modifier.clickable { vm.deleteCustomPreset(preset.id) }.padding(horizontal = 4.dp)
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    if (showSavePreset) {
        AlertDialog(
            onDismissRequest = { showSavePreset = false },
            title = { Text("Save Custom Grade Preset") },
            text = {
                OutlinedTextField(
                    value = presetName,
                    onValueChange = { presetName = it },
                    label = { Text("Preset name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.saveCustomPreset(presetName); showSavePreset = false }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSavePreset = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun CanvasBackgroundAndExportPanel(vm: EditorViewModel) {
    val caps = vm.capabilities
    val canTransmux = if (vm.clips.isNotEmpty()) {
        val (w, h) = vm.outputSize()
        canLosslessTransmux(vm.clips, vm.pipClips, vm.audioTracks, vm.aspect, vm.fill, vm.fps, vm.canvasBackground) &&
            vm.clips.first().width == w && vm.clips.first().height == h
    } else false

    if (canTransmux) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(StudioAudioEmerald.copy(alpha = 0.16f))
                .border(0.8.dp, StudioAudioEmerald, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Rounded.Bolt, contentDescription = null, tint = StudioAudioEmerald, modifier = Modifier.size(16.dp))
            Text(
                "Fast Stream-Copy Ready — No heavy filters, clean trim will transmux rapidly.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White
            )
        }
        Spacer(Modifier.height(6.dp))
    }

    Text("Quick delivery presets", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AssistChip(onClick = { vm.applyPreset(0) }, label = { Text("9:16 Reels") })
        AssistChip(onClick = { vm.applyPreset(1) }, label = { Text("16:9 YouTube") })
        AssistChip(onClick = { vm.applyPreset(2) }, label = { Text("4:5 Social") })
        AssistChip(onClick = { vm.applyPreset(3) }, label = { Text("720p Compact") })
        AssistChip(onClick = { vm.applyPreset(4) }, label = { Text("2K 60fps Master") })
    }

    Text("Aspect ratio", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Aspect.values().forEach { a ->
            FilterChip(selected = vm.aspect == a, onClick = { vm.aspect = a }, label = { Text(a.label) })
        }
    }

    Text("Canvas Background Matte", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CanvasBackgroundMode.values().forEach { m ->
            FilterChip(
                selected = vm.canvasBackground.mode == m,
                onClick = { vm.canvasBackground = vm.canvasBackground.copy(mode = m) },
                label = { Text(m.label) }
            )
        }
    }
    if (vm.canvasBackground.mode != CanvasBackgroundMode.Black) {
        Text("Primary Color", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            canvasPalette.forEach { col ->
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(Color(col))
                        .border(BorderStroke(if (vm.canvasBackground.primaryColor == col) 2.5.dp else 1.dp, StudioPrimary), CircleShape)
                        .clickable { vm.canvasBackground = vm.canvasBackground.copy(primaryColor = col) }
                )
            }
        }
        if (vm.canvasBackground.mode == CanvasBackgroundMode.Gradient) {
            Text("Gradient End Color", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                canvasPalette.forEach { col ->
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(BorderStroke(if (vm.canvasBackground.secondaryColor == col) 2.5.dp else 1.dp, StudioAccentAmber), CircleShape)
                            .clickable { vm.canvasBackground = vm.canvasBackground.copy(secondaryColor = col) }
                    )
                }
            }
        }
    }

    Text("Resolution (device-verified)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        caps.supportedResolutions.forEach { q ->
            val label = when {
                q >= 2160 -> "4K (2160p)"
                q == 1440 -> "2K (1440p)"
                else -> "${q}p"
            }
            FilterChip(selected = vm.quality == q, onClick = { vm.quality = q }, label = { Text(label) })
        }
    }

    Text("Frame rate (device-verified)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = vm.fps == 0, onClick = { vm.fps = 0 }, label = { Text("Original") })
        caps.supportedFps.forEach { f ->
            FilterChip(selected = vm.fps == f, onClick = { vm.fps = f }, label = { Text("$f fps") })
        }
    }

    Text("Video codec", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = vm.videoCodec == VideoCodec.H264, onClick = { vm.videoCodec = VideoCodec.H264 }, label = { Text("H.264 (MP4)") })
        if (caps.supportsH265) {
            FilterChip(selected = vm.videoCodec == VideoCodec.H265, onClick = { vm.videoCodec = VideoCodec.H265 }, label = { Text("H.265 (HEVC)") })
        }
    }

    Text("Audio Bitrate (AAC)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(128, 192, 256, 320).forEach { kbps ->
            FilterChip(selected = vm.audioBitrateKbps == kbps, onClick = { vm.audioBitrateKbps = kbps }, label = { Text("$kbps kbps") })
        }
    }

    if (vm.clips.isNotEmpty()) {
        val (w, h) = vm.outputSize()
        val estMb = estimateExportBytes(vm.totalMs, vm.effectiveBitrateBps(w, h), vm.audioBitrateKbps) / (1024f * 1024f)
        Text(
            "Encoder: ${caps.primaryH264Encoder ?: "Default"} · Est. size: ~${String.format(Locale.US, "%.1f", estMb)} MB",
            style = MaterialTheme.typography.labelSmall,
            color = StudioAccentAmber
        )
    }

    Slide(
        label = "Custom bitrate (0 = preset)",
        value = vm.customBitrateMbps,
        range = 0f..50f,
        shown = if (vm.customBitrateMbps < 0.5f) "Auto preset" else String.format(Locale.US, "%.1f Mbps", vm.customBitrateMbps)
    ) { vm.customBitrateMbps = it }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Fill frame (crop) instead of matte", Modifier.weight(1f))
        Switch(checked = vm.fill, onCheckedChange = { vm.fill = it })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Safe-zone guides (Reels / Shorts)", Modifier.weight(1f))
        Switch(checked = vm.safeZone, onCheckedChange = { vm.safeZone = it })
    }

    if (vm.exportHistory.isNotEmpty()) {
        Text("Recent Exports (${vm.exportHistory.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
        vm.exportHistory.take(5).forEach { e ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(StudioSurfaceElevated)
                    .border(0.5.dp, StudioBorder, RoundedCornerShape(8.dp))
                    .padding(8.dp)
            ) {
                Text(e.projectName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(e.summary, style = MaterialTheme.typography.labelSmall, color = StudioAudioEmerald)
            }
        }
    }
}

@Composable
fun BezierCurvePreview(cx1: Float, cy1: Float, cx2: Float, cy2: Float) {
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(StudioSurfaceElevated)
            .border(0.8.dp, StudioBorder, RoundedCornerShape(8.dp))
            .padding(8.dp)
    ) {
        val path = Path()
        val steps = 32
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val y = evalCubicBezier(t, cx1, cy1, cx2, cy2)
            val px = t * size.width
            val py = size.height - (y.coerceIn(0f, 1.15f) * size.height * 0.85f) - size.height * 0.05f
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, StudioAccentAmber, style = Stroke(width = 4f))
        drawCircle(StudioPrimary, radius = 6f, center = Offset(cx1 * size.width, size.height * (1f - cy1 * 0.85f - 0.05f)))
        drawCircle(StudioPipCoral, radius = 6f, center = Offset(cx2 * size.width, size.height * (1f - cy2 * 0.85f - 0.05f)))
    }
}

@Composable
fun ProjectsProDialog(
    vm: EditorViewModel,
    onBackupExport: () -> Unit,
    onBackupImport: () -> Unit,
    onOpenMediaLibrary: () -> Unit,
    onDismiss: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) } // 0=Projects, 1=Templates
    var renameTarget by remember { mutableStateOf<ProjectInfo?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectInfo?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Studio Projects & Templates") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Projects (${vm.projects.size})") })
                    FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("Templates") })
                    AssistChip(onClick = { onDismiss(); onOpenMediaLibrary() }, label = { Text("Media Hub") })
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = onBackupExport,
                        leadingIcon = { Icon(Icons.Rounded.FileDownload, null, Modifier.size(14.dp)) },
                        label = { Text("Backup .vproj") }
                    )
                    AssistChip(
                        onClick = onBackupImport,
                        leadingIcon = { Icon(Icons.Rounded.FileUpload, null, Modifier.size(14.dp)) },
                        label = { Text("Restore .vproj") }
                    )
                }

                if (tab == 0) {
                    vm.projects.forEach { p ->
                        val thumb by produceState<Bitmap?>(null, p.id, p.updated) {
                            value = withContext(Dispatchers.IO) { vm.projectThumb(p.id) }
                        }
                        var menu by remember { mutableStateOf(false) }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { vm.openProject(p.id); onDismiss() }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(56.dp, 40.dp).clip(RoundedCornerShape(6.dp)).background(StudioSurfaceElevated)) {
                                thumb?.let { Image(it.asImageBitmap(), contentDescription = p.name, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name + if (p.id == vm.projectId) " • Active" else "", maxLines = 1, fontWeight = if (p.id == vm.projectId) FontWeight.Bold else FontWeight.Normal)
                                Text("${p.clipCount} clips · ${fmt(p.durationMs)}", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
                            }
                            Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(Icons.Rounded.MoreVert, contentDescription = "Project options")
                                }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renameTarget = p })
                                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; vm.duplicateProject(p.id) })
                                    DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; deleteTarget = p })
                                }
                            }
                        }
                    }
                } else {
                    ProjectTemplate.values().forEach { tpl ->
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(StudioSurfaceElevated)
                                .border(0.8.dp, StudioBorder, RoundedCornerShape(10.dp))
                                .clickable { vm.applyProjectTemplate(tpl); onDismiss() }
                                .padding(10.dp)
                        ) {
                            Text(tpl.title, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(tpl.subtitle, style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { vm.newProject(); onDismiss() }) { Text("+ New Project") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )

    renameTarget?.let { p ->
        var text by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Project") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.renameProject(p.id, text); renameTarget = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } }
        )
    }
    deleteTarget?.let { p ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete Project?") },
            text = { Text("“${p.name}” will be removed. Original media files remain untouched.") },
            confirmButton = { TextButton(onClick = { vm.deleteProject(p.id); deleteTarget = null }) { Text("Delete", color = StudioDanger) } },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun MediaLibraryDialog(vm: EditorViewModel, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<MediaItemType?>(null) }
    var favsOnly by remember { mutableStateOf(false) }
    val filtered = MediaLibraryStore.filterEntries(vm.mediaLibrary, query, typeFilter, favsOnly)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Project Media Hub (${vm.mediaLibrary.size})") },
        text = {
            Column(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search imported clips & audio") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("media_library_search")
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = typeFilter == null && !favsOnly, onClick = { typeFilter = null; favsOnly = false }, label = { Text("All") })
                    FilterChip(selected = favsOnly, onClick = { favsOnly = !favsOnly }, label = { Text("Favorites") })
                    MediaItemType.values().forEach { t ->
                        FilterChip(selected = typeFilter == t, onClick = { typeFilter = if (typeFilter == t) null else t }, label = { Text(t.label) })
                    }
                }
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (filtered.isEmpty()) {
                        Text("No matching imported media yet.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
                    } else {
                        filtered.forEach { e ->
                            val uri = Uri.parse(e.uriString)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StudioSurfaceElevated)
                                    .border(0.6.dp, StudioBorder, RoundedCornerShape(8.dp))
                                    .padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(e.label, maxLines = 1, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${e.type.label}" + if (e.durationMs > 0) " · ${fmt(e.durationMs)}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = StudioTextSecondary
                                    )
                                }
                                IconButton(onClick = { vm.toggleMediaFavorite(e.uriString) }) {
                                    Icon(
                                        if (e.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                        contentDescription = "Favorite",
                                        tint = if (e.isFavorite) StudioAccentAmber else StudioTextSecondary
                                    )
                                }
                                when (e.type) {
                                    MediaItemType.Audio -> TextButton(onClick = { vm.addAudio(uri); onDismiss() }) { Text("+ Audio") }
                                    else -> {
                                        TextButton(onClick = { vm.addUris(listOf(uri)); onDismiss() }) { Text("+ Main") }
                                        TextButton(onClick = { vm.addPipUris(listOf(uri)); onDismiss() }) { Text("+ PiP") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun MissingMediaDialog(
    vm: EditorViewModel,
    onRelink: (MissingMediaRef) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.BrokenImage, contentDescription = null, tint = StudioPipCoral)
                Text("Missing Media (${vm.missingMediaRefs.size})")
            }
        },
        text = {
            Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Some source media URIs moved or lost permission. Relink files to keep all trims, effects, and keyframes intact.",
                    style = MaterialTheme.typography.bodySmall,
                    color = StudioTextSecondary
                )
                vm.missingMediaRefs.forEach { ref ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(StudioSurfaceElevated)
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("[${ref.kind}] ${ref.label}", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(ref.uriString.take(40), fontSize = 10.sp, color = StudioTextSecondary, maxLines = 1)
                        }
                        Button(onClick = { onRelink(ref) }) { Text("Relink") }
                        TextButton(onClick = { vm.dismissMissingMedia(ref.itemId) }) { Text("Skip") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
