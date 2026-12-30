package com.noircover.app

import com.noircover.app.core.AutoBwProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class AutoBwProcessorTest {

    private fun assertPureGrayscaleAndOpaque(pixels: IntArray) {
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            assertEquals("Alpha must be 255 at idx=$i", 255, a)
            assertEquals("R must equal G at idx=$i", r, g)
            assertEquals("G must equal B at idx=$i", g, b)
            assertTrue("Channel out of range at idx=$i", r in 0..255)
        }
    }

    private fun lumaStdDev(pixels: IntArray): Double {
        val n = pixels.size.toDouble()
        var sum = 0.0
        var sumSq = 0.0
        for (px in pixels) {
            val y = (px and 0xFF).toDouble()
            sum += y
            sumSq += y * y
        }
        val mean = sum / n
        return sqrt((sumSq / n - mean * mean).coerceAtLeast(0.0))
    }

    @Test
    fun pureGrayscaleInvariant_onEvenAndOddSyntheticBitmaps() {
        val sizes = listOf(255 to 255, 256 to 256, 501 to 501)
        for ((w, h) in sizes) {
            val pixels = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                val r = (x * 255 / w)
                val g = (y * 255 / h)
                val b = ((x + y) * 127 / (w + h))
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            val out = AutoBwProcessor.processPixels(pixels, w, h)
            assertEquals(w * h, out.size)
            assertPureGrayscaleAndOpaque(out)
        }
    }

    @Test
    fun transparentAlpha_flattenedOntoNeutralBlack() {
        val w = 65
        val h = 65
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            if (x < 32) {
                // Fully transparent white must become pure #000000.
                0x00FFFFFF
            } else {
                0xFFFFFFFF.toInt()
            }
        }
        val out = AutoBwProcessor.processPixels(pixels, w, h)
        assertPureGrayscaleAndOpaque(out)
        // Left side stays deep black; right side stays bright white.
        assertTrue((out[0] and 0xFF) < 20)
        assertTrue((out[w - 1] and 0xFF) > 235)
    }

    @Test
    fun solidColor_remainsUniformWithoutExplosion() {
        val w = 255
        val h = 255
        val solid = IntArray(w * h) { 0xFF708090.toInt() }
        val out = AutoBwProcessor.processPixels(solid, w, h)
        assertPureGrayscaleAndOpaque(out)
        val first = out[0]
        assertTrue(out.all { it == first })
    }

    @Test
    fun hazyLowContrast_improvesContrastSmoothly() {
        val w = 255
        val h = 255
        val hazy = IntArray(w * h) { i ->
            val x = i % w
            val v = 96 + (x * 60 / w) // narrow gray band [96..156]
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val inStd = lumaStdDev(hazy)
        val out = AutoBwProcessor.processPixels(hazy, w, h)
        assertPureGrayscaleAndOpaque(out)
        val outStd = lumaStdDev(out)
        assertTrue("Expected hazy contrast boost: inStd=$inStd outStd=$outStd", outStd > inStd * 1.4)
    }

    @Test
    fun darkBrightAndAlreadyBw_produceSaneBoundedResults() {
        val w = 255
        val h = 255

        val dark = IntArray(w * h) { i ->
            val v = 8 + ((i % w) * 48 / w)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val darkOut = AutoBwProcessor.processPixels(dark, w, h)
        assertPureGrayscaleAndOpaque(darkOut)
        assertTrue("Dark shot should stay darker than blown-out white", (darkOut.map { it and 0xFF }.average()) < 160.0)

        val bright = IntArray(w * h) { i ->
            val v = 195 + ((i % w) * 55 / w)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val brightOut = AutoBwProcessor.processPixels(bright, w, h)
        assertPureGrayscaleAndOpaque(brightOut)
        assertTrue("Bright shot should stay bright overall", (brightOut.map { it and 0xFF }.average()) > 100.0)

        val alreadyBw = IntArray(w * h) { i ->
            val v = ((i % w) * 255 / (w - 1))
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val bwOut = AutoBwProcessor.processPixels(alreadyBw, w, h)
        assertPureGrayscaleAndOpaque(bwOut)
        assertTrue(lumaStdDev(bwOut) > 60.0)
    }
}
