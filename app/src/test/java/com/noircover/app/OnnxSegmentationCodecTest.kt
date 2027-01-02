package com.noircover.app

import com.noircover.app.core.InteractivePromptSession
import com.noircover.app.core.NormPoint
import com.noircover.app.core.OnnxSegmentationCodec
import com.noircover.app.core.SubjectMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxSegmentationCodecTest {

    @Test
    fun rmbgPackInput_normalizesToMinusHalfToHalf() {
        val pixels = intArrayOf(
            0xFF000000.toInt(), // black
            0xFFFFFFFF.toInt(), // white
            0xFFFF0000.toInt(), // pure red
            0xFF00FF00.toInt()  // pure green
        )
        val out = OnnxSegmentationCodec.packRmbgInput(pixels, 2, 2, targetSize = 4)
        assertEquals(3 * 4 * 4, out.size)
        for (v in out) {
            assertTrue("Value $v outside [-0.5, 0.5]", v >= -0.5001f && v <= 0.5001f)
        }
        // Top-left pixel is pure black -> (-0.5, -0.5, -0.5).
        assertEquals(-0.5f, out[0], 1e-4f)
        assertEquals(-0.5f, out[16], 1e-4f)
        assertEquals(-0.5f, out[32], 1e-4f)
        // Top-right pixel is pure white -> (+0.5, +0.5, +0.5).
        assertEquals(0.5f, out[3], 1e-4f)
        assertEquals(0.5f, out[19], 1e-4f)
        assertEquals(0.5f, out[35], 1e-4f)
    }

    @Test
    fun rmbgDecode_keepsProminentMultiObjectGroupAndDropsSpeckles() {
        val mw = 100
        val mh = 100
        val raw = FloatArray(mw * mh)
        // Object 1: 30x30 = 900 px
        for (y in 10 until 40) for (x in 10 until 40) raw[y * mw + x] = 0.95f
        // Object 2: 20x20 = 400 px (~44% of largest -> MUST BE KEPT!)
        for (y in 55 until 75) for (x in 55 until 75) raw[y * mw + x] = 0.90f
        // Tiny speckle: 3x3 = 9 px (< 15% of largest -> MUST BE DROPPED!)
        for (y in 2 until 5) for (x in 90 until 93) raw[y * mw + x] = 0.99f

        val mask = OnnxSegmentationCodec.decodeRmbgOutput(raw, mw, mh, mw, mh)
        assertNotNull(mask)
        val m = mask!!
        assertEquals(1, m.pixels[25 * mw + 25].toInt()) // object 1 kept
        assertEquals(1, m.pixels[65 * mw + 65].toInt()) // object 2 kept
        assertEquals(0, m.pixels[3 * mw + 91].toInt())  // speckle dropped
    }

    @Test
    fun rmbgDecode_flatMapReturnsNull() {
        val flat = FloatArray(16 * 16) { 0.4f }
        assertNull(OnnxSegmentationCodec.decodeRmbgOutput(flat, 16, 16, 16, 16))
    }

    @Test
    fun samTransformAndPack_oddLandscapePreservesAspectAndZeroPadsBottom() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 1001, origH = 751, padSize = 16)
        assertEquals(16, t.scaledW)
        assertEquals(12, t.scaledH)

        val pixels = IntArray(1001 * 751) { 0xFFFFFFFF.toInt() }
        val packed = OnnxSegmentationCodec.packSamInput(pixels, 1001, 751, t)
        val plane = 16 * 16
        // Inside valid region: white normalized with ImageNet stats is strictly > 2.0f across channels.
        assertTrue(packed[0] > 2.0f)
        assertTrue(packed[plane] > 2.0f)
        assertTrue(packed[2 * plane] > 2.0f)
        // Bottom padded rows [12..15] MUST be exact zeros.
        for (y in 12 until 16) {
            for (x in 0 until 16) {
                val idx = y * 16 + x
                assertEquals(0f, packed[idx], 0f)
                assertEquals(0f, packed[plane + idx], 0f)
                assertEquals(0f, packed[2 * plane + idx], 0f)
            }
        }
    }

    @Test
    fun samBuildTapAndCirclePrompts_respectBoundsAndLabels() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 1001, origH = 501, padSize = 1024)
        val tap = OnnxSegmentationCodec.buildTapPrompt(NormPoint(0.5f, 0.5f), t)
        assertEquals(1, tap.numPoints)
        assertEquals(OnnxSegmentationCodec.SAM_LABEL_POSITIVE, tap.labels[0])
        assertEquals(512f, tap.points[0], 2f)
        assertEquals(t.scaledH * 0.5f, tap.points[1], 2f)

        val squarePoly = listOf(
            NormPoint(0.30f, 0.30f),
            NormPoint(0.60f, 0.30f),
            NormPoint(0.60f, 0.70f),
            NormPoint(0.30f, 0.70f)
        )
        val circle = OnnxSegmentationCodec.buildCirclePrompt(squarePoly, workW = 200, workH = 100, transform = t)
        assertTrue(circle.isCirclePrompt)
        assertEquals(OnnxSegmentationCodec.SAM_LABEL_BOX_TOP_LEFT, circle.labels[0])
        assertEquals(OnnxSegmentationCodec.SAM_LABEL_BOX_BOTTOM_RIGHT, circle.labels[1])
        assertTrue("Expected positive interior points", circle.labels.count { it == OnnxSegmentationCodec.SAM_LABEL_POSITIVE } >= 1)
        assertTrue("Expected negative exterior ring points", circle.labels.count { it == OnnxSegmentationCodec.SAM_LABEL_NEGATIVE } >= 4)
        for (i in 0 until circle.numPoints) {
            val px = circle.points[i * 2]
            val py = circle.points[i * 2 + 1]
            assertTrue("Point x=$px out of bounds [0, ${t.scaledW}]", px in 0f..t.scaledW.toFloat())
            assertTrue("Point y=$py out of bounds [0, ${t.scaledH}]", py in 0f..t.scaledH.toFloat())
        }
    }

    @Test
    fun samDecodeMultiMask_unpadsPortraitCorrectlyAndSelectsTargetComponent() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 500, origH = 1000, padSize = 1024)
        val maskW = 64
        val maskH = 64
        val plane = maskW * maskH
        val predMasks = FloatArray(3 * plane) { -5f }
        // validW = 512 / 1024 * 64 = 32, validH = 64.
        // Put a crisp foreground block in candidate mask 1 centered around (x=16, y=32) in SAM space (middle of portrait image).
        for (y in 20..44) {
            for (x in 8..24) {
                predMasks[1 * plane + y * maskW + x] = 5f
            }
        }
        val ious = floatArrayOf(0.40f, 0.92f, 0.55f)
        val prompt = OnnxSegmentationCodec.buildTapPrompt(NormPoint(0.5f, 0.5f), t)

        val decoded = OnnxSegmentationCodec.decodeSamMultiMask(
            predMasks = predMasks,
            iouScores = ious,
            numMasks = 3,
            maskH = maskH,
            maskW = maskW,
            transform = t,
            targetW = 101,
            targetH = 201,
            prompt = prompt
        )
        assertNotNull(decoded)
        val m = decoded!!
        assertEquals(101, m.width)
        assertEquals(201, m.height)
        assertEquals(1, m.pixels[100 * 101 + 50].toInt()) // center selected
        assertEquals(0, m.pixels[5 * 101 + 5].toInt())     // corner background
    }

    @Test
    fun interactiveSession_accumulatesPins_supersedesConflictingPin_andUndoesCleanly() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 1000, origH = 1000, padSize = 1024)
        val s0 = InteractivePromptSession()
        assertTrue(s0.isEmpty)

        val s1 = s0.withAddedPin(NormPoint(0.25f, 0.50f), positive = true)
        val s2 = s1.withAddedPin(NormPoint(0.75f, 0.50f), positive = true)
        val s3 = s2.withAddedPin(NormPoint(0.76f, 0.51f), positive = false)
        assertEquals(3, s3.userPins.size)

        val prompt = OnnxSegmentationCodec.buildSessionPrompt(s3, t)
        assertNotNull(prompt)
        // Earlier positive pin at (0.75, 0.50) is superseded by negative pin at (0.76, 0.51).
        assertEquals(2, prompt!!.numPoints)
        assertEquals(1, prompt.positiveNorms.size)
        assertEquals(1, prompt.negativeNorms.size)
        assertEquals(0.25f, prompt.positiveNorms[0].x, 1e-4f)
        assertEquals(0.76f, prompt.negativeNorms[0].x, 1e-4f)

        // Lossless undo restores the exact prior 2 positive pins.
        val undone = s3.withoutLastPin()
        assertEquals(2, undone.userPins.size)
        val pUndone = OnnxSegmentationCodec.buildSessionPrompt(undone, t)!!
        assertEquals(2, pUndone.numPoints)
        assertEquals(2, pUndone.positiveNorms.size)
        assertEquals(0, pUndone.negativeNorms.size)
    }

    @Test
    fun interactiveSession_circleInitAndOutOfBoxPositivePinExpandsBox() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 1000, origH = 1000, padSize = 1024)
        val poly = listOf(
            NormPoint(0.20f, 0.25f),
            NormPoint(0.45f, 0.25f),
            NormPoint(0.45f, 0.70f),
            NormPoint(0.20f, 0.70f)
        )
        val circleSession = InteractivePromptSession.fromCircle(poly, workW = 200, workH = 200)
        assertNotNull(circleSession.initialBoxNorm)
        assertNotNull(circleSession.initialCircleMask)
        assertTrue(circleSession.seedPins.isNotEmpty())

        val expanded = circleSession.withAddedPin(NormPoint(0.80f, 0.50f), positive = true)
        val prompt = OnnxSegmentationCodec.buildSessionPrompt(expanded, t)!!
        // Box top-left and bottom-right are labels[0] and labels[1].
        assertEquals(OnnxSegmentationCodec.SAM_LABEL_BOX_TOP_LEFT, prompt.labels[0])
        assertEquals(OnnxSegmentationCodec.SAM_LABEL_BOX_BOTTOM_RIGHT, prompt.labels[1])
        val boxMaxX = prompt.points[2]
        assertTrue("Expected box maxX to expand past 0.80 * 1024, got $boxMaxX", boxMaxX >= 0.80f * 1024f)
    }

    @Test
    fun samDecodeMultiMask_retainsBothDisconnectedObjectsForTwoPositivePins() {
        val t = OnnxSegmentationCodec.computeSamTransform(origW = 200, origH = 100, padSize = 1024)
        val maskW = 64
        val maskH = 64
        val plane = maskW * maskH
        val predMasks = FloatArray(3 * plane) { -5f }
        // validW = 64, validH = 32.
        // Put two disconnected objects in candidate mask 2 at left (x=10..20, y=10..22) and right (x=42..54, y=10..22).
        for (y in 10..22) {
            for (x in 10..20) predMasks[2 * plane + y * maskW + x] = 5f
            for (x in 42..54) predMasks[2 * plane + y * maskW + x] = 5f
        }
        val ious = floatArrayOf(0.50f, 0.60f, 0.90f)
        val session = InteractivePromptSession()
            .withAddedPin(NormPoint(15f / 64f, 16f / 32f), positive = true)
            .withAddedPin(NormPoint(48f / 64f, 16f / 32f), positive = true)
        val prompt = OnnxSegmentationCodec.buildSessionPrompt(session, t)!!

        val decoded = OnnxSegmentationCodec.decodeSamMultiMask(
            predMasks = predMasks,
            iouScores = ious,
            numMasks = 3,
            maskH = maskH,
            maskW = maskW,
            transform = t,
            targetW = 200,
            targetH = 100,
            prompt = prompt
        )
        assertNotNull(decoded)
        val m = decoded!!
        assertEquals(1, m.pixels[50 * 200 + 47].toInt())  // left object kept
        assertEquals(1, m.pixels[50 * 200 + 150].toInt()) // right object kept
        assertEquals(0, m.pixels[50 * 200 + 100].toInt()) // gap stays background
    }
}
