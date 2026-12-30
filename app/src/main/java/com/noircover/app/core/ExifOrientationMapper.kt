package com.noircover.app.core

/**
 * Exact integer inverse & forward coordinate math for all 8 EXIF orientation tags.
 * Guarantees zero off-by-one drift or out-of-bounds rectangles on odd-dimension photos.
 */
data class RawIntRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object ExifOrientationMapper {
    const val ORIENTATION_UNDEFINED = 0
    const val ORIENTATION_NORMAL = 1
    const val ORIENTATION_FLIP_HORIZONTAL = 2
    const val ORIENTATION_ROTATE_180 = 3
    const val ORIENTATION_FLIP_VERTICAL = 4
    const val ORIENTATION_TRANSPOSE = 5
    const val ORIENTATION_ROTATE_90 = 6
    const val ORIENTATION_TRANSVERSE = 7
    const val ORIENTATION_ROTATE_270 = 8

    fun normalize(orientation: Int): Int = when (orientation) {
        ORIENTATION_NORMAL,
        ORIENTATION_FLIP_HORIZONTAL,
        ORIENTATION_ROTATE_180,
        ORIENTATION_FLIP_VERTICAL,
        ORIENTATION_TRANSPOSE,
        ORIENTATION_ROTATE_90,
        ORIENTATION_TRANSVERSE,
        ORIENTATION_ROTATE_270 -> orientation
        else -> ORIENTATION_NORMAL
    }

    /**
     * Exact dihedral group composition: applying [before] then [after] equals
     * applying compose(after, before).
     */
    fun compose(after: Int, before: Int): Int {
        val m1 = toMatrix(normalize(after))
        val m2 = toMatrix(normalize(before))
        val a = m1[0] * m2[0] + m1[1] * m2[2]
        val b = m1[0] * m2[1] + m1[1] * m2[3]
        val c = m1[2] * m2[0] + m1[3] * m2[2]
        val d = m1[2] * m2[1] + m1[3] * m2[3]
        return fromMatrix(a, b, c, d)
    }

    private fun toMatrix(orientation: Int): IntArray = when (orientation) {
        ORIENTATION_NORMAL -> intArrayOf(1, 0, 0, 1)
        ORIENTATION_FLIP_HORIZONTAL -> intArrayOf(-1, 0, 0, 1)
        ORIENTATION_ROTATE_180 -> intArrayOf(-1, 0, 0, -1)
        ORIENTATION_FLIP_VERTICAL -> intArrayOf(1, 0, 0, -1)
        ORIENTATION_TRANSPOSE -> intArrayOf(0, 1, 1, 0)
        ORIENTATION_ROTATE_90 -> intArrayOf(0, -1, 1, 0)
        ORIENTATION_TRANSVERSE -> intArrayOf(0, -1, -1, 0)
        ORIENTATION_ROTATE_270 -> intArrayOf(0, 1, -1, 0)
        else -> intArrayOf(1, 0, 0, 1)
    }

    private fun fromMatrix(a: Int, b: Int, c: Int, d: Int): Int = when {
        a == 1 && b == 0 && c == 0 && d == 1 -> ORIENTATION_NORMAL
        a == -1 && b == 0 && c == 0 && d == 1 -> ORIENTATION_FLIP_HORIZONTAL
        a == -1 && b == 0 && c == 0 && d == -1 -> ORIENTATION_ROTATE_180
        a == 1 && b == 0 && c == 0 && d == -1 -> ORIENTATION_FLIP_VERTICAL
        a == 0 && b == 1 && c == 1 && d == 0 -> ORIENTATION_TRANSPOSE
        a == 0 && b == -1 && c == 1 && d == 0 -> ORIENTATION_ROTATE_90
        a == 0 && b == -1 && c == -1 && d == 0 -> ORIENTATION_TRANSVERSE
        a == 0 && b == 1 && c == -1 && d == 0 -> ORIENTATION_ROTATE_270
        else -> error("Invalid dihedral matrix: [$a, $b; $c, $d]")
    }

    fun swapsDimensions(orientation: Int): Boolean = when (orientation) {
        ORIENTATION_TRANSPOSE,
        ORIENTATION_ROTATE_90,
        ORIENTATION_TRANSVERSE,
        ORIENTATION_ROTATE_270 -> true
        else -> false
    }

    fun isIdentity(orientation: Int): Boolean =
        orientation == ORIENTATION_UNDEFINED || orientation == ORIENTATION_NORMAL

    fun displayDimensions(rawW: Int, rawH: Int, orientation: Int): Pair<Int, Int> {
        require(rawW > 0 && rawH > 0) { "Raw dimensions must be positive: ${rawW}x$rawH" }
        return if (swapsDimensions(orientation)) rawH to rawW else rawW to rawH
    }

    /**
     * Maps a post-EXIF integer rectangle into raw (pre-EXIF) sensor coordinates
     * suitable for BitmapRegionDecoder.decodeRegion().
     */
    fun mapDisplayRectToRawRect(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        rawW: Int,
        rawH: Int,
        orientation: Int
    ): RawIntRect {
        val (displayW, displayH) = displayDimensions(rawW, rawH, orientation)
        require(width > 0 && height > 0 && x >= 0 && y >= 0 && x + width <= displayW && y + height <= displayH) {
            "Rect ($x, $y, ${width}x$height) exceeds display bounds ${displayW}x$displayH (orientation=$orientation)"
        }

        val rect = when (orientation) {
            ORIENTATION_UNDEFINED, ORIENTATION_NORMAL ->
                RawIntRect(x, y, x + width, y + height)

            ORIENTATION_FLIP_HORIZONTAL ->
                RawIntRect(rawW - (x + width), y, rawW - x, y + height)

            ORIENTATION_ROTATE_180 ->
                RawIntRect(rawW - (x + width), rawH - (y + height), rawW - x, rawH - y)

            ORIENTATION_FLIP_VERTICAL ->
                RawIntRect(x, rawH - (y + height), x + width, rawH - y)

            ORIENTATION_TRANSPOSE ->
                RawIntRect(y, x, y + height, x + width)

            ORIENTATION_ROTATE_90 ->
                RawIntRect(y, rawH - (x + width), y + height, rawH - x)

            ORIENTATION_TRANSVERSE ->
                RawIntRect(rawW - (y + height), rawH - (x + width), rawW - y, rawH - x)

            ORIENTATION_ROTATE_270 ->
                RawIntRect(rawW - (y + height), x, rawW - y, x + width)

            else -> RawIntRect(x, y, x + width, y + height)
        }

        val expectedW = if (swapsDimensions(orientation)) height else width
        val expectedH = if (swapsDimensions(orientation)) width else height
        check(rect.left >= 0 && rect.top >= 0 && rect.right <= rawW && rect.bottom <= rawH) {
            "Mapped raw rect $rect out of raw bounds ${rawW}x$rawH"
        }
        check(rect.width == expectedW && rect.height == expectedH) {
            "Mapped raw rect $rect does not match expected ${expectedW}x$expectedH"
        }
        return rect
    }

    /**
     * Maps a post-EXIF integer crop square into raw (pre-EXIF) sensor coordinates
     * suitable for BitmapRegionDecoder.decodeRegion().
     *
     * Always produces an exact side x side rectangle strictly within [0..rawW] x [0..rawH].
     */
    fun mapDisplayCropToRawRect(
        crop: IntCropSquare,
        rawW: Int,
        rawH: Int,
        orientation: Int
    ): RawIntRect = mapDisplayRectToRawRect(
        x = crop.x,
        y = crop.y,
        width = crop.side,
        height = crop.side,
        rawW = rawW,
        rawH = rawH,
        orientation = orientation
    )

    /**
     * Maps a 1:1 crop square across a discrete rotation/flip action to preserve the framed subject.
     */
    fun transformCropSquare(
        crop: IntCropSquare,
        displayW: Int,
        displayH: Int,
        actionOrientation: Int
    ): IntCropSquare = when (normalize(actionOrientation)) {
        ORIENTATION_ROTATE_90 -> IntCropSquare(
            x = displayH - (crop.y + crop.side),
            y = crop.x,
            side = crop.side
        )
        ORIENTATION_ROTATE_270 -> IntCropSquare(
            x = crop.y,
            y = displayW - (crop.x + crop.side),
            side = crop.side
        )
        ORIENTATION_FLIP_HORIZONTAL -> IntCropSquare(
            x = displayW - (crop.x + crop.side),
            y = crop.y,
            side = crop.side
        )
        ORIENTATION_FLIP_VERTICAL -> IntCropSquare(
            x = crop.x,
            y = displayH - (crop.y + crop.side),
            side = crop.side
        )
        ORIENTATION_ROTATE_180 -> IntCropSquare(
            x = displayW - (crop.x + crop.side),
            y = displayH - (crop.y + crop.side),
            side = crop.side
        )
        ORIENTATION_TRANSPOSE -> IntCropSquare(
            x = crop.y,
            y = crop.x,
            side = crop.side
        )
        ORIENTATION_TRANSVERSE -> IntCropSquare(
            x = displayH - (crop.y + crop.side),
            y = displayW - (crop.x + crop.side),
            side = crop.side
        )
        else -> crop
    }

    /**
     * Exact integer byte permutation implementing forward EXIF orientation for luma buffers.
     *
     * Returns (orientedBytes, (displayW, displayH)).
     */
    fun transformBytesForward(
        rawBytes: ByteArray,
        rawW: Int,
        rawH: Int,
        orientation: Int
    ): Pair<ByteArray, Pair<Int, Int>> {
        require(rawBytes.size == rawW * rawH) {
            "Byte array size ${rawBytes.size} != ${rawW}x$rawH"
        }
        val (displayW, displayH) = displayDimensions(rawW, rawH, orientation)
        if (isIdentity(orientation)) {
            return rawBytes.copyOf() to (displayW to displayH)
        }

        val out = ByteArray(rawBytes.size)
        when (orientation) {
            ORIENTATION_FLIP_HORIZONTAL -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = ry * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + (rawW - 1 - rx)] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_180 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = (rawH - 1 - ry) * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + (rawW - 1 - rx)] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_FLIP_VERTICAL -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = (rawH - 1 - ry) * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + rx] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_TRANSPOSE -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    for (rx in 0 until rawW) {
                        out[rx * displayW + ry] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_90 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dx = rawH - 1 - ry
                    for (rx in 0 until rawW) {
                        out[rx * displayW + dx] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_TRANSVERSE -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dx = rawH - 1 - ry
                    for (rx in 0 until rawW) {
                        val dy = rawW - 1 - rx
                        out[dy * displayW + dx] = rawBytes[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_270 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    for (rx in 0 until rawW) {
                        val dy = rawW - 1 - rx
                        out[dy * displayW + ry] = rawBytes[srcRow + rx]
                    }
                }
            }

            else -> return rawBytes.copyOf() to (displayW to displayH)
        }
        return out to (displayW to displayH)
    }

    /**
     * Exact integer pixel permutation implementing forward EXIF orientation
     * (zero floating-point Matrix interpolation or rounding drift).
     *
     * Returns (orientedPixels, (displayW, displayH)).
     */
    fun transformPixelsForward(
        rawPixels: IntArray,
        rawW: Int,
        rawH: Int,
        orientation: Int
    ): Pair<IntArray, Pair<Int, Int>> {
        require(rawPixels.size == rawW * rawH) {
            "Pixel array size ${rawPixels.size} != ${rawW}x$rawH"
        }
        val (displayW, displayH) = displayDimensions(rawW, rawH, orientation)
        if (isIdentity(orientation)) {
            return rawPixels.copyOf() to (displayW to displayH)
        }

        val out = IntArray(rawPixels.size)
        when (orientation) {
            ORIENTATION_FLIP_HORIZONTAL -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = ry * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + (rawW - 1 - rx)] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_180 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = (rawH - 1 - ry) * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + (rawW - 1 - rx)] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_FLIP_VERTICAL -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dstRow = (rawH - 1 - ry) * displayW
                    for (rx in 0 until rawW) {
                        out[dstRow + rx] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_TRANSPOSE -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    for (rx in 0 until rawW) {
                        out[rx * displayW + ry] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_90 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dx = rawH - 1 - ry
                    for (rx in 0 until rawW) {
                        out[rx * displayW + dx] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_TRANSVERSE -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    val dx = rawH - 1 - ry
                    for (rx in 0 until rawW) {
                        val dy = rawW - 1 - rx
                        out[dy * displayW + dx] = rawPixels[srcRow + rx]
                    }
                }
            }

            ORIENTATION_ROTATE_270 -> {
                for (ry in 0 until rawH) {
                    val srcRow = ry * rawW
                    for (rx in 0 until rawW) {
                        val dy = rawW - 1 - rx
                        out[dy * displayW + ry] = rawPixels[srcRow + rx]
                    }
                }
            }

            else -> return rawPixels.copyOf() to (displayW to displayH)
        }
        return out to (displayW to displayH)
    }
}
