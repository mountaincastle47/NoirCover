package com.noircover.app

import com.noircover.app.core.BadgeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class BadgeAndAssetTest {

    @Test
    fun badgeLayout_invariantsAndBoundsSafeAcrossOddAndEvenResolutions() {
        val resolutions = listOf(64, 777, 1001, 1400, 2048, 3000, 3001)
        val aspect = BadgeLayout.DEFAULT_SVG_ASPECT_RATIO

        for (side in resolutions) {
            val p = BadgeLayout.compute(side, aspect)
            assertTrue("widthPx in 1..$side", p.widthPx in 1..side)
            assertTrue("heightPx in 1..$side", p.heightPx in 1..side)
            assertTrue("leftPx >= 0", p.leftPx >= 0)
            assertTrue("topPx >= 0", p.topPx >= 0)
            assertTrue("left + width <= $side", p.leftPx + p.widthPx <= side)
            assertTrue("top + height <= $side", p.topPx + p.heightPx <= side)

            val widthRatio = p.widthPx.toFloat() / side.toFloat()
            assertTrue("widthRatio=$widthRatio near 0.220 for side=$side", abs(widthRatio - 0.220f) <= 0.01f)

            val rightMarginRatio = (side - (p.leftPx + p.widthPx)).toFloat() / side.toFloat()
            val bottomMarginRatio = (side - (p.topPx + p.heightPx)).toFloat() / side.toFloat()
            assertTrue("rightMarginRatio=$rightMarginRatio near 0.045", abs(rightMarginRatio - 0.045f) <= 0.01f)
            assertTrue("bottomMarginRatio=$bottomMarginRatio near 0.045", abs(bottomMarginRatio - 0.045f) <= 0.01f)

            val actualAspect = p.widthPx.toFloat() / p.heightPx.toFloat()
            assertTrue(
                "aspect ratio preserved for side=$side: actual=$actualAspect expected=$aspect",
                abs(actualAspect - aspect) <= 0.2f
            )
        }
    }

    @Test
    fun bundledParentalAdvisorySvg_existsAndContainsPurePathsZeroText() {
        val candidates = listOf(
            File("src/main/assets/Parental_Advisory_label.svg"),
            File("app/src/main/assets/Parental_Advisory_label.svg")
        )
        val svgFile = candidates.firstOrNull { it.isFile }
        assertTrue("Bundled SVG asset not found in $candidates", svgFile != null)

        val xml = svgFile!!.readText(Charsets.UTF_8)
        assertTrue("Expected exact viewBox", xml.contains("""viewBox="0 0 147.48752 92.179688""""))
        assertFalse("SVG must not contain <text> nodes", Regex("""<text[\s>]""").containsMatchIn(xml))
        assertTrue("Missing outer rect path", xml.contains("""id="rect54""""))
        assertTrue("Missing white banner path", xml.contains("""id="rect56""""))
        assertTrue("Missing ADVISORY path", xml.contains("""id="path77""""))
        assertTrue("Missing EXPLICIT CONTENT path", xml.contains("""id="path84""""))
        assertEquals(4, Regex("""<path[\s>]""").findAll(xml).count())
    }

    @Test
    fun bundledOnnxModels_existAndOldTfliteRemoved() {
        fun assetFile(name: String): File? = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name")
        ).firstOrNull { it.isFile }

        assertFalse("Obsolete magic_touch.tflite should be removed", assetFile("magic_touch.tflite") != null)

        val rmbg = assetFile("rmbg_1_4_quantized.onnx")
        assertTrue("Missing rmbg_1_4_quantized.onnx", rmbg != null && rmbg.length() > 40_000_000L)

        val samEnc = assetFile("slimsam_encoder_quantized.onnx")
        assertTrue("Missing slimsam_encoder_quantized.onnx", samEnc != null && samEnc.length() > 8_000_000L)

        val samDec = assetFile("slimsam_decoder_quantized.onnx")
        assertTrue("Missing slimsam_decoder_quantized.onnx", samDec != null && samDec.length() > 4_000_000L)
    }
}
