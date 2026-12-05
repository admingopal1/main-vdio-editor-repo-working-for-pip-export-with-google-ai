package com.app.videoeditor.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.app.videoeditor.Aspect
import com.app.videoeditor.BlendModeType
import com.app.videoeditor.BuiltInSfx
import com.app.videoeditor.CaptionTemplate
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.FONT_LABELS
import com.app.videoeditor.MaskShape
import com.app.videoeditor.TextAnim
import com.app.videoeditor.TitlePreset
import com.app.videoeditor.fmt
import com.app.videoeditor.ui.theme.StudioAccentAmber
import com.app.videoeditor.ui.theme.StudioAudioEmerald
import com.app.videoeditor.ui.theme.StudioBorder
import com.app.videoeditor.ui.theme.StudioDanger
import com.app.videoeditor.ui.theme.StudioPipCoral
import com.app.videoeditor.ui.theme.StudioPrimary
import com.app.videoeditor.ui.theme.StudioSurfaceElevated
import com.app.videoeditor.ui.theme.StudioTextSecondary
import java.util.Locale

private val paletteColors = listOf(
    0xFFFFFFFF.toInt(), 0xFFFFE600.toInt(), 0xFFFF3B30.toInt(), 0xFF00E5FF.toInt(),
    0xFF34C759.toInt(), 0xFFFF2D95.toInt(), 0xFF5B8CFF.toInt(), 0xFF000000.toInt()
)

private val chromaColors = listOf(
    0xFF00FF00.toInt() to "Green",
    0xFF0044FF.toInt() to "Blue",
    0xFF000000.toInt() to "Black"
)

fun f2(v: Float) = String.format(Locale.US, "%.2f", v)

@Composable
fun Slide(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    shown: String,
    defaultValue: Float? = null,
    onChange: (Float) -> Unit
) {
    StudioPrecisionSlider(
        label = label,
        value = value,
        range = range,
        shown = shown,
        defaultValue = defaultValue,
        onChange = onChange
    )
}

// =====================================================================
// PiP Studio Panel (Multi-track PiP preview + export compositing)
// =====================================================================
@Composable
fun PipStudioPanel(
    vm: EditorViewModel,
    onPickPip: () -> Unit,
    onOpenKeyframeGraph: () -> Unit = {}
) {
    var kfSel by remember { mutableIntStateOf(0) }
    var pipTab by remember { mutableIntStateOf(0) }

    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(
            onClick = onPickPip,
            modifier = Modifier.testTag("pip_add_button")
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Add PiP")
        }
        vm.pipClips.sortedByDescending { it.zIndex }.forEach { p ->
            FilterChip(
                selected = p.id == vm.selectedPipId,
                onClick = { vm.selectedPipId = p.id; vm.applyPipPreview(p) },
                label = { Text("L${p.zIndex} ${p.label.take(10)}") }
            )
        }
    }

    val pip = vm.selectedPip
    if (pip == null) {
        Spacer(Modifier.height(6.dp))
        Text(
            "Add up to 6 PiP video or photo overlays. Drag, pinch-zoom & two-finger rotate directly on the canvas — PiP layers export with blend modes, chroma key, synced audio, borders, shadows & keyframes.",
            style = MaterialTheme.typography.bodySmall,
            color = StudioTextSecondary
        )
        return
    }
    val pid = pip.id
    val totalSec = (vm.totalMs / 1000f).coerceAtLeast(1f)
    val srcSec = (pip.durationMs / 1000f).coerceAtLeast(1f)

    Spacer(Modifier.height(6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!pip.isImage) {
            AssistChip(
                onClick = { vm.splitPipAtPlayhead() },
                label = { Text("Split PiP") },
                leadingIcon = { Icon(Icons.Rounded.ContentCut, null, Modifier.size(14.dp), tint = StudioPipCoral) },
                modifier = Modifier.testTag("pip_split_button")
            )
            AssistChip(
                onClick = { vm.extractAudioFromSelectedPip() },
                label = { Text("Extract Audio") },
                leadingIcon = { Icon(Icons.Rounded.Audiotrack, null, Modifier.size(14.dp), tint = StudioAudioEmerald) },
                modifier = Modifier.testTag("pip_extract_audio_button")
            )
        }
        AssistChip(onClick = { vm.reorderPipLayer(pid, true) }, label = { Text("Front") }, leadingIcon = { Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.size(16.dp)) })
        AssistChip(onClick = { vm.reorderPipLayer(pid, false) }, label = { Text("Back") }, leadingIcon = { Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(16.dp)) })
        AssistChip(onClick = { vm.duplicatePip(pid) }, label = { Text("Duplicate") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(14.dp)) })
        AssistChip(onClick = { vm.deletePip(pid) }, label = { Text("Delete") }, leadingIcon = { Icon(Icons.Rounded.Delete, null, Modifier.size(14.dp), tint = StudioDanger) })
    }

    Spacer(Modifier.height(6.dp))
    StudioSegmentedTabs(
        tabs = listOf("Layout & Trim", "Style & Key", "Audio & Motion"),
        selectedIndex = pipTab,
        onSelect = { pipTab = it },
        tagPrefix = "pip_tab"
    )
    Spacer(Modifier.height(6.dp))

    when (pipTab) {
        0 -> {
            Slide("Scale", pip.scale, 0.15f..1.0f, "${(pip.scale * 100).toInt()}%", defaultValue = 0.36f) { v -> vm.updatePip(pid) { it.copy(scale = v) } }
            Slide("Position X", pip.x, -0.9f..0.9f, f2(pip.x), defaultValue = 0f) { v -> vm.updatePip(pid) { it.copy(x = v) } }
            Slide("Position Y", pip.y, -0.9f..0.9f, f2(pip.y), defaultValue = 0f) { v -> vm.updatePip(pid) { it.copy(y = v) } }
            Slide("Rotation", pip.rotation, -180f..180f, "${pip.rotation.toInt()}°", defaultValue = 0f) { v -> vm.updatePip(pid) { it.copy(rotation = v) } }
            Slide("Opacity", pip.opacity, 0.05f..1f, "${(pip.opacity * 100).toInt()}%", defaultValue = 1f) { v -> vm.updatePip(pid) { it.copy(opacity = v) } }
            Slide("Start on timeline", pip.offsetMs / 1000f, 0f..totalSec, "${String.format(Locale.US, "%.1fs", pip.offsetMs / 1000f)}", defaultValue = 0f) { v ->
                vm.updatePip(pid) { it.copy(offsetMs = vm.snapTimelineMs((v * 1000f).toLong())) }
            }
            if (!pip.isImage) {
                Slide("Trim start", pip.startMs / 1000f, 0f..(srcSec - 0.5f).coerceAtLeast(0.5f), "${String.format(Locale.US, "%.1fs", pip.startMs / 1000f)}", defaultValue = 0f) { v ->
                    val ms = (v * 1000f).toLong()
                    vm.updatePip(pid) { it.copy(startMs = ms.coerceIn(0L, it.endMs - 300L)) }
                }
                Slide("Trim end", pip.endMs / 1000f, 0.5f..srcSec, "${String.format(Locale.US, "%.1fs", pip.endMs / 1000f)}", defaultValue = srcSec) { v ->
                    val ms = (v * 1000f).toLong()
                    vm.updatePip(pid) { it.copy(endMs = ms.coerceIn(it.startMs + 300L, it.durationMs)) }
                }
            }
        }
        1 -> {
            Slide("Rounded corners", pip.cornerRadius, 0f..0.45f, "${(pip.cornerRadius * 100).toInt()}%", defaultValue = 0.08f) { v -> vm.updatePip(pid) { it.copy(cornerRadius = v) } }
            Slide("Border width", pip.borderWidth, 0f..0.06f, "${(pip.borderWidth * 1000).toInt()}", defaultValue = 0.015f) { v -> vm.updatePip(pid) { it.copy(borderWidth = v) } }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                paletteColors.forEach { col ->
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(BorderStroke(if (pip.borderColor == col) 2.5.dp else 1.dp, if (pip.borderColor == col) StudioPipCoral else StudioBorder), CircleShape)
                            .clickable { vm.updatePip(pid) { it.copy(borderColor = col) } }
                    )
                }
            }
            Text("Blend Mode", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BlendModeType.values().forEach { bm ->
                    FilterChip(
                        selected = pip.blendMode == bm,
                        onClick = { vm.updatePip(pid) { it.copy(blendMode = bm) } },
                        label = { Text(bm.label) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PiP Track Visible", Modifier.weight(1f))
                Switch(checked = pip.visible, onCheckedChange = { v -> vm.updatePip(pid) { it.copy(visible = v) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Drop shadow", Modifier.weight(1f))
                Switch(checked = pip.shadowEnabled, onCheckedChange = { s -> vm.updatePip(pid) { it.copy(shadowEnabled = s) } })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PiP Chroma Key (Green/Blue Screen)", Modifier.weight(1f))
                Switch(checked = pip.chromaKeyEnabled, onCheckedChange = { ck -> vm.updatePip(pid) { it.copy(chromaKeyEnabled = ck) } })
            }
            if (pip.chromaKeyEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chromaColors.forEach { (col, name) ->
                        FilterChip(
                            selected = pip.chromaKeyColor == col,
                            onClick = { vm.updatePip(pid) { it.copy(chromaKeyColor = col) } },
                            label = { Text(name) }
                        )
                    }
                }
                Slide("PiP Key Tolerance", pip.chromaKeyTolerance, 0.1f..0.75f, "${(pip.chromaKeyTolerance * 100).toInt()}%", defaultValue = 0.35f) { v ->
                    vm.updatePip(pid) { it.copy(chromaKeyTolerance = v) }
                }
            }
        }
        else -> {
            if (!pip.isImage) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Mute PiP audio", Modifier.weight(1f))
                    Switch(checked = pip.muted, onCheckedChange = { m -> vm.updatePip(pid) { it.copy(muted = m) } })
                }
                if (!pip.muted) {
                    Slide("PiP volume", pip.volume, 0f..2f, "${(pip.volume * 100).toInt()}%", defaultValue = 0.8f) { v -> vm.updatePip(pid) { it.copy(volume = v) } }
                }
            }
            Text("PiP Keyframe Motion", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val nextT = if (pip.keyframes.isEmpty()) 0f else minOf(1f, pip.keyframes.maxOf { it.t } + 0.33f)
                    kfSel = vm.upsertPipKeyframe(pid, nextT)
                }) { Text("+ PiP Keyframe") }
                AssistChip(
                    onClick = onOpenKeyframeGraph,
                    label = { Text("Graph Editor") },
                    modifier = Modifier.testTag("pip_open_kf_graph")
                )
                pip.keyframes.forEachIndexed { idx, kf ->
                    FilterChip(
                        selected = idx == kfSel.coerceIn(0, pip.keyframes.lastIndex),
                        onClick = { kfSel = idx; vm.seekToPipFrac(pip, kf.t) },
                        label = { Text("${(kf.t * 100).toInt()}%") }
                    )
                }
            }
            if (pip.keyframes.isNotEmpty()) {
                val idx = kfSel.coerceIn(0, pip.keyframes.lastIndex)
                val kf = pip.keyframes[idx]
                Slide("KF Time", kf.t, 0f..1f, "${(kf.t * 100).toInt()}%", defaultValue = 0f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(t = v) } }
                Slide("KF Offset X", kf.x, -1f..1f, f2(kf.x), defaultValue = 0f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(x = v) } }
                Slide("KF Offset Y", kf.y, -1f..1f, f2(kf.y), defaultValue = 0f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(y = v) } }
                Slide("KF Scale Mult", kf.scale, 0.3f..2f, "${f2(kf.scale)}x", defaultValue = 1f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(scale = v) } }
                Slide("KF Rotation", kf.rotation, -180f..180f, "${kf.rotation.toInt()}°", defaultValue = 0f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(rotation = v) } }
                Slide("KF Opacity", kf.opacity, 0f..1f, "${(kf.opacity * 100).toInt()}%", defaultValue = 1f) { v -> kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(opacity = v) } }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.app.videoeditor.Ease.values().forEach { e ->
                        FilterChip(selected = kf.ease == e, onClick = { kfSel = vm.updatePipKeyframeTracked(pid, idx) { it.copy(ease = e) } }, label = { Text(e.label) })
                    }
                }
                OutlinedButton(onClick = { kfSel = vm.deletePipKeyframeTracked(pid, idx) }) { Text("Delete PiP Keyframe") }
            }
        }
    }
}

// =====================================================================
// Advanced GL Effects, LUT, Chroma Key & Masking Panel
// =====================================================================
@Composable
fun EffectsPanel(vm: EditorViewModel, c: Clip, onImportLut: () -> Unit) {
    val id = c.id
    var fxTab by remember { mutableIntStateOf(0) }

    StudioSegmentedTabs(
        tabs = listOf("LUT & Optics", "Stylize FX", "Mask & Key"),
        selectedIndex = fxTab,
        onSelect = { fxTab = it },
        tagPrefix = "fx_tab"
    )
    Spacer(Modifier.height(6.dp))

    when (fxTab) {
        0 -> {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onImportLut, modifier = Modifier.testTag("import_lut_button")) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(c.lutName?.let { "LUT: $it" } ?: "Import .cube LUT")
                }
                if (c.lutPath != null) {
                    OutlinedButton(onClick = { vm.update(id) { it.copy(lutPath = null, lutName = null) } }) { Text("Clear LUT") }
                }
            }
            if (c.lutPath != null) {
                Slide("LUT intensity", c.lutIntensity, 0f..1f, "${(c.lutIntensity * 100).toInt()}%", defaultValue = 1f) { v ->
                    vm.update(id) { it.copy(lutIntensity = v) }
                }
            }
            Slide("Blur", c.blur, 0f..1f, "${(c.blur * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(blur = v) } }
            Slide("Sharpen", c.sharpen, 0f..1f, "${(c.sharpen * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(sharpen = v) } }
            Slide("Bloom / Glow", c.glow, 0f..1f, "${(c.glow * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(glow = v) } }
            Slide("Vignette", c.vignette, 0f..1f, "${(c.vignette * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(vignette = v) } }
        }
        1 -> {
            Slide("Chromatic Split (RGB)", c.chromaticAberration, 0f..1f, "${(c.chromaticAberration * 100).toInt()}%", defaultValue = 0f) { v ->
                vm.update(id) { it.copy(chromaticAberration = v) }
            }
            Slide("Glitch Scanline", c.glitch, 0f..1f, "${(c.glitch * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(glitch = v) } }
            Slide("Pixelate / Mosaic", c.pixelation, 0f..1f, "${(c.pixelation * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(pixelation = v) } }
            Slide("Warm Light Leak", c.lightLeak, 0f..1f, "${(c.lightLeak * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(lightLeak = v) } }
            Slide("Posterize / Comic", c.posterize, 0f..1f, "${(c.posterize * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(posterize = v) } }
            Slide("Retro VHS Tape", c.vhs, 0f..1f, "${(c.vhs * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(vhs = v) } }
            Slide("Directional Motion Blur", c.motionBlur, 0f..1f, "${(c.motionBlur * 100).toInt()}%", defaultValue = 0f) { v -> vm.update(id) { it.copy(motionBlur = v) } }
        }
        else -> {
            Text("Masking", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MaskShape.values().forEach { ms ->
                    FilterChip(selected = c.maskShape == ms, onClick = { vm.update(id) { it.copy(maskShape = ms) } }, label = { Text(ms.label) })
                }
            }
            if (c.maskShape != MaskShape.None) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Invert Mask", Modifier.weight(1f))
                    Switch(checked = c.maskInverted, onCheckedChange = { inv -> vm.update(id) { it.copy(maskInverted = inv) } })
                }
                Slide("Mask feather", c.maskFeather, 0.01f..0.25f, "${(c.maskFeather * 100).toInt()}%", defaultValue = 0.05f) { v ->
                    vm.update(id) { it.copy(maskFeather = v) }
                }
                Slide("Mask expansion", c.maskExpansion, -0.25f..0.25f, f2(c.maskExpansion), defaultValue = 0f) { v ->
                    vm.update(id) { it.copy(maskExpansion = v) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Chroma Key (Green/Blue Screen)", Modifier.weight(1f))
                Switch(checked = c.chromaKeyEnabled, onCheckedChange = { on -> vm.update(id) { it.copy(chromaKeyEnabled = on) } })
            }
            if (c.chromaKeyEnabled) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chromaColors.forEach { (col, name) ->
                        FilterChip(
                            selected = c.chromaKeyColor == col,
                            onClick = { vm.update(id) { it.copy(chromaKeyColor = col) } },
                            label = { Text(name) }
                        )
                    }
                }
                Slide("Key tolerance", c.chromaKeyTolerance, 0.1f..0.75f, "${(c.chromaKeyTolerance * 100).toInt()}%", defaultValue = 0.35f) { v ->
                    vm.update(id) { it.copy(chromaKeyTolerance = v) }
                }
            }
        }
    }
}

// =====================================================================
// Text, Captions, Speech Recognition & SRT Panel
// =====================================================================
@Composable
fun TextAndCaptionsPanel(
    vm: EditorViewModel,
    c: Clip,
    onDictateCaption: () -> Unit,
    onImportSrt: () -> Unit,
    onExportSrt: () -> Unit,
    onImportFont: () -> Unit = {},
    onOpenKeyframeGraph: () -> Unit = {}
) {
    val sel = c.layers.firstOrNull { it.id == vm.selectedLayerId }
    var textKfSel by remember { mutableIntStateOf(0) }
    var textTab by remember { mutableIntStateOf(0) }

    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(onClick = { vm.addLayer("Your text", 1f, 0.6f) }, modifier = Modifier.testTag("add_text_button")) {
            Text("+ Text")
        }
        AssistChip(
            onClick = onDictateCaption,
            label = { Text("Dictate (${vm.speechLanguageTag.substringBefore('-').uppercase()})") },
            leadingIcon = { Icon(Icons.Rounded.Mic, null, Modifier.size(16.dp)) }
        )
        AssistChip(
            onClick = onImportSrt,
            label = { Text("Import SRT") },
            leadingIcon = { Icon(Icons.Rounded.FileUpload, null, Modifier.size(16.dp)) }
        )
        AssistChip(
            onClick = onExportSrt,
            label = { Text("Export SRT") },
            leadingIcon = { Icon(Icons.Rounded.FileDownload, null, Modifier.size(16.dp)) }
        )
    }

    if (c.layers.isNotEmpty()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            c.layers.forEach { l ->
                FilterChip(
                    selected = l.id == vm.selectedLayerId,
                    onClick = { vm.selectedLayerId = l.id },
                    label = { Text(l.text.take(12).ifBlank { "…" }) }
                )
            }
        }
    }

    Spacer(Modifier.height(6.dp))
    StudioSegmentedTabs(
        tabs = listOf("Content", "Style", "Font & FX", "Motion"),
        selectedIndex = textTab,
        onSelect = { textTab = it },
        tagPrefix = "text_tab"
    )
    Spacer(Modifier.height(6.dp))

    if (textTab == 0) {
        Text("Animated Title Presets", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TitlePreset.values().forEach { preset ->
                AssistChip(
                    onClick = { vm.addTitlePreset(preset) },
                    label = { Text(preset.label) },
                    modifier = Modifier.testTag("title_preset_${preset.name}")
                )
            }
        }
        Text("Dictation Language", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary, modifier = Modifier.padding(top = 4.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "en-US" to "EN",
                "es-ES" to "ES",
                "fr-FR" to "FR",
                "de-DE" to "DE",
                "hi-IN" to "HI",
                "ja-JP" to "JA",
                "pt-BR" to "PT"
            ).forEach { (tag, code) ->
                FilterChip(
                    selected = vm.speechLanguageTag == tag,
                    onClick = { vm.speechLanguageTag = tag },
                    label = { Text(code) }
                )
            }
        }
    }

    if (sel == null) {
        Text("Add text, pick a one-tap animated Title Preset, dictate speech captions, or import an .srt file.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
        return
    }
    val lid = sel.id
    val secs = c.outputMs / 1000f

    when (textTab) {
        0 -> {
            OutlinedTextField(
                value = sel.text,
                onValueChange = { t -> vm.updateLayer(lid) { it.copy(text = t) } },
                label = { Text("Caption / Text") },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                singleLine = false,
                maxLines = 2
            )
            Text("Caption template", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CaptionTemplate.values().forEach { tpl ->
                    FilterChip(selected = sel.template == tpl, onClick = { vm.updateLayer(lid) { it.copy(template = tpl) } }, label = { Text(tpl.label) })
                }
            }
            Slide("Show from", sel.startFrac, 0f..1f, "${String.format(Locale.US, "%.1fs", sel.startFrac * secs)}", defaultValue = 0f) { v ->
                vm.updateLayer(lid) { it.copy(startFrac = minOf(v, it.endFrac - 0.05f).coerceAtLeast(0f)) }
            }
            Slide("Show until", sel.endFrac, 0f..1f, "${String.format(Locale.US, "%.1fs", sel.endFrac * secs)}", defaultValue = 1f) { v ->
                vm.updateLayer(lid) { it.copy(endFrac = maxOf(v, it.startFrac + 0.05f).coerceAtMost(1f)) }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { vm.deleteLayer(lid) }) { Text("Delete layer") }
        }
        1 -> {
            Slide("Size", sel.scale, 0.3f..3.5f, "${String.format(Locale.US, "%.1f", sel.scale)}x", defaultValue = 1f) { v -> vm.updateLayer(lid) { it.copy(scale = v) } }
            Slide("Horizontal X", sel.x, -0.9f..0.9f, f2(sel.x), defaultValue = 0f) { v -> vm.updateLayer(lid) { it.copy(x = v) } }
            Slide("Vertical Y", sel.y, -0.9f..0.9f, f2(sel.y), defaultValue = 0f) { v -> vm.updateLayer(lid) { it.copy(y = v) } }
            Slide("Rotation", sel.rotation, -180f..180f, "${sel.rotation.toInt()}°", defaultValue = 0f) { v -> vm.updateLayer(lid) { it.copy(rotation = v) } }
            Slide("Letter spacing", sel.letterSpacing, -0.05f..0.35f, "${f2(sel.letterSpacing)} em", defaultValue = 0f) { v -> vm.updateLayer(lid) { it.copy(letterSpacing = v) } }
            Slide("Line spacing", sel.lineSpacing, 0.9f..2.0f, "${f2(sel.lineSpacing)}x", defaultValue = 1.2f) { v -> vm.updateLayer(lid) { it.copy(lineSpacing = v) } }
            Slide("Outline width", sel.outlineWidth, 0f..10f, "${sel.outlineWidth.toInt()} px", defaultValue = 2f) { v -> vm.updateLayer(lid) { it.copy(outlineWidth = v) } }
            Text("Alignment", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "Left", 1 to "Center", 2 to "Right").forEach { (idx, lbl) ->
                    FilterChip(selected = sel.alignment == idx, onClick = { vm.updateLayer(lid) { it.copy(alignment = idx) } }, label = { Text(lbl) })
                }
            }
        }
        2 -> {
            Text("Text Color", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                paletteColors.forEach { col ->
                    Box(
                        Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(BorderStroke(if (sel.color == col) 2.5.dp else 1.dp, if (sel.color == col) StudioPrimary else StudioBorder), CircleShape)
                            .clickable { vm.updateLayer(lid) { it.copy(color = col) } }
                    )
                }
            }
            Text("Gradient Fill End (optional)", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(selected = sel.gradientEndColor == null, onClick = { vm.updateLayer(lid) { it.copy(gradientEndColor = null) } }, label = { Text("Solid") })
                paletteColors.forEach { col ->
                    Box(
                        Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(col))
                            .border(BorderStroke(if (sel.gradientEndColor == col) 2.5.dp else 1.dp, if (sel.gradientEndColor == col) StudioAccentAmber else StudioBorder), CircleShape)
                            .clickable { vm.updateLayer(lid) { it.copy(gradientEndColor = col) } }
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = sel.bold, onClick = { vm.updateLayer(lid) { it.copy(bold = !it.bold) } }, label = { Text("Bold") })
                FilterChip(selected = sel.background, onClick = { vm.updateLayer(lid) { it.copy(background = !it.background) } }, label = { Text("Box") })
                FilterChip(selected = sel.shadowEnabled, onClick = { vm.updateLayer(lid) { it.copy(shadowEnabled = !it.shadowEnabled) } }, label = { Text("Shadow") })
                FilterChip(selected = sel.glowEnabled, onClick = { vm.updateLayer(lid) { it.copy(glowEnabled = !it.glowEnabled) } }, label = { Text("Glow") })
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(
                    onClick = onImportFont,
                    label = { Text(sel.customFontName?.let { "Font: $it" } ?: "Import .TTF/.OTF") },
                    modifier = Modifier.testTag("import_font_button")
                )
                if (sel.customFontPath != null) {
                    AssistChip(onClick = { vm.updateLayer(lid) { it.copy(customFontPath = null, customFontName = null) } }, label = { Text("Reset Font") })
                }
                FONT_LABELS.forEachIndexed { i, n ->
                    FilterChip(
                        selected = sel.customFontPath == null && sel.font == i,
                        onClick = { vm.updateLayer(lid) { it.copy(font = i, customFontPath = null, customFontName = null) } },
                        label = { Text(n) }
                    )
                }
            }
        }
        else -> {
            Text("Entry Animation", style = MaterialTheme.typography.labelSmall, color = StudioTextSecondary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextAnim.values().forEach { a ->
                    FilterChip(selected = sel.anim == a, onClick = { vm.updateLayer(lid) { it.copy(anim = a) } }, label = { Text(a.label) })
                }
            }
            Text("Text Keyframe Motion", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {
                    val nextT = if (sel.keyframes.isEmpty()) 0f else minOf(1f, sel.keyframes.maxOf { it.t } + 0.33f)
                    textKfSel = vm.upsertTextKeyframe(lid, nextT)
                }, label = { Text("+ Text KF") })
                AssistChip(
                    onClick = onOpenKeyframeGraph,
                    label = { Text("Graph Editor") },
                    modifier = Modifier.testTag("text_open_kf_graph")
                )
                sel.keyframes.forEachIndexed { idx, kf ->
                    FilterChip(
                        selected = idx == textKfSel.coerceIn(0, sel.keyframes.lastIndex),
                        onClick = { textKfSel = idx; vm.seekToCaptionFrac(c, sel, kf.t) },
                        label = { Text("${(kf.t * 100).toInt()}%") }
                    )
                }
            }
            if (sel.keyframes.isNotEmpty()) {
                val idx = textKfSel.coerceIn(0, sel.keyframes.lastIndex)
                val kf = sel.keyframes[idx]
                Slide("Text KF Time", kf.t, 0f..1f, "${(kf.t * 100).toInt()}%", defaultValue = 0f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(t = v) } }
                Slide("Text KF Offset X", kf.x, -1f..1f, f2(kf.x), defaultValue = 0f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(x = v) } }
                Slide("Text KF Offset Y", kf.y, -1f..1f, f2(kf.y), defaultValue = 0f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(y = v) } }
                Slide("Text KF Scale", kf.scale, 0.3f..2.5f, "${f2(kf.scale)}x", defaultValue = 1f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(scale = v) } }
                Slide("Text KF Rotation", kf.rotation, -180f..180f, "${kf.rotation.toInt()}°", defaultValue = 0f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(rotation = v) } }
                Slide("Text KF Opacity", kf.opacity, 0f..1f, "${(kf.opacity * 100).toInt()}%", defaultValue = 1f) { v -> textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(opacity = v) } }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    com.app.videoeditor.Ease.values().forEach { e ->
                        FilterChip(selected = kf.ease == e, onClick = { textKfSel = vm.updateTextKeyframeTracked(lid, idx) { it.copy(ease = e) } }, label = { Text(e.label) })
                    }
                }
                OutlinedButton(onClick = { textKfSel = vm.deleteTextKeyframeTracked(lid, idx) }) { Text("Delete Text KF") }
            }
        }
    }
}

// =====================================================================
// Audio Studio Panel (Multi-track, Fades, Ducking, EQ, Noise, Automation)
// =====================================================================
@Composable
fun AudioStudioPanel(vm: EditorViewModel, pickAudio: () -> Unit, record: () -> Unit) {
    var selectedTrackIdx by remember { mutableIntStateOf(0) }
    var audioTab by remember { mutableIntStateOf(0) }

    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(onClick = pickAudio, modifier = Modifier.testTag("add_audio_button")) { Text("+ Music / Audio") }
        Button(
            onClick = { if (vm.recording) vm.stopVoice() else record() },
            colors = ButtonDefaults.buttonColors(containerColor = if (vm.recording) StudioDanger else StudioPrimary)
        ) {
            Icon(if (vm.recording) Icons.Rounded.Stop else Icons.Rounded.Mic, null, Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (vm.recording) "Stop Voice" else "Record Voice")
        }
        AssistChip(
            onClick = { vm.runBeatDetection() },
            enabled = !vm.aiBusy,
            label = {
                Text(vm.lastBeatResult?.let { "Beats (~${it.bpm} BPM)" } ?: "Detect Beats")
            },
            modifier = Modifier.testTag("audio_beat_detect_button")
        )
        if (vm.markers.any { it.isBeat }) {
            AssistChip(onClick = { vm.clearBeatMarkers() }, label = { Text("Clear Beats") })
        }
    }

    Text("Built-In Royalty-Free SFX (at playhead)", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BuiltInSfx.values().forEach { sfx ->
            AssistChip(
                onClick = { vm.addBuiltInSfx(sfx) },
                label = { Text(sfx.label) },
                modifier = Modifier.testTag("builtin_sfx_${sfx.id}")
            )
        }
    }

    if (vm.audioTracks.isEmpty()) {
        Spacer(Modifier.height(6.dp))
        Text("No audio tracks yet. Add up to 8 independent music, built-in SFX, or voiceover tracks with live preview.", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
        return
    }

    val safeIdx = selectedTrackIdx.coerceIn(0, vm.audioTracks.lastIndex)
    if (vm.audioTracks.size > 1) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            vm.audioTracks.forEachIndexed { i, tr ->
                FilterChip(
                    selected = i == safeIdx,
                    onClick = { selectedTrackIdx = i },
                    label = { Text((if (tr.isVoiceover) "VO: " else "") + tr.name.take(14)) }
                )
            }
        }
    }

    val t = vm.audioTracks[safeIdx]
    val total = (vm.totalMs / 1000f).coerceAtLeast(1f)
    val dur = (vm.waves[t.uri.toString()]?.size ?: 0) * 0.1f

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(StudioSurfaceElevated)
            .border(1.dp, StudioBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (t.isVoiceover) "[Voice] " else "") + t.name,
                Modifier.weight(1f),
                maxLines = 1,
                fontWeight = FontWeight.SemiBold
            )
            FilterChip(selected = t.muted, onClick = { vm.updateAudio(t.id) { it.copy(muted = !it.muted) } }, label = { Text("M") })
            Spacer(Modifier.width(4.dp))
            FilterChip(selected = t.solo, onClick = { vm.updateAudio(t.id) { it.copy(solo = !it.solo) } }, label = { Text("S") })
            TextButton(onClick = { vm.removeAudio(t.id); selectedTrackIdx = 0 }) { Text("Remove", color = StudioDanger) }
        }

        Spacer(Modifier.height(4.dp))
        StudioSegmentedTabs(
            tabs = listOf("Mix & Timing", "Voice & EQ", "FX & Auto"),
            selectedIndex = audioTab,
            onSelect = { audioTab = it },
            tagPrefix = "audio_tab"
        )
        Spacer(Modifier.height(6.dp))

        when (audioTab) {
            0 -> {
                Slide("Volume", t.volume, 0f..2f, "${(t.volume * 100).toInt()}%", defaultValue = 1f) { v -> vm.updateAudio(t.id) { it.copy(volume = v) } }
                Slide("Starts at", t.offsetMs / 1000f, 0f..total, "${String.format(Locale.US, "%.1fs", t.offsetMs / 1000f)}", defaultValue = 0f) { v ->
                    vm.updateAudio(t.id) { it.copy(offsetMs = vm.snapTimelineMs((v * 1000f).toLong())) }
                }
                Slide("Sync Delay Nudge", t.delayMs.toFloat(), -500f..500f, "${t.delayMs} ms", defaultValue = 0f) { v ->
                    vm.updateAudio(t.id) { it.copy(delayMs = (v / 10f).toLong() * 10L) }
                }
                if (dur > 2f) {
                    Slide("Trim start", t.trimStartMs / 1000f, 0f..(dur - 1f), "${String.format(Locale.US, "%.1fs", t.trimStartMs / 1000f)}", defaultValue = 0f) { v ->
                        vm.updateAudio(t.id) { it.copy(trimStartMs = (v * 10).toLong() * 100L) }
                    }
                }
                Slide("Fade in", t.fadeInMs.toFloat(), 0f..3000f, "${t.fadeInMs} ms", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(fadeInMs = (v / 50f).toLong() * 50L) } }
                Slide("Fade out / Crossfade", t.fadeOutMs.toFloat(), 0f..3000f, "${t.fadeOutMs} ms", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(fadeOutMs = (v / 50f).toLong() * 50L) } }
                Slide("Stereo Pan (L / R)", t.pan, -1f..1f, if (kotlin.math.abs(t.pan) < 0.05f) "Center" else f2(t.pan), defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(pan = v) } }
                if (t.offsetMs == 0L) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Loop track", Modifier.weight(1f))
                        Switch(checked = t.loop, onCheckedChange = { l -> vm.updateAudio(t.id) { it.copy(loop = l) } })
                    }
                }
            }
            1 -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Voice enhancement (EQ + limiter)", Modifier.weight(1f))
                    Switch(checked = t.voiceEnhance, onCheckedChange = { ve -> vm.updateAudio(t.id) { it.copy(voiceEnhance = ve) } })
                }
                Slide("Noise reduction", t.noiseReduction, 0f..1f, "${(t.noiseReduction * 100).toInt()}%", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(noiseReduction = v) } }
                if (!t.isVoiceover) {
                    Slide("Auto-duck under voice", t.duckingAmount, 0f..0.85f, "${(t.duckingAmount * 100).toInt()}%", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(duckingAmount = v) } }
                }
                Slide("EQ Bass (120Hz)", t.eqBassDb, -12f..12f, "${t.eqBassDb.toInt()} dB", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(eqBassDb = v) } }
                Slide("EQ Mid (1kHz)", t.eqMidDb, -12f..12f, "${t.eqMidDb.toInt()} dB", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(eqMidDb = v) } }
                Slide("EQ Treble (6kHz)", t.eqTrebleDb, -12f..12f, "${t.eqTrebleDb.toInt()} dB", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(eqTrebleDb = v) } }
            }
            else -> {
                Slide("Pitch Shift", t.pitch, 0.5f..2.0f, "${f2(t.pitch)}x", defaultValue = 1f) { v -> vm.updateAudio(t.id) { it.copy(pitch = v) } }
                Slide("Audio Speed", t.speed, 0.5f..2.0f, "${f2(t.speed)}x", defaultValue = 1f) { v -> vm.updateAudio(t.id) { it.copy(speed = v) } }
                Slide("Dynamics Compressor", t.compressorAmount, 0f..1f, "${(t.compressorAmount * 100).toInt()}%", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(compressorAmount = v) } }
                Slide("Studio Reverb", t.reverbAmount, 0f..0.85f, "${(t.reverbAmount * 100).toInt()}%", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(reverbAmount = v) } }
                Slide("Echo / Delay", t.echoAmount, 0f..0.85f, "${(t.echoAmount * 100).toInt()}%", defaultValue = 0f) { v -> vm.updateAudio(t.id) { it.copy(echoAmount = v) } }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(
                        onClick = {
                            val frac = (vm.currentProjectCursorMs().toFloat() / vm.totalMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                            vm.addAudioVolumePoint(t.id, frac, t.volume)
                        },
                        label = { Text("+ Volume Key (${t.volumePoints.size})") }
                    )
                    if (t.volumePoints.isNotEmpty()) {
                        AssistChip(onClick = { vm.updateAudio(t.id) { it.copy(volumePoints = emptyList()) } }, label = { Text("Clear automation") })
                    }
                }
            }
        }
    }
}

// =====================================================================
// Smart Analysis (100% On-Device DSP & Timeline Diagnostics)
// =====================================================================
@Composable
fun SmartAiPanel(vm: EditorViewModel, c: Clip?) {
    Text("On-Device Smart Tools (100% Offline)", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { vm.runBeatDetection() }, enabled = !vm.aiBusy, label = { Text("Beat Sync Markers") })
        AssistChip(onClick = { vm.runSilenceDetection() }, enabled = c != null && !vm.aiBusy, label = { Text("Detect Silences") })
        AssistChip(onClick = { vm.runSceneDetection() }, enabled = c != null && !vm.aiBusy, label = { Text("Detect Scenes") })
        AssistChip(onClick = { vm.runHighlightDetection() }, enabled = c != null && !vm.aiBusy, label = { Text("Find Highlights") })
    }
    Text("Smart Subject Reframe", style = MaterialTheme.typography.labelMedium, color = StudioTextSecondary)
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { vm.applySmartReframe(Aspect.R9x16) }, enabled = c != null && !vm.aiBusy, label = { Text("9:16 Reels") })
        AssistChip(onClick = { vm.applySmartReframe(Aspect.R1x1) }, enabled = c != null && !vm.aiBusy, label = { Text("1:1 Square") })
        AssistChip(onClick = { vm.applySmartReframe(Aspect.R4x5) }, enabled = c != null && !vm.aiBusy, label = { Text("4:5 Portrait") })
    }

    if (vm.aiBusy) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text("Analyzing media…", style = MaterialTheme.typography.bodySmall, color = StudioTextSecondary)
        }
    }

    vm.lastBeatResult?.let { br ->
        if (br.beatsMs.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${br.beatsMs.size} beat markers synced (~${br.bpm} BPM)", style = MaterialTheme.typography.bodySmall, color = StudioAudioEmerald)
                TextButton(onClick = { vm.clearBeatMarkers() }) { Text("Clear") }
            }
        }
    }
    if (vm.detectedSilences.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${vm.detectedSilences.size} silence(s) found", style = MaterialTheme.typography.bodySmall, color = StudioAccentAmber)
            Button(onClick = { vm.applyRemoveSilences() }) { Text("Cut Silences") }
        }
    }
    if (vm.detectedSceneCuts.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${vm.detectedSceneCuts.size} scene cut(s) found", style = MaterialTheme.typography.bodySmall, color = StudioAccentAmber)
            Button(onClick = { vm.applySplitAtSceneCuts() }) { Text("Auto-Split Scenes") }
        }
    }
    if (vm.detectedHighlights.isNotEmpty() && c != null) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            vm.detectedHighlights.forEach { h ->
                AssistChip(
                    onClick = { vm.scrubTo(c, (h.timeMs - c.startMs).coerceIn(0L, c.trimmedMs)) },
                    label = { Text("${fmt(h.timeMs)} (${h.label})") }
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = StudioPrimary, modifier = Modifier.size(16.dp))
        Text("Timeline Diagnostics & Pacing", style = MaterialTheme.typography.titleMedium)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = { vm.requestAiEdits() }, enabled = !vm.aiBusy, label = { Text("Timeline Audit") })
        AssistChip(onClick = { vm.requestAiTitles() }, enabled = !vm.aiBusy, label = { Text("Hook Templates") })
        AssistChip(onClick = { vm.requestAiClipOrder() }, enabled = !vm.aiBusy, label = { Text("Pacing Order") })
    }

    vm.aiResponse?.let { resp ->
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(StudioSurfaceElevated)
                .border(1.dp, StudioBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(resp.title, style = MaterialTheme.typography.titleMedium, color = StudioPrimary)
            resp.notice?.let { note ->
                Text(note, style = MaterialTheme.typography.bodySmall, color = StudioAccentAmber)
            }
            resp.items.forEach { line ->
                Text("• $line", style = MaterialTheme.typography.bodySmall, color = Color.White)
            }
        }
    }
}
