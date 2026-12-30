package com.noircover.app

import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ExifOrientationMapper
import com.noircover.app.core.IntCropSquare
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifOrientationMapperTest {

    @Test
    fun allEightOrientations_exactPixelRoundTripOnOddDimensions() {
        val rawShapes = listOf(
            37 to 23,
            23 to 41,
            51 to 35,
            31 to 31
        )
        val orientations = listOf(
            ExifOrientationMapper.ORIENTATION_NORMAL,
            ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL,
            ExifOrientationMapper.ORIENTATION_ROTATE_180,
            ExifOrientationMapper.ORIENTATION_FLIP_VERTICAL,
            ExifOrientationMapper.ORIENTATION_TRANSPOSE,
            ExifOrientationMapper.ORIENTATION_ROTATE_90,
            ExifOrientationMapper.ORIENTATION_TRANSVERSE,
            ExifOrientationMapper.ORIENTATION_ROTATE_270
        )

        for ((rawW, rawH) in rawShapes) {
            // Assign every pixel a unique integer ID so even a 1px shift or flip fails immediately.
            val rawPixels = IntArray(rawW * rawH) { idx -> 0xFF000000.toInt() or (idx + 1) }

            for (orientation in orientations) {
                val (displayW, displayH) = ExifOrientationMapper.displayDimensions(rawW, rawH, orientation)
                val (fullOriented, dims) = ExifOrientationMapper.transformPixelsForward(
                    rawPixels = rawPixels,
                    rawW = rawW,
                    rawH = rawH,
                    orientation = orientation
                )
                assertEquals(displayW, dims.first)
                assertEquals(displayH, dims.second)

                val maxSide = minOf(displayW, displayH)
                val oddSide = if (maxSide % 2 == 1) maxSide else maxSide - 1
                val testCrops = listOf(
                    CropGeometry.initialCrop(displayW, displayH),
                    IntCropSquare(0, 0, oddSide),
                    IntCropSquare(displayW - oddSide, displayH - oddSide, oddSide),
                    IntCropSquare(1, 2, (maxSide / 2).coerceAtLeast(1) or 1)
                )

                for (crop in testCrops) {
                    val safeCrop = CropGeometry.clamp(crop, displayW, displayH)
                    val rawRect = ExifOrientationMapper.mapDisplayCropToRawRect(
                        crop = safeCrop,
                        rawW = rawW,
                        rawH = rawH,
                        orientation = orientation
                    )

                    assertTrue(rawRect.left >= 0 && rawRect.top >= 0)
                    assertTrue(rawRect.right <= rawW && rawRect.bottom <= rawH)
                    assertEquals(safeCrop.side, rawRect.width)
                    assertEquals(safeCrop.side, rawRect.height)

                    // Path A: Crop raw region first, then apply forward EXIF permutation.
                    val rawSub = extractSub(rawPixels, rawW, rawRect.left, rawRect.top, rawRect.width, rawRect.height)
                    val (orientedSub, subDims) = ExifOrientationMapper.transformPixelsForward(
                        rawPixels = rawSub,
                        rawW = rawRect.width,
                        rawH = rawRect.height,
                        orientation = orientation
                    )
                    assertEquals(safeCrop.side, subDims.first)
                    assertEquals(safeCrop.side, subDims.second)

                    // Path B: Transform full raw image first, then crop display square.
                    val expectedSub = extractSub(fullOriented, displayW, safeCrop.x, safeCrop.y, safeCrop.side, safeCrop.side)

                    assertArrayEquals(
                        "Mismatch for raw=${rawW}x$rawH orient=$orientation crop=$safeCrop rawRect=$rawRect",
                        expectedSub,
                        orientedSub
                    )
                }
            }
        }
    }

    @Test
    fun largeOddDimensions_boundsAndSideExactness() {
        val cases = listOf(
            Pair(1001, 1001),
            Pair(1921, 1081),
            Pair(777, 1333),
            Pair(3001, 2001)
        )
        for ((rawW, rawH) in cases) {
            for (orientation in 1..8) {
                val (dw, dh) = ExifOrientationMapper.displayDimensions(rawW, rawH, orientation)
                val crop = CropGeometry.centerPreservingSize(
                    IntCropSquare(0, 0, minOf(dw, dh) - 123),
                    dw,
                    dh
                )
                val rect = ExifOrientationMapper.mapDisplayCropToRawRect(crop, rawW, rawH, orientation)
                assertTrue(rect.left >= 0 && rect.top >= 0 && rect.right <= rawW && rect.bottom <= rawH)
                assertEquals(crop.side, rect.width)
                assertEquals(crop.side, rect.height)
            }
        }
    }

    @Test
    fun compose_all64PairsMatchSequentialPixelTransformOnOddDimensions() {
        val rawW = 29
        val rawH = 19
        val rawPixels = IntArray(rawW * rawH) { idx -> 0xFF000000.toInt() or (idx + 1) }

        for (before in 1..8) {
            val (midPixels, midDims) = ExifOrientationMapper.transformPixelsForward(
                rawPixels = rawPixels,
                rawW = rawW,
                rawH = rawH,
                orientation = before
            )
            for (after in 1..8) {
                val (seqPixels, seqDims) = ExifOrientationMapper.transformPixelsForward(
                    rawPixels = midPixels,
                    rawW = midDims.first,
                    rawH = midDims.second,
                    orientation = after
                )
                val composed = ExifOrientationMapper.compose(after = after, before = before)
                val (compPixels, compDims) = ExifOrientationMapper.transformPixelsForward(
                    rawPixels = rawPixels,
                    rawW = rawW,
                    rawH = rawH,
                    orientation = composed
                )

                assertEquals("Dims mismatch for after=$after before=$before composed=$composed", seqDims, compDims)
                assertArrayEquals(
                    "Pixel mismatch for after=$after before=$before composed=$composed",
                    seqPixels,
                    compPixels
                )
            }
        }
    }

    @Test
    fun mapDisplayRectToRawRect_nonSquareOddRectsAll8Orientations() {
        val rawW = 37
        val rawH = 23
        val rawPixels = IntArray(rawW * rawH) { idx -> 0xFF000000.toInt() or (idx + 1) }

        for (orientation in 1..8) {
            val (displayW, displayH) = ExifOrientationMapper.displayDimensions(rawW, rawH, orientation)
            val (fullOriented, _) = ExifOrientationMapper.transformPixelsForward(rawPixels, rawW, rawH, orientation)

            val rectX = 3
            val rectY = 2
            val rectW = (displayW - 7).coerceAtLeast(1)
            val rectH = (displayH - 5).coerceAtLeast(1)

            val rawRect = ExifOrientationMapper.mapDisplayRectToRawRect(
                x = rectX,
                y = rectY,
                width = rectW,
                height = rectH,
                rawW = rawW,
                rawH = rawH,
                orientation = orientation
            )

            assertTrue(rawRect.left >= 0 && rawRect.top >= 0 && rawRect.right <= rawW && rawRect.bottom <= rawH)
            val rawSub = extractSub(rawPixels, rawW, rawRect.left, rawRect.top, rawRect.width, rawRect.height)
            val (orientedSub, subDims) = ExifOrientationMapper.transformPixelsForward(
                rawPixels = rawSub,
                rawW = rawRect.width,
                rawH = rawRect.height,
                orientation = orientation
            )
            assertEquals(rectW, subDims.first)
            assertEquals(rectH, subDims.second)

            val expectedSub = extractSub(fullOriented, displayW, rectX, rectY, rectW, rectH)
            assertArrayEquals(
                "Non-square rect mismatch for orientation=$orientation rawRect=$rawRect",
                expectedSub,
                orientedSub
            )
        }
    }

    @Test
    fun transformCropSquare_preservesExactFramedSubjectPixels() {
        val shapes = listOf(
            37 to 23,
            31 to 31
        )
        val actions = listOf(
            ExifOrientationMapper.ORIENTATION_ROTATE_90,
            ExifOrientationMapper.ORIENTATION_ROTATE_270,
            ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL,
            ExifOrientationMapper.ORIENTATION_FLIP_VERTICAL
        )

        for ((w, h) in shapes) {
            val pixels = IntArray(w * h) { idx -> 0xFF000000.toInt() or (idx + 1) }
            val startCrop = IntCropSquare(x = 5, y = 3, side = 13)
            val originalSubject = extractSub(pixels, w, startCrop.x, startCrop.y, startCrop.side, startCrop.side)

            for (action in actions) {
                val (transformedPixels, tDims) = ExifOrientationMapper.transformPixelsForward(pixels, w, h, action)
                val mappedCrop = ExifOrientationMapper.transformCropSquare(startCrop, w, h, action)
                assertEquals(startCrop.side, mappedCrop.side)

                val actualSubject = extractSub(
                    transformedPixels,
                    tDims.first,
                    mappedCrop.x,
                    mappedCrop.y,
                    mappedCrop.side,
                    mappedCrop.side
                )
                val (expectedSubject, _) = ExifOrientationMapper.transformPixelsForward(
                    originalSubject,
                    startCrop.side,
                    startCrop.side,
                    action
                )
                assertArrayEquals(
                    "Subject mismatch for ${w}x$h action=$action mappedCrop=$mappedCrop",
                    expectedSubject,
                    actualSubject
                )
            }
        }
    }

    private fun extractSub(src: IntArray, srcW: Int, x: Int, y: Int, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(src, (y + row) * srcW + x, out, row * w, w)
        }
        return out
    }
}
