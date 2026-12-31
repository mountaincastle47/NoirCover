package com.noircover.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noircover.app.data.CUSTOM_SIZE_MAX
import com.noircover.app.data.CUSTOM_SIZE_MIN
import com.noircover.app.data.ExportConfig
import com.noircover.app.data.ExportFormat
import com.noircover.app.data.PickerPreferences
import com.noircover.app.data.PrimaryPickerMode
import com.noircover.app.data.ResolutionPreset
import com.noircover.app.data.SubjectCenterAnchor
import com.noircover.app.data.SubjectPreferences
import com.noircover.app.imaging.ExternalGalleryApp
import com.noircover.app.ui.theme.StudioColors

@Composable
fun SettingsDialog(
    currentDefaults: ExportConfig,
    currentPickerPreferences: PickerPreferences,
    currentSubjectPreferences: SubjectPreferences,
    installedGalleries: List<ExternalGalleryApp>,
    onDismiss: () -> Unit,
    onSave: (ExportConfig, PickerPreferences, SubjectPreferences) -> Unit
) {
    var selectedPickerMode by remember { mutableStateOf(currentPickerPreferences.primaryMode) }
    var selectedGalleryPkg by remember { mutableStateOf(currentPickerPreferences.preferredGalleryPackage) }
    var selectedGalleryLabel by remember { mutableStateOf(currentPickerPreferences.preferredGalleryLabel) }
    var showGalleryMenu by remember { mutableStateOf(false) }

    var subjectEnabledDefault by remember { mutableStateOf(currentSubjectPreferences.enabledByDefault) }
    var subjectAnchorDefault by remember { mutableStateOf(currentSubjectPreferences.defaultAnchor) }

    var selectedPreset by remember { mutableStateOf(currentDefaults.preset) }
    var customText by remember { mutableStateOf(currentDefaults.customSize.toString()) }
    var selectedFormat by remember { mutableStateOf(currentDefaults.format) }

    val parsedCustom = customText.trim().toIntOrNull()
    val customValid = selectedPreset != ResolutionPreset.CUSTOM ||
        (parsedCustom != null && parsedCustom in CUSTOM_SIZE_MIN..CUSTOM_SIZE_MAX)

    val currentGalleryDisplay = remember(selectedGalleryPkg, selectedGalleryLabel, installedGalleries) {
        if (selectedGalleryPkg == null) {
            "Ask every time (Chooser)"
        } else {
            val installed = installedGalleries.firstOrNull { it.packageName == selectedGalleryPkg }
            if (installed != null) {
                installed.label
            } else {
                val savedName = selectedGalleryLabel ?: selectedGalleryPkg
                "$savedName (uninstalled — will ask)"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.Surface,
        title = {
            Text(
                text = "Settings",
                color = StudioColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Section 1: Image Picker
                Text(
                    text = "Image Picker",
                    color = StudioColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Choose what opens when you tap the gallery button.",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.5.sp
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    PrimaryPickerMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedPickerMode = mode }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedPickerMode == mode,
                                onClick = { selectedPickerMode = mode },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = StudioColors.TextPrimary,
                                    unselectedColor = StudioColors.TextSecondary
                                )
                            )
                            Text(
                                text = mode.label,
                                color = StudioColors.TextPrimary,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                if (selectedPickerMode == PrimaryPickerMode.EXTERNAL_GALLERY) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Preferred Gallery App",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(StudioColors.SurfaceVariant)
                                    .border(1.dp, StudioColors.Outline, RoundedCornerShape(8.dp))
                                    .clickable { showGalleryMenu = true }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = currentGalleryDisplay,
                                    color = StudioColors.TextPrimary,
                                    fontSize = 12.5.sp,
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

                            DropdownMenu(
                                expanded = showGalleryMenu,
                                onDismissRequest = { showGalleryMenu = false },
                                modifier = Modifier.background(StudioColors.SurfaceVariant)
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Ask every time (Chooser)",
                                            color = StudioColors.TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    onClick = {
                                        showGalleryMenu = false
                                        selectedGalleryPkg = null
                                        selectedGalleryLabel = null
                                    }
                                )
                                installedGalleries.forEach { app ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = app.label,
                                                color = StudioColors.TextPrimary,
                                                fontSize = 13.sp
                                            )
                                        },
                                        onClick = {
                                            showGalleryMenu = false
                                            selectedGalleryPkg = app.packageName
                                            selectedGalleryLabel = app.label
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

                // Section 2: Subject Detection
                Text(
                    text = "Subject Detection",
                    color = StudioColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { subjectEnabledDefault = !subjectEnabledDefault }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "Auto Subject Detection",
                            color = StudioColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Detect & center on the main object when opening photos and during Batch Export All.",
                            color = StudioColors.TextSecondary,
                            fontSize = 11.sp,
                            lineHeight = 15.sp
                        )
                    }
                    Switch(
                        checked = subjectEnabledDefault,
                        onCheckedChange = { subjectEnabledDefault = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = StudioColors.Background,
                            checkedTrackColor = StudioColors.SubjectCyan,
                            uncheckedThumbColor = StudioColors.TextSecondary,
                            uncheckedTrackColor = StudioColors.SurfaceVariant
                        )
                    )
                }
                Text(
                    text = "Default Center Anchor",
                    color = StudioColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    SubjectCenterAnchor.entries.forEach { anchor ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { subjectAnchorDefault = anchor }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = subjectAnchorDefault == anchor,
                                onClick = { subjectAnchorDefault = anchor },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = StudioColors.SubjectCyan,
                                    unselectedColor = StudioColors.TextSecondary
                                )
                            )
                            Text(
                                text = if (anchor == SubjectCenterAnchor.BOUNDING_BOX) {
                                    "Bounding-Box Center (default)"
                                } else {
                                    "Pixel Center-of-Mass (Centroid)"
                                },
                                color = StudioColors.TextPrimary,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = StudioColors.Outline)

                // Section 3: Export Defaults
                Text(
                    text = "Export Defaults",
                    color = StudioColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Applied automatically whenever a new session starts.",
                    color = StudioColors.TextSecondary,
                    fontSize = 11.5.sp
                )

                Text(
                    text = "Default Resolution",
                    color = StudioColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ResolutionPreset.entries.forEach { preset ->
                        val label = when (preset) {
                            ResolutionPreset.NATIVE -> "Native Cropped (exact side × side)"
                            ResolutionPreset.CUSTOM -> "Custom Square (even or odd)"
                            else -> preset.label
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedPreset = preset }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedPreset == preset,
                                onClick = { selectedPreset = preset },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = StudioColors.TextPrimary,
                                    unselectedColor = StudioColors.TextSecondary
                                )
                            )
                            Text(
                                text = label,
                                color = StudioColors.TextPrimary,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }

                if (selectedPreset == ResolutionPreset.CUSTOM) {
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { v ->
                            if (v.all { it.isDigit() } && v.length <= 4) customText = v
                        },
                        label = { Text("Custom side ($CUSTOM_SIZE_MIN–$CUSTOM_SIZE_MAX px)") },
                        singleLine = true,
                        isError = !customValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(2.dp))

                Text(
                    text = "Default Format",
                    color = StudioColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ExportFormat.entries.forEach { fmt ->
                        val selected = selectedFormat == fmt
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    if (selected) StudioColors.TextPrimary else StudioColors.SurfaceVariant
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (selected) StudioColors.TextPrimary else StudioColors.Outline,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable { selectedFormat = fmt }
                                .padding(vertical = 9.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = fmt.label,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (selected) StudioColors.Background else StudioColors.TextPrimary
                            )
                        }
                    }
                }

                Text(
                    text = when (selectedFormat) {
                        ExportFormat.PNG -> "PNG: lossless archival quality."
                        ExportFormat.JPEG -> "JPEG: 95% quality, compact file size."
                        ExportFormat.WEBP -> "WebP: lossless on Android 11+, 95% on older versions."
                    },
                    color = StudioColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        },
        confirmButton = {
            Button(
                enabled = customValid,
                onClick = {
                    val savedConfig = ExportConfig(
                        preset = selectedPreset,
                        customSize = parsedCustom?.coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)
                            ?: currentDefaults.customSize,
                        format = selectedFormat
                    )
                    val savedPicker = PickerPreferences(
                        primaryMode = selectedPickerMode,
                        preferredGalleryPackage = selectedGalleryPkg,
                        preferredGalleryLabel = selectedGalleryLabel
                    )
                    val savedSubject = SubjectPreferences(
                        enabledByDefault = subjectEnabledDefault,
                        defaultAnchor = subjectAnchorDefault
                    )
                    onSave(savedConfig, savedPicker, savedSubject)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioColors.TextPrimary,
                    contentColor = StudioColors.Background
                )
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = StudioColors.TextSecondary)
            }
        }
    )
}
