package com.noircover.app.data

import android.graphics.Bitmap
import android.net.Uri

const val CUSTOM_SIZE_MIN = 256
const val CUSTOM_SIZE_MAX = 6000
const val DEFAULT_CUSTOM_SIZE = 2000

enum class ResolutionPreset(val label: String, val shortLabel: String, val fixedSide: Int?) {
    NATIVE("Native", "Native", null),
    P1400("1400 × 1400", "1400", 1400),
    P2048("2048 × 2048", "2048", 2048),
    P3000("3000 × 3000", "3000", 3000),
    CUSTOM("Custom", "Custom", null)
}

enum class ExportFormat(val label: String, val extension: String, val mimeType: String) {
    PNG("PNG", "png", "image/png"),
    JPEG("JPEG", "jpg", "image/jpeg"),
    WEBP("WebP", "webp", "image/webp")
}

data class ExportConfig(
    val preset: ResolutionPreset = ResolutionPreset.NATIVE,
    val customSize: Int = DEFAULT_CUSTOM_SIZE,
    val format: ExportFormat = ExportFormat.PNG
) {
    fun resolveTargetSide(croppedSide: Int): Int = when (preset) {
        ResolutionPreset.NATIVE -> croppedSide
        ResolutionPreset.CUSTOM -> customSize.coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)
        else -> preset.fixedSide ?: croppedSide
    }

    fun chipLabel(croppedSide: Int?): String = when (preset) {
        ResolutionPreset.NATIVE -> if (croppedSide != null) "Native (${croppedSide}px)" else "Native"
        ResolutionPreset.CUSTOM -> "${customSize.coerceIn(CUSTOM_SIZE_MIN, CUSTOM_SIZE_MAX)}px"
        else -> "${preset.shortLabel}px"
    }
}

enum class PrimaryPickerMode(val label: String) {
    EXTERNAL_GALLERY("External Gallery App"),
    SYSTEM_PHOTO_PICKER("System Photo Picker")
}

data class PickerPreferences(
    val primaryMode: PrimaryPickerMode = PrimaryPickerMode.EXTERNAL_GALLERY,
    val preferredGalleryPackage: String? = null,
    val preferredGalleryLabel: String? = null
)

enum class SubjectCenterAnchor(val label: String, val shortLabel: String) {
    BOUNDING_BOX("Bounding-Box Center", "Box"),
    CENTROID("Pixel Center-of-Mass", "Mass")
}

data class SubjectPreferences(
    val enabledByDefault: Boolean = true,
    val defaultAnchor: SubjectCenterAnchor = SubjectCenterAnchor.BOUNDING_BOX
)

data class ExportResult(
    val uri: Uri,
    val displayName: String,
    val sidePx: Int,
    val format: ExportFormat,
    val fileSizeBytes: Long,
    val previewBitmap: Bitmap
)
