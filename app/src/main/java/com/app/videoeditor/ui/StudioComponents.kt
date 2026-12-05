package com.app.videoeditor.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropRotate
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Diamond
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Gradient
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHorizontalCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.app.videoeditor.Clip
import com.app.videoeditor.EditorViewModel
import com.app.videoeditor.Tool
import com.app.videoeditor.ui.theme.LocalStudioColors
import kotlin.math.abs

/**
 * High-precision Obsidian Frame studio slider:
 * - Double-tap label or numeric badge to reset cleanly to [defaultValue] (with haptic click)
 * - Bipolar zero-detent haptic snap when crossing 0 on signed ranges
 * - Tabular monospace numeric badge that highlights when modified from [defaultValue]
 */
@Composable
fun StudioPrecisionSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    shown: String,
    defaultValue: Float? = null,
    onChange: (Float) -> Unit
) {
    val colors = LocalStudioColors.current
    val haptic = LocalHapticFeedback.current
    val inferredDefault = defaultValue ?: when {
        0f in range && range.start < 0f -> 0f
        1f in range && range.start > 0f && range.endInclusive > 1f -> 1f
        else -> range.start
    }
    val span = (range.endInclusive - range.start).coerceAtLeast(0.001f)
    val isModified = abs(value - inferredDefault) > span * 0.008f
    val hasZeroDetent = range.start < 0f && range.endInclusive > 0f
    var crossedZero by remember { mutableStateOf(abs(value) < span * 0.015f) }

    Column(Modifier.padding(vertical = 2.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(inferredDefault) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onChange(inferredDefault)
                        }
                    )
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (isModified) colors.textPrimary else colors.textSecondary
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isModified) colors.tallyAccent.copy(alpha = 0.16f) else colors.elevated)
                    .border(
                        0.6.dp,
                        if (isModified) colors.tallyAccent.copy(alpha = 0.65f) else colors.border,
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    shown,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isModified) colors.tallyAccent else colors.textSecondary
                )
            }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (hasZeroDetent) {
                val zeroFrac = ((0f - range.start) / span).coerceIn(0.05f, 0.95f)
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                    Spacer(Modifier.weight(zeroFrac))
                    Box(Modifier.width(1.5.dp).height(10.dp).background(colors.textSecondary.copy(alpha = 0.45f), CircleShape))
                    Spacer(Modifier.weight(1f - zeroFrac))
                }
            }
            Slider(
                value = value.coerceIn(range),
                onValueChange = { raw ->
                    val next = if (hasZeroDetent && abs(raw) < span * 0.016f) 0f else raw
                    if (hasZeroDetent) {
                        val atZero = next == 0f
                        if (atZero && !crossedZero) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        crossedZero = atZero
                    }
                    onChange(next)
                },
                valueRange = range,
                colors = SliderDefaults.colors(
                    thumbColor = if (isModified) colors.tallyAccent else colors.textPrimary,
                    activeTrackColor = if (isModified) colors.tallyAccent else colors.videoTrack,
                    inactiveTrackColor = colors.elevated
                )
            )
        }
    }
}

/** Clean Obsidian Frame segmented pill tabs for organizing dense inspector tools. */
@Composable
fun StudioSegmentedTabs(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "inspector_tab"
) {
    val colors = LocalStudioColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.bg)
            .border(0.8.dp, colors.border, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        tabs.forEachIndexed { idx, title ->
            val selected = idx == selectedIndex
            val bg by animateColorAsState(
                targetValue = if (selected) colors.elevated else Color.Transparent,
                label = "tabBg"
            )
            val fg by animateColorAsState(
                targetValue = if (selected) colors.textPrimary else colors.textSecondary,
                label = "tabFg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(bg)
                    .then(
                        if (selected) Modifier.border(0.8.dp, colors.tallyAccent.copy(alpha = 0.55f), RoundedCornerShape(7.dp))
                        else Modifier
                    )
                    .clickable { onSelect(idx) }
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag("${tagPrefix}_$idx"),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1
                )
            }
        }
    }
}

/** 3 snap detents for the phone bottom inspector sheet. */
enum class InspectorDetent(val heightDp: Dp, val label: String) {
    Compact(236.dp, "Compact"),
    Standard(318.dp, "Standard"),
    Expanded(440.dp, "Expanded");

    fun next(): InspectorDetent = when (this) {
        Compact -> Standard
        Standard -> Expanded
        Expanded -> Compact
    }
}

@Composable
fun ResizableInspectorSheet(
    title: String,
    accentColor: Color,
    detent: InspectorDetent,
    onDetentChange: (InspectorDetent) -> Unit,
    onClose: () -> Unit,
    maxAvailableHeight: Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalStudioColors.current
    val targetH = minOf(detent.heightDp, (maxAvailableHeight * 0.62f).coerceAtLeast(210.dp))
    val animatedHeight by animateDpAsState(
        targetValue = targetH,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.86f),
        label = "inspectorHeight"
    )
    var dragAccumPx by remember { mutableFloatStateOf(0f) }

    Column(
        Modifier
            .fillMaxWidth()
            .height(animatedHeight)
            .background(colors.chrome)
            .border(0.8.dp, colors.border)
            .testTag("resizable_inspector_sheet")
    ) {
        // Tactile drag handle + header bar
        Column(
            Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .pointerInput(detent) {
                    detectVerticalDragGestures(
                        onDragStart = { dragAccumPx = 0f },
                        onDragEnd = {
                            if (dragAccumPx < -36f) {
                                onDetentChange(
                                    when (detent) {
                                        InspectorDetent.Compact -> InspectorDetent.Standard
                                        InspectorDetent.Standard -> InspectorDetent.Expanded
                                        InspectorDetent.Expanded -> InspectorDetent.Expanded
                                    }
                                )
                            } else if (dragAccumPx > 36f) {
                                onDetentChange(
                                    when (detent) {
                                        InspectorDetent.Expanded -> InspectorDetent.Standard
                                        InspectorDetent.Standard -> InspectorDetent.Compact
                                        InspectorDetent.Compact -> InspectorDetent.Compact
                                    }
                                )
                            }
                            dragAccumPx = 0f
                        }
                    ) { change, dy ->
                        change.consume()
                        dragAccumPx += dy
                    }
                }
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable { onDetentChange(detent.next()) }
                    .padding(top = 6.dp, bottom = 2.dp)
                    .testTag("inspector_resize_handle"),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(colors.textSecondary.copy(alpha = 0.45f))
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(accentColor)
                )
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                Text(
                    detent.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.elevated)
                        .clickable { onDetentChange(detent.next()) }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
                TextButton(
                    onClick = onClose,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("close_tool_panel_button")
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.tallyAccent)
                    Spacer(Modifier.width(4.dp))
                    Text("Done", color = colors.tallyAccent)
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            content = content
        )
    }
}

/** Top-level 7-pillar studio command categories (replaces the 28-item flat toolbar). */
enum class DockCategory(val label: String, val icon: ImageVector, val testTag: String) {
    Edit("Edit", Icons.Rounded.ContentCut, "dock_cat_edit"),
    Overlay("Overlay", Icons.Rounded.Layers, "dock_cat_overlay"),
    Audio("Audio", Icons.Rounded.GraphicEq, "dock_cat_audio"),
    Text("Text", Icons.Rounded.Subtitles, "dock_cat_text"),
    ColorGrade("Color", Icons.Rounded.Palette, "dock_cat_color"),
    Effects("Effects", Icons.Rounded.AutoFixHigh, "dock_cat_effects"),
    Canvas("Canvas", Icons.Rounded.AspectRatio, "dock_cat_canvas")
}

@Composable
fun TwoTierCommandDock(
    vm: EditorViewModel,
    clip: Clip?,
    activeCategory: DockCategory?,
    multiSelectMode: Boolean,
    onSelectCategory: (DockCategory?) -> Unit,
    onToggleMultiSelect: () -> Unit,
    onReplaceClip: () -> Unit,
    openTool: (Tool) -> Unit,
    addMedia: () -> Unit,
    addPipMedia: () -> Unit,
    tick: () -> Unit
) {
    val colors = LocalStudioColors.current

    AnimatedContent(
        targetState = activeCategory,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "commandDockTier",
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.chrome)
            .border(0.6.dp, colors.border)
    ) { category ->
        if (category == null) {
            // Level 1: Clean 7-pillar root dock + quick "+ Add" button
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                DockActionTile(
                    icon = Icons.Rounded.Add,
                    label = "Add",
                    enabled = true,
                    tint = colors.tallyAccent,
                    highlighted = true,
                    tag = "tool_add_media"
                ) { addMedia() }

                DockCategory.values().forEach { cat ->
                    val tint = when (cat) {
                        DockCategory.Edit -> colors.videoTrack
                        DockCategory.Overlay -> colors.pipTrack
                        DockCategory.Audio -> colors.audioTrack
                        DockCategory.Text -> colors.textTrack
                        DockCategory.ColorGrade -> colors.tallyAccent
                        DockCategory.Effects -> colors.keyframeAccent
                        DockCategory.Canvas -> colors.textPrimary
                    }
                    DockActionTile(
                        icon = cat.icon,
                        label = cat.label,
                        enabled = true,
                        tint = tint,
                        highlighted = false,
                        tag = cat.testTag
                    ) {
                        tick()
                        when (cat) {
                            DockCategory.Audio -> openTool(Tool.Audio)
                            DockCategory.Canvas -> openTool(Tool.Canvas)
                            else -> onSelectCategory(cat)
                        }
                    }
                }
            }
        } else {
            // Level 2: Context-sensitive category sub-dock with back chevron
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Back to Root Dock
                Box(
                    Modifier
                        .size(width = 44.dp, height = 52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.elevated)
                        .border(0.8.dp, colors.border, RoundedCornerShape(10.dp))
                        .clickable { tick(); onSelectCategory(null) }
                        .testTag("dock_back_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.ChevronLeft,
                        contentDescription = "Back to main categories",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }

                when (category) {
                    DockCategory.Edit -> {
                        DockActionTile(Icons.Rounded.ContentCut, "Split", clip != null && !clip.isImage, colors.textPrimary, false, "tool_split") { tick(); vm.split() }
                        DockActionTile(Icons.Rounded.Speed, "Speed", clip != null && !clip.isImage, colors.videoTrack, false, "tool_speed") { openTool(Tool.Speed) }
                        DockActionTile(Icons.Rounded.Replay, if (clip?.reversed == true) "Un-Rev" else "Reverse", clip != null && !clip.isImage && !vm.reversingClip, colors.pipTrack, false, "tool_reverse") { tick(); vm.reverseSelectedClip() }
                        DockActionTile(Icons.Rounded.AcUnit, "Freeze", clip != null && !clip.isImage, colors.keyframeAccent, false, "tool_freeze") { tick(); vm.freezeFrameAtPlayhead() }
                        DockActionTile(Icons.Rounded.Crop, "Crop", clip != null, colors.textPrimary, false, "tool_crop") { openTool(Tool.Crop) }
                        DockActionTile(Icons.Rounded.CropRotate, "Transform", clip != null, colors.textPrimary, false, "tool_transform") { openTool(Tool.Transform) }
                        DockActionTile(Icons.AutoMirrored.Rounded.VolumeUp, "Clip Vol", clip != null && !clip.isImage, colors.audioTrack, false, "tool_volume") { openTool(Tool.Volume) }
                        DockActionTile(Icons.Rounded.Audiotrack, "Extract", clip != null && !clip.isImage, colors.audioTrack, false, "tool_extract_audio") { tick(); vm.extractAudioFromSelectedClip() }
                        DockActionTile(Icons.Rounded.SwapHorizontalCircle, "Replace", clip != null, colors.textPrimary, false, "tool_replace") { tick(); onReplaceClip() }
                        DockActionTile(Icons.Rounded.BookmarkAdd, "Marker", clip != null, colors.textTrack, false, "tool_marker") { tick(); vm.addMarkerAtPlayhead() }
                        DockActionTile(Icons.Rounded.Checklist, if (multiSelectMode) "Selecting" else "Batch", vm.clips.size > 1, if (multiSelectMode) colors.tallyAccent else colors.textPrimary, multiSelectMode, "tool_batch") { onToggleMultiSelect() }
                        DockActionTile(Icons.Rounded.Link, if (clip?.groupId != null) "Ungroup" else "Group", clip != null, colors.textPrimary, false, "tool_group") { tick(); vm.toggleGroupWithNext() }
                        DockActionTile(Icons.Rounded.ContentCopy, "Copy", clip != null, colors.textPrimary, false, "tool_duplicate") { tick(); vm.duplicate() }
                        DockActionTile(Icons.Rounded.DeleteOutline, "Delete", clip != null, colors.danger, false, "tool_delete") { tick(); vm.delete() }
                    }
                    DockCategory.Overlay -> {
                        DockActionTile(Icons.Rounded.Add, "Add PiP", clip != null, colors.pipTrack, true, "tool_add_pip_quick") { addPipMedia() }
                        DockActionTile(Icons.Rounded.PictureInPictureAlt, "PiP Studio", clip != null, colors.pipTrack, false, "tool_pip") { openTool(Tool.Pip) }
                        DockActionTile(Icons.Rounded.EmojiEmotions, "Stickers", clip != null, colors.textTrack, false, "tool_stickers") { openTool(Tool.Stickers) }
                        DockActionTile(Icons.Rounded.Diamond, "Keyframes", clip != null, colors.keyframeAccent, false, "tool_keyframes") { openTool(Tool.Keyframes) }
                    }
                    DockCategory.Audio -> {
                        DockActionTile(Icons.Rounded.GraphicEq, "Audio Studio", true, colors.audioTrack, true, "tool_audio") { openTool(Tool.Audio) }
                        DockActionTile(Icons.AutoMirrored.Rounded.VolumeUp, "Clip Vol", clip != null && !clip.isImage, colors.textPrimary, false, "tool_volume") { openTool(Tool.Volume) }
                        DockActionTile(Icons.Rounded.Audiotrack, "Extract Aud", clip != null && !clip.isImage, colors.audioTrack, false, "tool_extract_audio") { tick(); vm.extractAudioFromSelectedClip() }
                    }
                    DockCategory.Text -> {
                        DockActionTile(Icons.Rounded.Subtitles, "Captions", clip != null, colors.textTrack, true, "tool_text") { openTool(Tool.Text) }
                        DockActionTile(Icons.Rounded.EmojiEmotions, "Stickers", clip != null, colors.tallyAccent, false, "tool_stickers") { openTool(Tool.Stickers) }
                        DockActionTile(Icons.Rounded.Diamond, "Keyframes", clip != null, colors.keyframeAccent, false, "tool_keyframes") { openTool(Tool.Keyframes) }
                    }
                    DockCategory.ColorGrade -> {
                        DockActionTile(Icons.Rounded.Tune, "Grade", clip != null, colors.tallyAccent, true, "tool_adjust") { openTool(Tool.Adjust) }
                        DockActionTile(Icons.Rounded.ColorLens, "Presets", clip != null, colors.textTrack, false, "tool_filters") { openTool(Tool.Filters) }
                        DockActionTile(Icons.Rounded.AutoFixHigh, "LUT & FX", clip != null, colors.keyframeAccent, false, "tool_effects") { openTool(Tool.Effects) }
                        DockActionTile(Icons.Rounded.Gradient, "Fade", clip != null, colors.textPrimary, false, "tool_fade") { openTool(Tool.Fade) }
                    }
                    DockCategory.Effects -> {
                        DockActionTile(Icons.Rounded.AutoFixHigh, "Effects & LUT", clip != null, colors.keyframeAccent, true, "tool_effects") { openTool(Tool.Effects) }
                        DockActionTile(Icons.AutoMirrored.Rounded.CompareArrows, "Transitions", clip != null, colors.textTrack, false, "tool_transition") { openTool(Tool.Transition) }
                        DockActionTile(Icons.Rounded.Diamond, "Keyframes", clip != null, colors.keyframeAccent, false, "tool_keyframes") { openTool(Tool.Keyframes) }
                        DockActionTile(Icons.Rounded.Animation, "Motion", clip != null, colors.videoTrack, false, "tool_animate") { openTool(Tool.Animate) }
                        DockActionTile(Icons.Rounded.Gradient, "Fade", clip != null, colors.textPrimary, false, "tool_fade") { openTool(Tool.Fade) }
                        DockActionTile(Icons.Rounded.AutoAwesome, "Smart Tools", true, colors.tallyAccent, false, "tool_smart") { openTool(Tool.SmartAi) }
                    }
                    DockCategory.Canvas -> {
                        DockActionTile(Icons.Rounded.AspectRatio, "Export Set", true, colors.tallyAccent, true, "tool_canvas") { openTool(Tool.Canvas) }
                        DockActionTile(Icons.Rounded.Crop, "Crop", clip != null, colors.textPrimary, false, "tool_crop") { openTool(Tool.Crop) }
                        DockActionTile(Icons.Rounded.CropRotate, "Transform", clip != null, colors.textPrimary, false, "tool_transform") { openTool(Tool.Transform) }
                        DockActionTile(Icons.Rounded.AutoAwesome, "Smart Tools", true, colors.keyframeAccent, false, "tool_smart") { openTool(Tool.SmartAi) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DockActionTile(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color,
    highlighted: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    val colors = LocalStudioColors.current
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> colors.chrome
            highlighted -> tint.copy(alpha = 0.16f)
            else -> colors.panel
        },
        label = "dockBg"
    )
    val borderColor = when {
        !enabled -> Color.Transparent
        highlighted -> tint.copy(alpha = 0.6f)
        else -> colors.border
    }

    Column(
        Modifier
            .widthIn(min = 56.dp)
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(0.8.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (enabled) tint else colors.textSecondary.copy(alpha = 0.35f),
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) colors.textPrimary else colors.textSecondary.copy(alpha = 0.38f),
            maxLines = 1
        )
    }
}
