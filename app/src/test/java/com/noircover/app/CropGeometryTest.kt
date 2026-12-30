package com.noircover.app

import com.noircover.app.core.CornerHandle
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ExifOrientationMapper
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.core.NudgeDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CropGeometryTest {

    @Test
    fun initialCrop_exactFullSquareOnEvenAndOdd1to1() {
        assertEquals(IntCropSquare(0, 0, 1000), CropGeometry.initialCrop(1000, 1000))
        assertEquals(IntCropSquare(0, 0, 1001), CropGeometry.initialCrop(1001, 1001))
        assertEquals(IntCropSquare(0, 0, 3001), CropGeometry.initialCrop(3001, 3001))
    }

    @Test
    fun initialCrop_centeredLargestSquareOnOddNonSquare() {
        // 1921x1081 -> side=1081, x=(1921-1081)/2=420, y=0
        assertEquals(IntCropSquare(420, 0, 1081), CropGeometry.initialCrop(1921, 1081))
        // 777x1333 -> side=777, x=0, y=(1333-777)/2=278
        assertEquals(IntCropSquare(0, 278, 777), CropGeometry.initialCrop(777, 1333))
        // 3001x2001 -> side=2001, x=(3001-2001)/2=500, y=0
        assertEquals(IntCropSquare(500, 0, 2001), CropGeometry.initialCrop(3001, 2001))
    }

    @Test
    fun nudge_1pxAnd10px_clampsAndPreservesOddSide() {
        val w = 1001
        val h = 1001
        var crop = IntCropSquare(10, 10, 555)

        crop = CropGeometry.nudge(crop, NudgeDirection.RIGHT, 1, w, h)
        assertEquals(IntCropSquare(11, 10, 555), crop)

        crop = CropGeometry.nudge(crop, NudgeDirection.DOWN, 1, w, h)
        assertEquals(IntCropSquare(11, 11, 555), crop)

        crop = CropGeometry.nudge(crop, NudgeDirection.LEFT, 10, w, h)
        assertEquals(IntCropSquare(1, 11, 555), crop)

        crop = CropGeometry.nudge(crop, NudgeDirection.LEFT, 10, w, h)
        assertEquals(IntCropSquare(0, 11, 555), crop)

        crop = CropGeometry.nudge(crop, NudgeDirection.UP, 10, w, h)
        assertEquals(IntCropSquare(0, 1, 555), crop)

        crop = CropGeometry.nudge(crop, NudgeDirection.UP, 10, w, h)
        assertEquals(IntCropSquare(0, 0, 555), crop)

        // Push to bottom-right max boundary: 1001 - 555 = 446
        crop = CropGeometry.nudge(crop, NudgeDirection.RIGHT, 1000, w, h)
        crop = CropGeometry.nudge(crop, NudgeDirection.DOWN, 1000, w, h)
        assertEquals(IntCropSquare(446, 446, 555), crop)
    }

    @Test
    fun centerPreservingSize_keepsSideStrictlyUnchangedAcrossEvenAndOddDims() {
        val cases = listOf(
            Triple(1001, 1001, IntCropSquare(17, 303, 555)),
            Triple(1001, 1001, IntCropSquare(0, 0, 556)),
            Triple(1921, 1081, IntCropSquare(12, 400, 333)),
            Triple(777, 1333, IntCropSquare(200, 15, 401)),
            Triple(3001, 2001, IntCropSquare(900, 800, 777)),
            Triple(1921, 1081, IntCropSquare(0, 0, 1081))
        )

        for ((w, h, start) in cases) {
            val centered = CropGeometry.centerPreservingSize(start, w, h)
            assertEquals("side must remain unchanged for ${w}x$h", start.side, centered.side)
            assertEquals((w - start.side) / 2, centered.x)
            assertEquals((h - start.side) / 2, centered.y)
            assertTrue(centered.x >= 0 && centered.x + centered.side <= w)
            assertTrue(centered.y >= 0 && centered.y + centered.side <= h)
        }
    }

    @Test
    fun resizeCornerFromAnchor_pinsOppositeCornerAndRespectsBounds() {
        val w = 1001
        val h = 1001
        val start = IntCropSquare(200, 300, 401)

        // Bottom-right drag pins top-left (200, 300)
        val br = CropGeometry.resizeCornerFromAnchor(
            startCrop = start,
            handle = CornerHandle.BOTTOM_RIGHT,
            totalScreenDx = 50f,
            totalScreenDy = 50f,
            renderedW = 1001f,
            renderedH = 1001f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(200, br.x)
        assertEquals(300, br.y)
        assertEquals(451, br.side)

        // Top-left drag pins bottom-right (601, 701)
        val tl = CropGeometry.resizeCornerFromAnchor(
            startCrop = start,
            handle = CornerHandle.TOP_LEFT,
            totalScreenDx = -30f,
            totalScreenDy = -30f,
            renderedW = 1001f,
            renderedH = 1001f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(start.x + start.side, tl.x + tl.side)
        assertEquals(start.y + start.side, tl.y + tl.side)
        assertEquals(431, tl.side)

        // Top-right drag pins bottom-left (200, 701)
        val tr = CropGeometry.resizeCornerFromAnchor(
            startCrop = start,
            handle = CornerHandle.TOP_RIGHT,
            totalScreenDx = 40f,
            totalScreenDy = -40f,
            renderedW = 1001f,
            renderedH = 1001f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(start.x, tr.x)
        assertEquals(start.y + start.side, tr.y + tr.side)
        assertEquals(441, tr.side)

        // Bottom-left drag pins top-right (601, 300)
        val bl = CropGeometry.resizeCornerFromAnchor(
            startCrop = start,
            handle = CornerHandle.BOTTOM_LEFT,
            totalScreenDx = -25f,
            totalScreenDy = 25f,
            renderedW = 1001f,
            renderedH = 1001f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(start.x + start.side, bl.x + bl.side)
        assertEquals(start.y, bl.y)
        assertEquals(426, bl.side)

        // Extreme shrink clamps to minSide = 64
        val shrunk = CropGeometry.resizeCornerFromAnchor(
            startCrop = start,
            handle = CornerHandle.BOTTOM_RIGHT,
            totalScreenDx = -900f,
            totalScreenDy = -900f,
            renderedW = 1001f,
            renderedH = 1001f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(64, shrunk.side)
        assertEquals(200, shrunk.x)
        assertEquals(300, shrunk.y)
    }

    @Test
    fun pinchResizeAndPan_stayClampedOnOddDimensions() {
        val w = 777
        val h = 1333
        val start = IntCropSquare(100, 400, 301)

        val zoomedOut = CropGeometry.pinchResizeFromAnchor(start, zoomFactor = 10f, sourceW = w, sourceH = h)
        assertEquals(777, zoomedOut.side)
        assertEquals(0, zoomedOut.x)
        assertTrue(zoomedOut.y >= 0 && zoomedOut.y + zoomedOut.side <= h)

        val panned = CropGeometry.panFromAnchor(
            startCrop = start,
            totalScreenDx = -500f,
            totalScreenDy = 2000f,
            renderedW = 388.5f,
            renderedH = 666.5f,
            sourceW = w,
            sourceH = h
        )
        assertEquals(0, panned.x)
        assertEquals(h - start.side, panned.y)
        assertEquals(start.side, panned.side)
    }

    @Test
    fun rotatedInscribedSquare_zeroBlackCornersAcrossOddDimsAndAllQuadrants() {
        val shapes = listOf(
            1001 to 1001,
            1921 to 1081,
            777 to 1333,
            3001 to 2001
        )
        val angles = listOf(
            0f, 7.5f, 45f,
            89.2f, 90f, 91.5f,
            135f,
            179.1f, 180f, 181.4f,
            225f,
            269.3f, 270f, 271.2f,
            315f, 358.9f
        )

        for ((w, h) in shapes) {
            for (angle in angles) {
                val cardinal = CropGeometry.exactCardinalAngle(angle)
                val (rotW, rotH) = CropGeometry.rotatedCanvasSize(w, h, angle)
                if (cardinal == 0 || cardinal == 180) {
                    assertEquals("Expected exact WxH at $angle°", w to h, rotW to rotH)
                } else if (cardinal == 90 || cardinal == 270) {
                    assertEquals("Expected exact HxW at $angle°", h to w, rotW to rotH)
                }

                val maxCrop = CropGeometry.fitMaxRotated(w, h, angle)
                if (cardinal != null) {
                    assertEquals(
                        "Cardinal $angle° must keep exact min(W,H) without margin shrinkage",
                        minOf(w, h),
                        maxCrop.side
                    )
                }
                assertTrue(
                    "fitMaxRotated out of bounds for ${w}x$h @ $angle°: $maxCrop",
                    CropGeometry.isSquareInsideRotated(maxCrop.x, maxCrop.y, maxCrop.side, w, h, angle)
                )

                // Extreme off-center clamp
                val clamped = CropGeometry.clampRotated(
                    IntCropSquare(-5000, 9000, maxCrop.side + 500),
                    w, h, angle
                )
                assertTrue(
                    "clampRotated out of bounds for ${w}x$h @ $angle°: $clamped",
                    CropGeometry.isSquareInsideRotated(clamped.x, clamped.y, clamped.side, w, h, angle)
                )

                // Center preserving size
                val smaller = IntCropSquare(maxCrop.x, maxCrop.y, (maxCrop.side * 0.6f).toInt().coerceAtLeast(64))
                val centered = CropGeometry.centerPreservingSizeRotated(smaller, w, h, angle)
                assertEquals(smaller.side, centered.side)
                assertTrue(
                    "centerPreservingSizeRotated out of bounds for ${w}x$h @ $angle°: $centered",
                    CropGeometry.isSquareInsideRotated(centered.x, centered.y, centered.side, w, h, angle)
                )

                // Nudge keeps perpendicular axis strictly fixed and never escapes rotated edges
                val nudgeUp = CropGeometry.nudgeRotated(centered, NudgeDirection.UP, 10000, w, h, angle)
                assertEquals("UP nudge drifted X at $angle°", centered.x, nudgeUp.x)
                assertTrue(CropGeometry.isSquareInsideRotated(nudgeUp.x, nudgeUp.y, nudgeUp.side, w, h, angle))

                val nudgeRight = CropGeometry.nudgeRotated(centered, NudgeDirection.RIGHT, 10000, w, h, angle)
                assertEquals("RIGHT nudge drifted Y at $angle°", centered.y, nudgeRight.y)
                assertTrue(CropGeometry.isSquareInsideRotated(nudgeRight.x, nudgeRight.y, nudgeRight.side, w, h, angle))

                // Pan, corner resize, and pinch resize all stay strictly inside rotated bounds
                val panned = CropGeometry.panFromAnchorRotated(
                    centered, 5000f, -5000f, 1000f, 1000f, w, h, angle
                )
                assertTrue(CropGeometry.isSquareInsideRotated(panned.x, panned.y, panned.side, w, h, angle))

                for (handle in CornerHandle.entries) {
                    val resized = CropGeometry.resizeCornerFromAnchorRotated(
                        centered, handle, 2000f, 2000f, 1000f, 1000f, w, h, angle
                    )
                    assertTrue(
                        "resizeCornerFromAnchorRotated out of bounds ($handle) for ${w}x$h @ $angle°: $resized",
                        CropGeometry.isSquareInsideRotated(resized.x, resized.y, resized.side, w, h, angle)
                    )
                }

                val pinched = CropGeometry.pinchResizeFromAnchorRotated(centered, 5f, w, h, angle)
                assertTrue(CropGeometry.isSquareInsideRotated(pinched.x, pinched.y, pinched.side, w, h, angle))
            }
        }
    }

    @Test
    fun straightenAnchorRestore_cardinalsRestoreExactSquareAndMatchQuarterTurn() {
        val w = 1001
        val h = 1001
        val anchor = CropGeometry.initialCrop(w, h)
        assertEquals(IntCropSquare(0, 0, 1001), anchor)

        val tilted = CropGeometry.adjustCropForStraightenChange(
            anchorCrop = anchor,
            anchorAngle = 0f,
            newAngle = 45f,
            baseW = w,
            baseH = h
        )
        assertTrue(tilted.side < anchor.side)
        assertTrue(CropGeometry.isSquareInsideRotated(tilted.x, tilted.y, tilted.side, w, h, 45f))

        for (cardinal in listOf(90f, 180f, 270f, 0f)) {
            val restored = CropGeometry.adjustCropForStraightenChange(
                anchorCrop = anchor,
                anchorAngle = 0f,
                newAngle = cardinal,
                baseW = w,
                baseH = h
            )
            assertEquals("Full 1001x1001 must restore at $cardinal°", anchor, restored)
        }

        // Off-center non-square odd crop matches ExifOrientationMapper.transformCropSquare pixel-for-pixel.
        val nw = 1921
        val nh = 1081
        val offCenter = IntCropSquare(100, 50, 500)
        val rot90 = CropGeometry.adjustCropForStraightenChange(offCenter, 0f, 90f, nw, nh)
        assertEquals(
            ExifOrientationMapper.transformCropSquare(offCenter, nw, nh, ExifOrientationMapper.ORIENTATION_ROTATE_90),
            rot90
        )
        val rot180 = CropGeometry.adjustCropForStraightenChange(offCenter, 0f, 180f, nw, nh)
        assertEquals(
            ExifOrientationMapper.transformCropSquare(offCenter, nw, nh, ExifOrientationMapper.ORIENTATION_ROTATE_180),
            rot180
        )
        val rot270 = CropGeometry.adjustCropForStraightenChange(offCenter, 0f, 270f, nw, nh)
        assertEquals(
            ExifOrientationMapper.transformCropSquare(offCenter, nw, nh, ExifOrientationMapper.ORIENTATION_ROTATE_270),
            rot270
        )
    }

    @Test
    fun imageTransform_magneticSnapAtAllFourCardinalsAndWrapBoundaries() {
        val base = ImageTransform()
        assertTrue(base.isIdentity)
        assertTrue(base.isLossless)

        // Exact ±1.0° magnetic snap around 0°, 90°, 180°, 270° (including wrap-around).
        val snapCases = listOf(
            359.0f to 0f,
            359.6f to 0f,
            0.0f to 0f,
            0.4f to 0f,
            1.0f to 0f,
            -0.8f to 0f,
            -1.0f to 0f,
            89.0f to 90f,
            90.0f to 90f,
            91.0f to 90f,
            179.0f to 180f,
            180.0f to 180f,
            181.0f to 180f,
            269.0f to 270f,
            270.0f to 270f,
            271.0f to 270f,
            -90.5f to 270f,
            450.7f to 90f
        )
        for ((input, expected) in snapCases) {
            val t = base.withRotation(input, snapToCardinals = true)
            assertEquals("Snap failed for input=$input", expected, t.normalizedRotation, 0.001f)
            assertTrue("Expected lossless at cardinal $expected (from $input)", t.isLossless)
        }

        // Just outside ±1.0° stays free and non-lossless.
        val freeCases = listOf(
            1.1f to 1.1f,
            358.9f to 358.9f,
            88.9f to 88.9f,
            91.1f to 91.1f,
            178.9f to 178.9f,
            181.1f to 181.1f,
            268.9f to 268.9f,
            271.1f to 271.1f,
            12.34f to 12.3f
        )
        for ((input, expected) in freeCases) {
            val t = base.withRotation(input, snapToCardinals = true)
            assertEquals("Free angle failed for input=$input", expected, t.normalizedRotation, 0.001f)
            assertFalse("Expected non-lossless at $expected (from $input)", t.isLossless)
        }
    }

    @Test
    fun imageTransform_tiltPreservationFlipsAndLosslessDihedralBijection() {
        // ±90° buttons preserve fine tilt.
        val tilted = ImageTransform().withRotation(12.5f, snapToCardinals = false)
        assertEquals(102.5f, tilted.withRotate90Cw().normalizedRotation, 0.001f)
        assertEquals(282.5f, tilted.withRotate90Ccw().normalizedRotation, 0.001f)

        // Flip H reflects angle across 0°/180°; Flip V reflects across 90°/270°.
        val flippedH = tilted.withFlipHorizontal()
        assertTrue(flippedH.isFlippedHorizontal)
        assertEquals(347.5f, flippedH.normalizedRotation, 0.001f)

        val flippedV = tilted.withFlipVertical()
        assertTrue(flippedV.isFlippedHorizontal)
        assertEquals(167.5f, flippedV.normalizedRotation, 0.001f)

        // Double Flip H / Double Flip V returns to original state.
        assertEquals(tilted, flippedH.withFlipHorizontal())
        assertEquals(tilted, flippedV.withFlipVertical())

        // Verify all 8 (flip, cardinal) states match ExifOrientationMapper.compose.
        for (flipped in listOf(false, true)) {
            for (cardinal in listOf(0f, 90f, 180f, 270f)) {
                val t = ImageTransform(isFlippedHorizontal = flipped, rotationDegrees = cardinal)
                assertTrue(t.isLossless)
                val orient = t.losslessDiscreteOrientation

                assertEquals(
                    "CW mismatch for $t",
                    ExifOrientationMapper.compose(ExifOrientationMapper.ORIENTATION_ROTATE_90, orient),
                    t.withRotate90Cw().losslessDiscreteOrientation
                )
                assertEquals(
                    "CCW mismatch for $t",
                    ExifOrientationMapper.compose(ExifOrientationMapper.ORIENTATION_ROTATE_270, orient),
                    t.withRotate90Ccw().losslessDiscreteOrientation
                )
                assertEquals(
                    "FlipH mismatch for $t",
                    ExifOrientationMapper.compose(ExifOrientationMapper.ORIENTATION_FLIP_HORIZONTAL, orient),
                    t.withFlipHorizontal().losslessDiscreteOrientation
                )
                assertEquals(
                    "FlipV mismatch for $t",
                    ExifOrientationMapper.compose(ExifOrientationMapper.ORIENTATION_FLIP_VERTICAL, orient),
                    t.withFlipVertical().losslessDiscreteOrientation
                )
            }
        }
    }
}
