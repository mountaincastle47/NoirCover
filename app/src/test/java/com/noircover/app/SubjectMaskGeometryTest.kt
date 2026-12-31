package com.noircover.app

import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.core.MaskCombineMode
import com.noircover.app.core.MaskHistoryStack
import com.noircover.app.core.SubjectMask
import com.noircover.app.core.SubjectMaskGeometry
import com.noircover.app.data.SubjectCenterAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SubjectMaskGeometryTest {

    @Test
    fun `bounding box center differs from pixel centroid on asymmetric L shape`() {
        // 100x100 mask with a thick 20x60 vertical bar on left (x=10..29, y=10..69)
        // and a thin 60x10 horizontal bar on bottom (x=10..69, y=60..69).
        val w = 100
        val h = 100
        val pixels = ByteArray(w * h)
        for (y in 10..69) {
            for (x in 10..29) pixels[y * w + x] = 1
        }
        for (y in 60..69) {
            for (x in 10..69) pixels[y * w + x] = 1
        }
        val mask = SubjectMask(w, h, pixels)
        val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            mask = mask,
            baseW = 1000,
            baseH = 1000,
            transform = ImageTransform()
        )
        assertNotNull(metrics)
        metrics!!
        val (boxX, boxY) = metrics.anchorPoint(SubjectCenterAnchor.BOUNDING_BOX)
        val (massX, massY) = metrics.anchorPoint(SubjectCenterAnchor.CENTROID)

        // Bounding box covers [100..700] x [100..700], so center is ~(400, 400).
        assertEquals(400.0, boxX, 2.0)
        assertEquals(400.0, boxY, 2.0)
        // Mass is concentrated on the left & slightly lower, so centroidX < boxX - 80.
        assertTrue("Expected massX ($massX) left of boxX ($boxX)", massX < boxX - 80.0)
        assertTrue("Expected massY ($massY) below boxY ($boxY)", massY > boxY + 20.0)
    }

    @Test
    fun `centerOnSubjectPreservingSize keeps exact odd side and clamps safely`() {
        val dims = listOf(1001 to 1001, 1921 to 1081, 777 to 1333)
        for ((w, h) in dims) {
            val maskW = 100
            val maskH = 100
            val pixels = ByteArray(maskW * maskH)
            // Place a subject right at the top-right corner so centering must clamp to the right edge.
            for (y in 2 until 14) {
                for (x in 92 until 99) pixels[y * maskW + x] = 1
            }
            val mask = SubjectMask(maskW, maskH, pixels)
            val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                mask, w, h, ImageTransform()
            )!!
            val originalSide = 333 // odd side!
            val startCrop = IntCropSquare(x = 10, y = 10, side = originalSide)
            val centered = SubjectMaskGeometry.centerOnSubjectPreservingSize(
                crop = startCrop,
                metrics = metrics,
                anchor = SubjectCenterAnchor.BOUNDING_BOX,
                baseW = w,
                baseH = h,
                rotationDegrees = 0f
            )
            assertEquals("Side must be strictly preserved for ${w}x$h", originalSide, centered.side)
            assertTrue("x out of bounds: $centered", centered.x in 0..(w - centered.side))
            assertTrue("y out of bounds: $centered", centered.y in 0..(h - centered.side))
            assertEquals("Should hug right edge", w - originalSide, centered.x)
        }
    }

    @Test
    fun `centerOnSubjectPreservingSize keeps zero black corners under flips and non-cardinal rotations`() {
        val baseW = 1921
        val baseH = 1081
        val mask = SubjectMask(120, 68, ByteArray(120 * 68)).let {
            SubjectMaskGeometry.applyBrushStroke(it, 85f, 34f, 95f, 34f, 8f, add = true)
        }
        val angles = listOf(0f, 15f, 37.5f, 90f, 135f, 270f)
        for (flip in listOf(false, true)) {
            for (angle in angles) {
                val transform = ImageTransform(isFlippedHorizontal = flip, rotationDegrees = angle)
                val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
                    mask, baseW, baseH, transform
                )!!
                val maxSide = CropGeometry.maxSideForAngle(baseW, baseH, angle)
                val side = (maxSide * 0.6f).toInt().coerceAtLeast(64)
                val crop = SubjectMaskGeometry.centerOnSubjectPreservingSize(
                    crop = IntCropSquare(0, 0, side),
                    metrics = metrics,
                    anchor = SubjectCenterAnchor.CENTROID,
                    baseW = baseW,
                    baseH = baseH,
                    rotationDegrees = angle
                )
                assertEquals(side, crop.side)
                assertTrue(
                    "Crop must remain strictly inside rotated image at flip=$flip angle=$angle: $crop",
                    CropGeometry.isSquareInsideRotated(crop.x, crop.y, crop.side, baseW, baseH, angle)
                )
            }
        }
    }

    @Test
    fun `fitSubjectCrop frames small and oversized subjects within bounds`() {
        val baseW = 1001
        val baseH = 1001
        // Small centered subject (10% wide).
        val smallMask = SubjectMaskGeometry.applyBrushStroke(
            SubjectMaskGeometry.emptyMask(100, 100), 45f, 50f, 55f, 50f, 5f, add = true
        )
        val smallMetrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            smallMask, baseW, baseH, ImageTransform()
        )!!
        val smallFit = SubjectMaskGeometry.fitSubjectCrop(
            smallMetrics, SubjectCenterAnchor.BOUNDING_BOX, baseW, baseH, 0f, paddingRatio = 0.14f
        )
        assertTrue("Expected tight framing < 450, got ${smallFit.side}", smallFit.side in 150..450)
        assertTrue(smallFit.x in 0..(baseW - smallFit.side))
        assertTrue(smallFit.y in 0..(baseH - smallFit.side))

        // Oversized subject covering almost the entire frame.
        val bigPixels = ByteArray(100 * 100) { 1 }
        val bigMetrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            SubjectMask(100, 100, bigPixels), baseW, baseH, ImageTransform()
        )!!
        val bigFit = SubjectMaskGeometry.fitSubjectCrop(
            bigMetrics, SubjectCenterAnchor.BOUNDING_BOX, baseW, baseH, 0f, paddingRatio = 0.14f
        )
        assertEquals(baseW, bigFit.side)
        assertEquals(0, bigFit.x)
        assertEquals(0, bigFit.y)
    }

    @Test
    fun `baseNormToRotatedCanvas and inverse round-trip cleanly`() {
        val baseW = 1501
        val baseH = 1003
        val testPoints = listOf(0.12 to 0.25, 0.78 to 0.31, 0.50 to 0.50, 0.88 to 0.82)
        for (flip in listOf(false, true)) {
            for (angle in listOf(0f, 23.4f, 90f, 180f, 241.7f, 270f)) {
                val transform = ImageTransform(isFlippedHorizontal = flip, rotationDegrees = angle)
                for ((nx, ny) in testPoints) {
                    val (rx, ry) = SubjectMaskGeometry.baseNormToRotatedCanvas(nx, ny, baseW, baseH, transform)
                    val back = SubjectMaskGeometry.rotatedCanvasToBaseNorm(rx, ry, baseW, baseH, transform)
                    assertTrue(
                        "x round-trip drift too high at flip=$flip angle=$angle: $nx -> ${back.x}",
                        abs(back.x - nx) < 0.002
                    )
                    assertTrue(
                        "y round-trip drift too high at flip=$flip angle=$angle: $ny -> ${back.y}",
                        abs(back.y - ny) < 0.002
                    )
                }
            }
        }
    }

    @Test
    fun `brush stroke lasso modes and history stack work correctly`() {
        val empty = SubjectMaskGeometry.emptyMask(80, 80)
        val stroked = SubjectMaskGeometry.applyBrushStroke(empty, 10f, 10f, 40f, 10f, radiusPx = 4f, add = true)
        assertTrue(stroked.countSelected() > 200)
        val erased = SubjectMaskGeometry.applyBrushStroke(stroked, 25f, 10f, 25f, 10f, radiusPx = 4f, add = false)
        assertTrue(erased.countSelected() < stroked.countSelected())

        // Polygon lasso REPLACE, ADD, ERASE.
        val rectA = listOf(10f to 10f, 30f to 10f, 30f to 30f, 10f to 30f)
        val rectB = listOf(50f to 50f, 70f to 50f, 70f to 70f, 50f to 70f)
        val m1 = SubjectMaskGeometry.applyPolygonLasso(null, 80, 80, rectA, MaskCombineMode.REPLACE)
        val areaA = m1.countSelected()
        assertTrue(areaA in 350..460)
        val m2 = SubjectMaskGeometry.applyPolygonLasso(m1, 80, 80, rectB, MaskCombineMode.ADD)
        assertTrue(m2.countSelected() > areaA + 300)
        val m3 = SubjectMaskGeometry.applyPolygonLasso(m2, 80, 80, rectB, MaskCombineMode.ERASE)
        assertEquals(areaA, m3.countSelected())

        // History stack undo / redo & capacity cap.
        val history = MaskHistoryStack(initialMask = null, maxEntries = 3)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
        history.push(m1)
        history.push(m2)
        history.push(m3)
        assertTrue(history.canUndo)
        assertEquals(m2, history.undo())
        assertTrue(history.canRedo)
        assertEquals(m1, history.undo())
        assertEquals(m2, history.redo())
        history.push(stroked)
        assertFalse("New push must clear redo stack", history.canRedo)
        // Bounded cap check.
        repeat(10) { history.push(empty) }
        var undoSteps = 0
        while (history.canUndo) {
            history.undo()
            undoSteps++
        }
        assertEquals(3, undoSteps)
        assertNull(SubjectMaskGeometry.computeMetricsInRotatedCanvas(empty, 100, 100, ImageTransform()))
    }
}
