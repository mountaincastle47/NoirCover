package com.noircover.app

import com.noircover.app.core.ImageTransform
import com.noircover.app.core.LocalCvSegmenter
import com.noircover.app.core.SubjectMaskGeometry
import com.noircover.app.data.SubjectCenterAnchor
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LocalCvSegmenterTest {

    @Test
    fun `detectMainSubject locates off-center bright object on odd dimensions`() {
        val w = 151
        val h = 121
        val pixels = IntArray(w * h) { 0xFF1A1A20.toInt() }
        // Draw bright white rectangle centered around (95, 58).
        for (y in 40..76) {
            for (x in 78..112) {
                pixels[y * w + x] = 0xFFFAFAFA.toInt()
            }
        }
        val mask = LocalCvSegmenter.detectMainSubject(pixels, w, h)
        assertNotNull("Expected LocalCvSegmenter to detect bright object", mask)
        val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            mask!!, w, h, ImageTransform()
        )!!
        val (cx, cy) = metrics.anchorPoint(SubjectCenterAnchor.BOUNDING_BOX)
        assertTrue("Expected cx near 95, got $cx", abs(cx - 95.0) <= 3.5)
        assertTrue("Expected cy near 58, got $cy", abs(cy - 58.0) <= 3.5)
    }

    @Test
    fun `segmentFromLasso isolates secondary object cleanly`() {
        val w = 160
        val h = 120
        val pixels = IntArray(w * h) { 0xFF20252C.toInt() }
        // Primary bright object near left (x=25..55, y=40..80).
        for (y in 40..80) {
            for (x in 25..55) pixels[y * w + x] = 0xFFEFEFEF.toInt()
        }
        // Secondary red/amber object near right (x=105..135, y=45..75).
        for (y in 45..75) {
            for (x in 105..135) pixels[y * w + x] = 0xFFE05232.toInt()
        }
        // User circles loosely around the secondary object.
        val lasso = listOf(
            98f to 38f,
            142f to 38f,
            142f to 82f,
            98f to 82f
        )
        val mask = LocalCvSegmenter.segmentFromLasso(pixels, w, h, lasso)
        assertNotNull(mask)
        val metrics = SubjectMaskGeometry.computeMetricsInRotatedCanvas(
            mask!!, w, h, ImageTransform()
        )!!
        val (cx, cy) = metrics.anchorPoint(SubjectCenterAnchor.BOUNDING_BOX)
        assertTrue("Expected secondary object cx near 120, got $cx", abs(cx - 120.0) <= 5.0)
        assertTrue("Expected secondary object cy near 60, got $cy", abs(cy - 60.0) <= 5.0)
    }

    @Test
    fun `detectMainSubject returns null on flat solid image without crashing`() {
        val w = 99
        val h = 99
        val solid = IntArray(w * h) { 0xFF404040.toInt() }
        assertNull(LocalCvSegmenter.detectMainSubject(solid, w, h))
    }
}
