package com.noircover.app.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Canonical unified image transform state layered on top of the source image's post-EXIF orientation.
 * - [isFlippedHorizontal]: optional horizontal reflection applied before rotation.
 * - [rotationDegrees]: continuous clockwise rotation in [0.0°, 360.0°) quantized to 0.1°.
 *
 * Every exact cardinal angle (0°, 90°, 180°, 270°) maps bijectively onto one of the 8 lossless
 * dihedral EXIF orientations via [losslessDiscreteOrientation], preserving zero-resample export.
 */
data class ImageTransform(
    val isFlippedHorizontal: Boolean = false,
    val rotationDegrees: Float = 0f
) {
    val normalizedRotation: Float
        get() = quantizeAndSnap(rotationDegrees, snapToCardinals = false)

    val exactCardinalAngle: Int?
        get() = CropGeometry.exactCardinalAngle(normalizedRotation)

    val isRotationZero: Boolean
        get() = exactCardinalAngle == 0

    val isLossless: Boolean
        get() = exactCardinalAngle != null

    val isIdentity: Boolean
        get() = !isFlippedHorizontal && isRotationZero

    val baseFlipOrientation: Int
        get() = if (isFlippedHorizontal) {
            ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL
        } else {
            ExifOrientationMapper.ORIENTATION_NORMAL
        }

    val losslessDiscreteOrientation: Int
        get() {
            val cardinal = exactCardinalAngle ?: 0
            return if (!isFlippedHorizontal) {
                when (cardinal) {
                    90 -> ExifOrientationMapper.ORIENTATION_ROTATE_90
                    180 -> ExifOrientationMapper.ORIENTATION_ROTATE_180
                    270 -> ExifOrientationMapper.ORIENTATION_ROTATE_270
                    else -> ExifOrientationMapper.ORIENTATION_NORMAL
                }
            } else {
                when (cardinal) {
                    90 -> ExifOrientationMapper.ORIENTATION_TRANSVERSE
                    180 -> ExifOrientationMapper.ORIENTATION_FLIP_VERTICAL
                    270 -> ExifOrientationMapper.ORIENTATION_TRANSPOSE
                    else -> ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL
                }
            }
        }

    fun cardinalDimensions(sourceW: Int, sourceH: Int): Pair<Int, Int> {
        val cardinal = exactCardinalAngle
        return if (cardinal == 90 || cardinal == 270) {
            sourceH to sourceW
        } else {
            sourceW to sourceH
        }
    }

    fun withRotate90Cw(): ImageTransform = copy(
        rotationDegrees = quantizeAndSnap(normalizedRotation + 90f, snapToCardinals = false)
    )

    fun withRotate90Ccw(): ImageTransform = copy(
        rotationDegrees = quantizeAndSnap(normalizedRotation - 90f, snapToCardinals = false)
    )

    fun withFlipHorizontal(): ImageTransform = copy(
        isFlippedHorizontal = !isFlippedHorizontal,
        rotationDegrees = quantizeAndSnap(-normalizedRotation, snapToCardinals = false)
    )

    fun withFlipVertical(): ImageTransform = copy(
        isFlippedHorizontal = !isFlippedHorizontal,
        rotationDegrees = quantizeAndSnap(180f - normalizedRotation, snapToCardinals = false)
    )

    fun withRotation(degrees: Float, snapToCardinals: Boolean = false): ImageTransform = copy(
        rotationDegrees = quantizeAndSnap(degrees, snapToCardinals = snapToCardinals)
    )

    fun compactSummary(): String? {
        if (isIdentity) return null
        val cardinal = exactCardinalAngle
        if (isFlippedHorizontal && cardinal == 0) return "Flip H"
        if (isFlippedHorizontal && cardinal == 180) return "Flip V"

        val parts = mutableListOf<String>()
        if (cardinal != 0) {
            val angleLabel = when (cardinal) {
                90 -> "90°"
                180 -> "180°"
                270 -> "270°"
                else -> String.format(Locale.US, "%.1f°", normalizedRotation)
            }
            parts += angleLabel
        }
        if (isFlippedHorizontal) {
            parts += "Flip H"
        }
        return parts.joinToString(" · ")
    }

    companion object {
        const val MAGNETIC_SNAP_THRESHOLD_DEG = 1.0f
        val CARDINAL_ANGLES = floatArrayOf(0f, 90f, 180f, 270f)

        fun wrap360(degrees: Float): Float {
            if (!degrees.isFinite()) return 0f
            val w = ((degrees % 360f) + 360f) % 360f
            return if (w >= 359.95f || w < 0.05f) 0f else w
        }

        fun quantizeAndSnap(degrees: Float, snapToCardinals: Boolean): Float {
            if (!degrees.isFinite()) return 0f
            val wrapped = ((degrees % 360f) + 360f) % 360f
            if (snapToCardinals) {
                val threshold = MAGNETIC_SNAP_THRESHOLD_DEG + 1e-4f
                for (cardinal in CARDINAL_ANGLES) {
                    val dist = if (cardinal == 0f) {
                        minOf(wrapped, 360f - wrapped)
                    } else {
                        abs(wrapped - cardinal)
                    }
                    if (dist <= threshold) return cardinal
                }
            }
            val rounded = ((wrapped * 10f).roundToInt() / 10f) % 360f
            return if (rounded < 0.05f || rounded >= 359.95f) 0f else rounded
        }
    }
}
