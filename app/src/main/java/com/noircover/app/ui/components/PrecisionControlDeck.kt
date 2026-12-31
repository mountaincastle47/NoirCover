package com.noircover.app.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.RotateLeft
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.core.NudgeDirection
import com.noircover.app.data.CUSTOM_SIZE_MAX
import com.noircover.app.data.CUSTOM_SIZE_MIN
import com.noircover.app.data.ExportConfig
import com.noircover.app.data.ExportFormat
import com.noircover.app.data.ResolutionPreset
import com.noircover.app.data.SubjectCenterAnchor
import com.noircover.app.imaging.SegmentationEngine
import com.noircover.app.ui.EditorControlTab
import com.noircover.app.ui.theme.StudioColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

@Composable
fun PrecisionControlDeck(
    crop: IntCropSquare,
    sourceWidth: Int,
    sourceHeight: Int,
    nudgeStep: Int,
    transform: ImageTransform,
    activeTab: EditorControlTab,
    exportConfig: ExportConfig,
    isExporting: Boolean,
    subjectEnabled: Boolean,
    subjectAnchor: SubjectCenterAnchor,
    hasSubjectMask: Boolean,
    subjectEngine: SegmentationEngine?,
    subjectNotFound: Boolean,
    isDetectingSubject: Boolean,
    isCircleSelectMode: Boolean,
    onSelectTab: (EditorControlTab) -> Unit,
    onNudge: (NudgeDirection, Boolean) -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onToggleStep: () -> Unit,
    onCenter: () -> Unit,
    onFitMax: () -> Unit,
    onRotateCcw: () -> Unit,
    onRotateCw: () -> Unit,
    onFlipH: () -> Unit,
    onFlipV: () -> Unit,
    onStraightenStart: () -> Unit,
    onStraightenChanged: (Float) -> Unit,
    onStraightenEnd: () -> Unit,
    onResetStraighten: () -> Unit,
    onResetTransform: () -> Unit,
    onToggleSubjectEnabled: () -> Unit,
    onToggleSubjectAnchor: () -> Unit,
    onAutoDetectSubject: () -> Unit,
    onToggleCircleSelect: () -> Unit,
    onOpenRefineMask: () -> Unit,
    onFitSubject: () -> Unit,
    onCenterSubject: () -> Unit,
    onClearSubject: () -> Unit,
    onExportConfigChanged: (ExportConfig) -> Unit,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
    exportButtonLabel: String? = null
) {
    var showResMenu by remember { mutableStateOf(false) }
    var showFormatMenu by remember { mutableStateOf(false) }
    var showCustomDialog by remember { mutableStateOf(false) }

    val targetSide = exportConfig.resolveTargetSide(crop.side)
    val isUpscaling = targetSide > crop.side
    val transformSummary = transform.compactSummary()

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = StudioColors.Surface,
        tonalElevation = 0.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            // Live monospace coordinates & dimensions HUD.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF121216))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "X: ${crop.x}  Y: ${crop.y}  |  ${crop.side} × ${crop.side} px",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = StudioColors.TextPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Src: $sourceWidth × $sourceHeight",
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontSize = 11.sp,
                        color = StudioColors.TextSecondary
                    ),
                    maxLines = 1
                )
            }

            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            // Slim segmented tab row: Crop | Transform (plus quick Reset when modified).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .background(Color(0xFF151519))
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(StudioColors.SurfaceVariant)
                        .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TabPill(
                        label = "Crop",
                        selected = activeTab == EditorControlTab.CROP,
                        onClick = { onSelectTab(EditorControlTab.CROP) }
                    )
                    TabPill(
                        label = if (transformSummary != null) "Transform · $transformSummary" else "Transform",
                        selected = activeTab == EditorControlTab.TRANSFORM,
                        onClick = { onSelectTab(EditorControlTab.TRANSFORM) }
                    )
                    TabPill(
                        label = if (subjectEnabled && hasSubjectMask) "Subject · ON" else "Subject",
                        selected = activeTab == EditorControlTab.SUBJECT,
                        accentSelected = subjectEnabled,
                        onClick = { onSelectTab(EditorControlTab.SUBJECT) }
                    )
                }

                if (!transform.isIdentity) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onResetTransform)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = "Reset transform",
                            tint = StudioColors.TextSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Reset",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

            // Fixed-height deck body so switching between Crop and Transform never shifts the canvas.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(164.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                when (activeTab) {
                    EditorControlTab.CROP -> {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Left column: 4-way D-pad + 1px/10px toggle pill.
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                DirectionalPad(
                                    onNudge = onNudge,
                                    onHoldStart = onHoldStart,
                                    onHoldEnd = onHoldEnd
                                )
                                StepSizeTogglePill(
                                    currentStep = nudgeStep,
                                    onToggle = onToggleStep
                                )
                            }

                            // Right column: Center/Max, inline Resolution & Format chips, Upscale badge, Export.
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = onCenter,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(38.dp),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (subjectEnabled && hasSubjectMask) {
                                                StudioColors.SubjectCyan.copy(alpha = 0.65f)
                                            } else {
                                                StudioColors.Outline
                                            }
                                        ),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = StudioColors.SurfaceVariant,
                                            contentColor = StudioColors.TextPrimary
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.CenterFocusStrong,
                                            contentDescription = null,
                                            tint = if (subjectEnabled && hasSubjectMask) StudioColors.SubjectCyan else StudioColors.TextPrimary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = if (subjectEnabled && hasSubjectMask) "Center·Obj" else "Center",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    }

                                    OutlinedButton(
                                        onClick = onFitMax,
                                        modifier = Modifier
                                            .weight(0.8f)
                                            .height(38.dp),
                                        shape = RoundedCornerShape(8.dp),
                                        border = BorderStroke(1.dp, StudioColors.Outline),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = StudioColors.SurfaceVariant,
                                            contentColor = StudioColors.TextPrimary
                                        )
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.CropFree,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Max", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                }

                                // Inline Resolution + Format dropdown chips.
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(modifier = Modifier.weight(1.35f)) {
                                        StudioDropdownChip(
                                            label = exportConfig.chipLabel(crop.side),
                                            onClick = { showResMenu = true },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        DropdownMenu(
                                            expanded = showResMenu,
                                            onDismissRequest = { showResMenu = false },
                                            modifier = Modifier.background(StudioColors.SurfaceVariant)
                                        ) {
                                            ResolutionPreset.entries.forEach { preset ->
                                                val text = when (preset) {
                                                    ResolutionPreset.NATIVE -> "Native (${crop.side} × ${crop.side})"
                                                    ResolutionPreset.CUSTOM -> "Custom (${exportConfig.customSize} px)…"
                                                    else -> preset.label
                                                }
                                                DropdownMenuItem(
                                                    text = { Text(text, color = StudioColors.TextPrimary, fontSize = 13.sp) },
                                                    onClick = {
                                                        showResMenu = false
                                                        if (preset == ResolutionPreset.CUSTOM) {
                                                            showCustomDialog = true
                                                        } else {
                                                            onExportConfigChanged(exportConfig.copy(preset = preset))
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    Box(modifier = Modifier.weight(0.75f)) {
                                        StudioDropdownChip(
                                            label = exportConfig.format.label,
                                            onClick = { showFormatMenu = true },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        DropdownMenu(
                                            expanded = showFormatMenu,
                                            onDismissRequest = { showFormatMenu = false },
                                            modifier = Modifier.background(StudioColors.SurfaceVariant)
                                        ) {
                                            ExportFormat.entries.forEach { fmt ->
                                                DropdownMenuItem(
                                                    text = { Text(fmt.label, color = StudioColors.TextPrimary, fontSize = 13.sp) },
                                                    onClick = {
                                                        showFormatMenu = false
                                                        onExportConfigChanged(exportConfig.copy(format = fmt))
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                if (isUpscaling) {
                                    Text(
                                        text = "Upscaling ${crop.side} → $targetSide px  (badge stays vector-sharp)",
                                        color = StudioColors.UpscaleAmber,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                ExportActionButton(
                                    targetSide = targetSide,
                                    formatLabel = exportConfig.format.label,
                                    isExporting = isExporting,
                                    onExport = onExport,
                                    customLabel = exportButtonLabel,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    EditorControlTab.TRANSFORM -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            // Row 1: 4 discrete transform buttons (-90°, +90°, Flip H, Flip V).
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TransformActionButton(
                                    icon = Icons.AutoMirrored.Rounded.RotateLeft,
                                    label = "-90°",
                                    onClick = onRotateCcw,
                                    modifier = Modifier.weight(1f)
                                )
                                TransformActionButton(
                                    icon = Icons.AutoMirrored.Rounded.RotateRight,
                                    label = "+90°",
                                    onClick = onRotateCw,
                                    modifier = Modifier.weight(1f)
                                )
                                TransformActionButton(
                                    icon = Icons.Rounded.Flip,
                                    label = "Flip H",
                                    onClick = onFlipH,
                                    modifier = Modifier.weight(1f)
                                )
                                TransformActionButton(
                                    icon = Icons.Rounded.Flip,
                                    label = "Flip V",
                                    iconRotationDeg = 90f,
                                    onClick = onFlipV,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Row 2: Unified continuous 0°-360° rotation ruler with magnetic snap at 0°/90°/180°/270°.
                            StraightenRuler(
                                angleDegrees = transform.normalizedRotation,
                                onStart = onStraightenStart,
                                onAngleChanged = onStraightenChanged,
                                onEnd = onStraightenEnd,
                                onResetToZero = onResetStraighten,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                            )

                            // Row 3: Reset + Primary Export button.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onResetTransform,
                                    enabled = !transform.isIdentity,
                                    modifier = Modifier
                                        .weight(0.34f)
                                        .height(44.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (!transform.isIdentity) StudioColors.Outline else StudioColors.Outline.copy(alpha = 0.45f)
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = StudioColors.SurfaceVariant,
                                        contentColor = StudioColors.TextPrimary,
                                        disabledContainerColor = StudioColors.Surface,
                                        disabledContentColor = StudioColors.TextSecondary.copy(alpha = 0.5f)
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.RestartAlt,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Reset", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }

                                ExportActionButton(
                                    targetSide = targetSide,
                                    formatLabel = exportConfig.format.label,
                                    isExporting = isExporting,
                                    onExport = onExport,
                                    customLabel = exportButtonLabel,
                                    modifier = Modifier.weight(0.66f)
                                )
                            }
                        }
                    }

                    EditorControlTab.SUBJECT -> {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            // Row 1: Subject ON/OFF pill + Box/Mass anchor pill + status badge.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .height(32.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(
                                                if (subjectEnabled) StudioColors.SubjectCyan else StudioColors.SurfaceVariant
                                            )
                                            .border(
                                                1.dp,
                                                if (subjectEnabled) StudioColors.SubjectCyan else StudioColors.Outline,
                                                RoundedCornerShape(999.dp)
                                            )
                                            .clickable(onClick = onToggleSubjectEnabled)
                                            .padding(horizontal = 12.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = if (subjectEnabled) "Subject: ON" else "Subject: OFF",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (subjectEnabled) StudioColors.Background else StudioColors.TextSecondary,
                                            maxLines = 1
                                        )
                                    }

                                    // Anchor mode toggle pill: Box (bounding box center) vs Mass (centroid).
                                    Row(
                                        modifier = Modifier
                                            .height(32.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(StudioColors.SurfaceVariant)
                                            .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
                                            .clickable(onClick = onToggleSubjectAnchor)
                                            .padding(2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        StepChip("Box", selected = subjectAnchor == SubjectCenterAnchor.BOUNDING_BOX)
                                        StepChip("Mass", selected = subjectAnchor == SubjectCenterAnchor.CENTROID)
                                    }
                                }

                                when {
                                    isDetectingSubject -> {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                color = StudioColors.SubjectCyan,
                                                strokeWidth = 1.8.dp,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = "Scanning",
                                                color = StudioColors.SubjectCyan,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                    subjectNotFound -> {
                                        Text(
                                            text = "No object",
                                            color = StudioColors.UpscaleAmber,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }
                                    subjectEngine != null && hasSubjectMask -> {
                                        Text(
                                            text = subjectEngine.label,
                                            color = StudioColors.SubjectCyan,
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = "Whole image",
                                            color = StudioColors.TextSecondary,
                                            fontSize = 10.5.sp
                                        )
                                    }
                                }
                            }

                            // Row 2: Auto, Circle, Refine, Fit.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                SubjectActionButton(
                                    icon = Icons.Rounded.AutoAwesome,
                                    label = "Auto",
                                    enabled = subjectEnabled && !isDetectingSubject,
                                    active = false,
                                    onClick = onAutoDetectSubject,
                                    modifier = Modifier.weight(1f)
                                )
                                SubjectActionButton(
                                    icon = Icons.Rounded.RadioButtonUnchecked,
                                    label = "Circle",
                                    enabled = subjectEnabled && !isDetectingSubject,
                                    active = isCircleSelectMode,
                                    onClick = onToggleCircleSelect,
                                    modifier = Modifier.weight(1f)
                                )
                                SubjectActionButton(
                                    icon = Icons.Rounded.Brush,
                                    label = "Refine",
                                    enabled = !isDetectingSubject,
                                    active = false,
                                    onClick = onOpenRefineMask,
                                    modifier = Modifier.weight(1f)
                                )
                                SubjectActionButton(
                                    icon = Icons.Rounded.CropFree,
                                    label = "Fit",
                                    enabled = subjectEnabled && hasSubjectMask && !isDetectingSubject,
                                    active = false,
                                    onClick = onFitSubject,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Row 3: Center (subject size-preserving), Clear, and primary Export button.
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedButton(
                                    onClick = onCenterSubject,
                                    enabled = subjectEnabled && !isDetectingSubject,
                                    modifier = Modifier
                                        .weight(0.28f)
                                        .height(44.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        1.dp,
                                        if (subjectEnabled && hasSubjectMask) StudioColors.SubjectCyan.copy(alpha = 0.7f)
                                        else StudioColors.Outline
                                    ),
                                    contentPadding = PaddingValues(horizontal = 4.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = StudioColors.SurfaceVariant,
                                        contentColor = StudioColors.TextPrimary,
                                        disabledContainerColor = StudioColors.Surface,
                                        disabledContentColor = StudioColors.TextSecondary.copy(alpha = 0.5f)
                                    )
                                ) {
                                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text("Center", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }

                                OutlinedButton(
                                    onClick = onClearSubject,
                                    enabled = hasSubjectMask && !isDetectingSubject,
                                    modifier = Modifier
                                        .weight(0.16f)
                                        .height(44.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, StudioColors.Outline),
                                    contentPadding = PaddingValues(horizontal = 2.dp),
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        containerColor = StudioColors.SurfaceVariant,
                                        contentColor = StudioColors.TextPrimary,
                                        disabledContainerColor = StudioColors.Surface,
                                        disabledContentColor = StudioColors.TextSecondary.copy(alpha = 0.45f)
                                    )
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear subject", modifier = Modifier.size(17.dp))
                                }

                                ExportActionButton(
                                    targetSide = targetSide,
                                    formatLabel = exportConfig.format.label,
                                    isExporting = isExporting,
                                    onExport = onExport,
                                    customLabel = exportButtonLabel,
                                    modifier = Modifier.weight(0.56f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCustomDialog) {
        CustomSizeDialog(
            initialSize = exportConfig.customSize,
            onDismiss = { showCustomDialog = false },
            onConfirm = { newSize ->
                showCustomDialog = false
                onExportConfigChanged(
                    exportConfig.copy(
                        preset = ResolutionPreset.CUSTOM,
                        customSize = newSize
                    )
                )
            }
        )
    }
}

@Composable
private fun TabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    accentSelected: Boolean = false
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                when {
                    selected && accentSelected -> StudioColors.SubjectCyan
                    selected -> StudioColors.TextPrimary
                    else -> Color.Transparent
                }
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (selected) StudioColors.Background else StudioColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SubjectActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(42.dp),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(
            1.dp,
            if (active) StudioColors.SubjectCyan else StudioColors.Outline
        ),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (active) StudioColors.SubjectCyan else StudioColors.SurfaceVariant,
            contentColor = if (active) StudioColors.Background else StudioColors.TextPrimary,
            disabledContainerColor = StudioColors.Surface,
            disabledContentColor = StudioColors.TextSecondary.copy(alpha = 0.45f)
        )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun TransformActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconRotationDeg: Float = 0f
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, StudioColors.Outline),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = StudioColors.SurfaceVariant,
            contentColor = StudioColors.TextPrimary
        )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier
                .size(16.dp)
                .then(if (iconRotationDeg != 0f) Modifier.rotate(iconRotationDeg) else Modifier)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun ExportActionButton(
    targetSide: Int,
    formatLabel: String,
    isExporting: Boolean,
    onExport: () -> Unit,
    modifier: Modifier = Modifier,
    customLabel: String? = null
) {
    Button(
        onClick = onExport,
        enabled = !isExporting,
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = StudioColors.TextPrimary,
            contentColor = StudioColors.Background,
            disabledContainerColor = StudioColors.Outline,
            disabledContentColor = StudioColors.TextSecondary
        )
    ) {
        if (isExporting) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = StudioColors.Background
            )
            Spacer(Modifier.width(8.dp))
            Text("Exporting…", fontSize = 13.sp, fontWeight = FontWeight.Bold)
        } else {
            Icon(
                imageVector = Icons.Rounded.FileDownload,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = customLabel ?: "Export $targetSide×$targetSide $formatLabel",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StraightenRuler(
    angleDegrees: Float,
    onStart: () -> Unit,
    onAngleChanged: (Float) -> Unit,
    onEnd: () -> Unit,
    onResetToZero: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val view = LocalView.current
    val textMeasurer = rememberTextMeasurer()
    val pxPerDegree = with(density) { 4.5.dp.toPx() }
    val normalizedAngle = ImageTransform.quantizeAndSnap(angleDegrees, snapToCardinals = false)
    val currentAngle by rememberUpdatedState(normalizedAngle)
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnChange by rememberUpdatedState(onAngleChanged)
    val currentOnEnd by rememberUpdatedState(onEnd)
    val currentView by rememberUpdatedState(view)

    val cardinal = CropGeometry.exactCardinalAngle(normalizedAngle)
    val isZero = cardinal == 0
    val isNonZeroCardinal = cardinal != null && cardinal != 0
    val formatted = String.format(Locale.US, "%.1f°", normalizedAngle)

    val cardinalLabelStyle = remember {
        TextStyle(
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            color = StudioColors.UpscaleAmber
        )
    }
    val cardinalLabels = remember(textMeasurer, cardinalLabelStyle) {
        mapOf(
            0 to textMeasurer.measure("0°", style = cardinalLabelStyle),
            90 to textMeasurer.measure("90°", style = cardinalLabelStyle),
            180 to textMeasurer.measure("180°", style = cardinalLabelStyle),
            270 to textMeasurer.measure("270°", style = cardinalLabelStyle)
        )
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF141418))
            .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "ROTATE",
                color = StudioColors.TextSecondary,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (isZero) Color.Transparent else StudioColors.SurfaceVariant)
                    .border(
                        1.dp,
                        when {
                            isZero -> StudioColors.Outline.copy(alpha = 0.5f)
                            isNonZeroCardinal -> StudioColors.UpscaleAmber.copy(alpha = 0.75f)
                            else -> StudioColors.TextPrimary.copy(alpha = 0.6f)
                        },
                        RoundedCornerShape(999.dp)
                    )
                    .clickable(enabled = !isZero, onClick = onResetToZero)
                    .padding(horizontal = 8.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = formatted,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isZero -> StudioColors.TextSecondary
                            isNonZeroCardinal -> StudioColors.UpscaleAmber
                            else -> StudioColors.TextPrimary
                        }
                    )
                )
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clipToBounds()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startAngle = currentAngle
                        val startX = down.position.x
                        var dragged = false
                        var lastCardinal: Int? = CropGeometry.exactCardinalAngle(startAngle)
                        currentOnStart()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                    ?: event.changes.firstOrNull()
                                if (change == null || !change.pressed) break
                                val dx = change.position.x - startX
                                if (dragged || abs(dx) > 1.5f) {
                                    dragged = true
                                    val rawTarget = startAngle - dx / pxPerDegree
                                    val snapped = ImageTransform.quantizeAndSnap(
                                        rawTarget,
                                        snapToCardinals = true
                                    )
                                    val snappedCardinal = CropGeometry.exactCardinalAngle(snapped)
                                    if (snappedCardinal != null && snappedCardinal != lastCardinal) {
                                        currentView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    lastCardinal = snappedCardinal
                                    currentOnChange(rawTarget)
                                    change.consume()
                                }
                            }
                        } finally {
                            currentOnEnd()
                        }
                    }
                }
        ) {
            val centerX = size.width * 0.5f
            val baseY = size.height - 2.dp.toPx()
            val minorH = 5.dp.toPx()
            val majorH = 9.dp.toPx()
            val cardinalH = 13.dp.toPx()
            val minorStroke = 1.dp.toPx()
            val majorStroke = 1.4.dp.toPx()
            val needleStroke = 2.dp.toPx()
            val needleTopY = 11.dp.toPx().coerceAtMost(baseY - cardinalH)

            val halfVisibleDeg = ((size.width * 0.5f) / pxPerDegree).toInt() + 2
            val startDeg = floor(normalizedAngle).toInt() - halfVisibleDeg
            val endDeg = ceil(normalizedAngle).toInt() + halfVisibleDeg

            for (deg in startDeg..endDeg) {
                val x = centerX + (deg - normalizedAngle) * pxPerDegree
                if (x < -16f || x > size.width + 16f) continue
                val modDeg = ((deg % 360) + 360) % 360
                val isCardinal = modDeg % 90 == 0
                val isMajor = modDeg % 10 == 0
                val tickH = when {
                    isCardinal -> cardinalH
                    isMajor -> majorH
                    else -> minorH
                }
                val tickColor = when {
                    isCardinal -> StudioColors.UpscaleAmber
                    isMajor -> StudioColors.TextPrimary.copy(alpha = 0.8f)
                    else -> StudioColors.TextSecondary.copy(alpha = 0.45f)
                }
                drawLine(
                    color = tickColor,
                    start = Offset(x, baseY),
                    end = Offset(x, baseY - tickH),
                    strokeWidth = if (isCardinal || isMajor) majorStroke else minorStroke,
                    cap = StrokeCap.Round
                )
                if (isCardinal) {
                    val measured = cardinalLabels[modDeg]
                    if (measured != null) {
                        val labelX = x - measured.size.width * 0.5f
                        if (labelX + measured.size.width >= 0f && labelX <= size.width) {
                            drawText(
                                textLayoutResult = measured,
                                topLeft = Offset(labelX, 0f)
                            )
                        }
                    }
                }
            }

            // Centered fixed indicator needle (starts below cardinal labels so text stays crisp).
            drawLine(
                color = if (cardinal != null) StudioColors.UpscaleAmber else StudioColors.TextPrimary,
                start = Offset(centerX, needleTopY.coerceAtLeast(0f)),
                end = Offset(centerX, baseY + 1.dp.toPx()),
                strokeWidth = needleStroke,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun DirectionalPad(
    onNudge: (NudgeDirection, Boolean) -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit
) {
    val btnSize = 36.dp
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        DpadButton(
            icon = Icons.Rounded.KeyboardArrowUp,
            contentDescription = "Nudge up",
            direction = NudgeDirection.UP,
            onNudge = onNudge,
            onHoldStart = onHoldStart,
            onHoldEnd = onHoldEnd,
            modifier = Modifier.size(btnSize)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            DpadButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "Nudge left",
                direction = NudgeDirection.LEFT,
                onNudge = onNudge,
                onHoldStart = onHoldStart,
                onHoldEnd = onHoldEnd,
                modifier = Modifier.size(btnSize)
            )
            Box(
                modifier = Modifier
                    .size(btnSize)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF141418))
                    .border(1.dp, StudioColors.Outline.copy(alpha = 0.45f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(StudioColors.TextSecondary.copy(alpha = 0.6f))
                )
            }
            DpadButton(
                icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Nudge right",
                direction = NudgeDirection.RIGHT,
                onNudge = onNudge,
                onHoldStart = onHoldStart,
                onHoldEnd = onHoldEnd,
                modifier = Modifier.size(btnSize)
            )
        }
        DpadButton(
            icon = Icons.Rounded.KeyboardArrowDown,
            contentDescription = "Nudge down",
            direction = NudgeDirection.DOWN,
            onNudge = onNudge,
            onHoldStart = onHoldStart,
            onHoldEnd = onHoldEnd,
            modifier = Modifier.size(btnSize)
        )
    }
}

@Composable
private fun DpadButton(
    icon: ImageVector,
    contentDescription: String,
    direction: NudgeDirection,
    onNudge: (NudgeDirection, Boolean) -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val currentOnNudge by rememberUpdatedState(onNudge)
    val currentOnHoldStart by rememberUpdatedState(onHoldStart)
    val currentOnHoldEnd by rememberUpdatedState(onHoldEnd)
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (isPressed) StudioColors.SurfacePressed else StudioColors.SurfaceVariant)
            .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
            .pointerInput(direction) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    isPressed = true
                    var repeatStarted = false
                    val holdJob = scope.launch {
                        // Single tap fires immediately; holding past 400ms enters smooth repeat.
                        currentOnNudge(direction, false)
                        delay(400L)
                        repeatStarted = true
                        currentOnHoldStart()
                        val startRepeat = System.currentTimeMillis()
                        while (true) {
                            currentOnNudge(direction, true)
                            val elapsed = System.currentTimeMillis() - startRepeat
                            delay(if (elapsed >= 700L) 35L else 90L)
                        }
                    }
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        holdJob.cancel()
                        isPressed = false
                        if (repeatStarted) {
                            currentOnHoldEnd()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = StudioColors.TextPrimary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun StepSizeTogglePill(
    currentStep: Int,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(StudioColors.SurfaceVariant)
            .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
            .clickable(onClick = onToggle)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StepChip("1px", selected = currentStep == 1)
        StepChip("10px", selected = currentStep == 10)
    }
}

@Composable
private fun StepChip(label: String, selected: Boolean) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) StudioColors.TextPrimary else Color.Transparent)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = if (selected) StudioColors.Background else StudioColors.TextSecondary
        )
    }
}

@Composable
private fun StudioDropdownChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(StudioColors.SurfaceVariant)
            .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(start = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            color = StudioColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Rounded.ArrowDropDown,
            contentDescription = null,
            tint = StudioColors.TextSecondary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun CustomSizeDialog(
    initialSize: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var text by remember { mutableStateOf(initialSize.toString()) }
    val parsed = text.trim().toIntOrNull()
    val isValid = parsed != null && parsed in CUSTOM_SIZE_MIN..CUSTOM_SIZE_MAX

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.Surface,
        title = {
            Text(
                text = "Custom Square Resolution",
                color = StudioColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Enter an even or odd side length between $CUSTOM_SIZE_MIN and $CUSTOM_SIZE_MAX pixels.",
                    color = StudioColors.TextSecondary,
                    fontSize = 12.5.sp
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { value ->
                        if (value.all { it.isDigit() } && value.length <= 4) {
                            text = value
                        }
                    },
                    singleLine = true,
                    isError = text.isNotEmpty() && !isValid,
                    label = { Text("Side (px)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isValid,
                onClick = { parsed?.let(onConfirm) }
            ) {
                Text("Apply", color = if (isValid) StudioColors.TextPrimary else StudioColors.TextSecondary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioColors.TextSecondary)
            }
        }
    )
}
