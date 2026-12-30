package com.noircover.app.core

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class LumaStats(
    val p01: Int,
    val p05: Int,
    val p50: Int,
    val p95: Int,
    val p99: Int,
    val mean: Float,
    val stdDev: Float,
    val span: Int
)

/**
 * Pure-Kotlin, zero-slider, scene-aware automatic black-and-white engine.
 *
 * Pipeline:
 * 1. Flatten transparent alpha onto solid #000000, convert RGB -> Rec. 709 luminance.
 * 2. Compute 256-bin histogram & percentile stats on a ~384px proxy of the cropped 1:1 region.
 * 3. Adaptive auto-levels with soft percentile clipping, gain clamp, and low-key/high-key protection.
 * 4. Bounded adaptive midtone gamma correction.
 * 5. Adaptive sigmoidal S-curve contrast LUT with soft highlight/shadow roll-off.
 * 6. Restrained luminance-only separable local clarity pass (edge-safe on odd & even dimensions, halo-attenuated).
 * 7. Strict grayscale output packing (R == G == B, A == 255).
 */
object AutoBwProcessor {

    private const val MAX_LEVELS_GAIN = 2.2f
    private const val PROXY_TARGET_EDGE = 384
    private const val FLAT_SPAN_THRESHOLD = 4

    /**
     * Composites transparent pixels onto #000000 and extracts Rec. 709 luminance in [0..255].
     */
    fun extractLuma(argb: IntArray): ByteArray {
        val out = ByteArray(argb.size)
        for (i in argb.indices) {
            val px = argb[i]
            val a = (px ushr 24) and 0xFF
            val rawR = (px ushr 16) and 0xFF
            val rawG = (px ushr 8) and 0xFF
            val rawB = px and 0xFF
            val r: Int
            val g: Int
            val b: Int
            if (a == 255) {
                r = rawR
                g = rawG
                b = rawB
            } else if (a == 0) {
                out[i] = 0
                continue
            } else {
                r = (rawR * a + 127) / 255
                g = (rawG * a + 127) / 255
                b = (rawB * a + 127) / 255
            }
            val y = (0.2126f * r + 0.7152f * g + 0.0722f * b).roundToInt().coerceIn(0, 255)
            out[i] = y.toByte()
        }
        return out
    }

    /**
     * Computes histogram statistics strictly inside the given [region] bounds using
     * strided sampling (~384px proxy edge) for speed.
     */
    fun analyzeRegion(
        luma: ByteArray,
        width: Int,
        height: Int,
        region: IntBounds = IntBounds(0, 0, width, height)
    ): LumaStats {
        require(width > 0 && height > 0) { "Dimensions must be positive" }
        val left = region.left.coerceIn(0, width - 1)
        val top = region.top.coerceIn(0, height - 1)
        val right = region.right.coerceIn(left + 1, width)
        val bottom = region.bottom.coerceIn(top + 1, height)
        val rw = right - left
        val rh = bottom - top
        val step = maxOf(1, maxOf(rw, rh) / PROXY_TARGET_EDGE)

        val hist = IntArray(256)
        var count = 0
        var sum = 0.0
        var sumSq = 0.0

        var y = top
        while (y < bottom) {
            val rowOffset = y * width
            var x = left
            while (x < right) {
                val v = luma[rowOffset + x].toInt() and 0xFF
                hist[v]++
                sum += v
                sumSq += v.toDouble() * v.toDouble()
                count++
                x += step
            }
            y += step
        }

        return computeStatsFromHistogram(hist, count, sum, sumSq)
    }

    /**
     * Computes histogram statistics strictly inside a rotated 1:1 crop square by
     * inverse-rotating strided sample coordinates back into the unrotated preview luma buffer.
     */
    fun analyzeRotatedRegion(
        luma: ByteArray,
        previewW: Int,
        previewH: Int,
        baseW: Int,
        baseH: Int,
        crop: IntCropSquare,
        straightenDegrees: Float
    ): LumaStats {
        if (CropGeometry.exactCardinalAngle(straightenDegrees) == 0) {
            val region = CropGeometry.mapSourceCropToPreviewBounds(
                crop = crop,
                sourceW = baseW,
                sourceH = baseH,
                previewW = previewW,
                previewH = previewH
            )
            return analyzeRegion(luma, previewW, previewH, region)
        }

        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val (cosT, sinT) = CropGeometry.cosSinForAngle(straightenDegrees)
        val rcx = rotW * 0.5
        val rcy = rotH * 0.5
        val bcx = baseW * 0.5
        val bcy = baseH * 0.5
        val scaleX = previewW.toDouble() / baseW.toDouble()
        val scaleY = previewH.toDouble() / baseH.toDouble()
        val step = maxOf(1, crop.side / PROXY_TARGET_EDGE)

        val hist = IntArray(256)
        var count = 0
        var sum = 0.0
        var sumSq = 0.0

        val endX = crop.x + crop.side
        val endY = crop.y + crop.side
        var py = crop.y
        while (py < endY) {
            val dy = py + 0.5 - rcy
            var px = crop.x
            while (px < endX) {
                val dx = px + 0.5 - rcx
                val sx = (dx * cosT + dy * sinT + bcx) * scaleX
                val sy = (-dx * sinT + dy * cosT + bcy) * scaleY
                val ix = sx.roundToInt().coerceIn(0, previewW - 1)
                val iy = sy.roundToInt().coerceIn(0, previewH - 1)
                val v = luma[iy * previewW + ix].toInt() and 0xFF
                hist[v]++
                sum += v
                sumSq += v.toDouble() * v.toDouble()
                count++
                px += step
            }
            py += step
        }

        return computeStatsFromHistogram(hist, count, sum, sumSq)
    }

    private fun computeStatsFromHistogram(
        hist: IntArray,
        count: Int,
        sum: Double,
        sumSq: Double
    ): LumaStats {
        if (count == 0) {
            return LumaStats(0, 0, 128, 255, 255, 128f, 0f, 0)
        }

        val mean = (sum / count).toFloat()
        val variance = ((sumSq / count) - mean.toDouble() * mean.toDouble()).coerceAtLeast(0.0)
        val stdDev = sqrt(variance).toFloat()

        fun percentile(p: Float): Int {
            val target = (count * p).roundToInt().coerceIn(1, count)
            var acc = 0
            for (bin in 0..255) {
                acc += hist[bin]
                if (acc >= target) return bin
            }
            return 255
        }

        val p01 = percentile(0.01f)
        val p05 = percentile(0.05f)
        val p50 = percentile(0.50f)
        val p95 = percentile(0.95f)
        val p99 = percentile(0.99f)

        return LumaStats(
            p01 = p01,
            p05 = p05,
            p50 = p50,
            p95 = p95,
            p99 = p99,
            mean = mean,
            stdDev = stdDev,
            span = (p99 - p01).coerceAtLeast(0)
        )
    }

    /**
     * Builds a 256-entry adaptive tone LUT combining gain-clamped auto-levels,
     * conservative midtone gamma, and a scene-adaptive S-curve with soft roll-off.
     */
    fun buildToneLut(stats: LumaStats): IntArray {
        // Protect solid-color / completely flat inputs from amplifying quantization noise.
        if (stats.span < FLAT_SPAN_THRESHOLD) {
            return IntArray(256) { it }
        }

        // Low-key / high-key protection so night scenes stay moody and bright scenes stay airy.
        val rawBlack = when {
            stats.p50 < 55 -> stats.p01 * 0.45f
            stats.p50 > 200 -> stats.p01 * 0.85f
            else -> stats.p01.toFloat()
        }
        val rawWhite = when {
            stats.p50 > 200 -> 255f - (255f - stats.p99) * 0.45f
            stats.p50 < 55 -> 255f - (255f - stats.p99) * 0.85f
            else -> stats.p99.toFloat()
        }

        val effectiveSpan = (rawWhite - rawBlack).coerceAtLeast(FLAT_SPAN_THRESHOLD.toFloat())
        val rawGain = 251f / effectiveSpan
        val clampedGain = rawGain.coerceIn(1.0f, MAX_LEVELS_GAIN)

        // Blend stretch gently when image already uses nearly full dynamic range.
        val stretchStrength = when {
            stats.span >= 225 -> 0.35f
            stats.span <= 140 -> 1.0f
            else -> 1.0f - ((stats.span - 140f) / 85f) * 0.65f
        }.coerceIn(0.35f, 1.0f)

        val effectiveGain = 1.0f + (clampedGain - 1.0f) * stretchStrength
        val centerIn = (rawBlack + rawWhite) * 0.5f

        fun applyLevels(value: Float): Float {
            val stretched = if (clampedGain < rawGain) {
                // Gain was clamped: expand symmetrically around the range midpoint.
                127.5f + (value - centerIn) * clampedGain
            } else {
                2f + (value - rawBlack) * clampedGain
            }
            val blended = value + (stretched - value) * stretchStrength
            return blended.coerceIn(0f, 255f)
        }

        // Adaptive midtone gamma, gently engaged only for noticeably dark/bright medians.
        val postMedianNorm = (applyLevels(stats.p50.toFloat()) / 255f).coerceIn(0.01f, 0.99f)
        val gamma = if (postMedianNorm in 0.04f..0.96f && (postMedianNorm < 0.36f || postMedianNorm > 0.60f)) {
            val targetMid = (postMedianNorm + 0.45f * (0.46f - postMedianNorm)).coerceIn(0.06f, 0.92f)
            (ln(targetMid) / ln(postMedianNorm)).coerceIn(0.78f, 1.28f)
        } else {
            1.0f
        }

        // Scene-adaptive S-curve contrast based on post-levels tonal spread.
        val effStd = (stats.stdDev * effectiveGain).coerceIn(0f, 128f)
        val contrastK = when {
            effStd < 38f -> 0.28f
            effStd > 76f -> 0.08f
            else -> 0.28f - ((effStd - 38f) / 38f) * 0.20f
        }.coerceIn(0.08f, 0.28f)

        val slope = 1.0f + contrastK * 7.0f
        val sigMin = 1.0f / (1.0f + exp(slope * 0.5f))
        val sigMax = 1.0f / (1.0f + exp(-slope * 0.5f))
        val sigSpan = (sigMax - sigMin).coerceAtLeast(1e-5f)

        val lut = IntArray(256)
        for (i in 0..255) {
            var norm = applyLevels(i.toFloat()) / 255f
            if (gamma != 1.0f) {
                norm = norm.pow(gamma).coerceIn(0f, 1f)
            }
            val sVal = ((1.0f / (1.0f + exp(-slope * (norm - 0.5f)))) - sigMin) / sigSpan
            // Blend S-curve slightly with linear for natural shadow/highlight roll-off.
            val curved = norm * 0.15f + sVal * 0.85f
            lut[i] = (curved * 255f).roundToInt().coerceIn(0, 255)
        }
        return lut
    }

    /**
     * Applies [lut] to [luma], optionally runs a restrained, halo-attenuated,
     * edge-safe separable local clarity pass, and packs strict grayscale ARGB pixels.
     */
    fun applyLutAndClarity(
        luma: ByteArray,
        width: Int,
        height: Int,
        lut: IntArray,
        stats: LumaStats,
        includeClarity: Boolean = true
    ): IntArray {
        require(luma.size == width * height) { "Luma size ${luma.size} != ${width}x$height" }
        val total = width * height
        val mapped = IntArray(total)
        for (i in 0 until total) {
            mapped[i] = lut[luma[i].toInt() and 0xFF].coerceIn(0, 255)
        }

        val out = IntArray(total)
        val shouldClarify = includeClarity && minOf(width, height) >= 8 && stats.span >= FLAT_SPAN_THRESHOLD
        if (!shouldClarify) {
            for (i in 0 until total) {
                val y = mapped[i]
                out[i] = -0x1000000 or (y shl 16) or (y shl 8) or y
            }
            return out
        }

        val radius = (minOf(width, height) * 0.008f).roundToInt().coerceIn(1, 16)
        val blurred = separableBoxBlur(mapped, width, height, radius)
        val amount = (0.22f - ((stats.stdDev - 45f).coerceAtLeast(0f) / 160f)).coerceIn(0.10f, 0.22f)

        for (i in 0 until total) {
            val base = mapped[i].toFloat()
            val norm = base / 255f
            // Attenuate clarity near pure black and pure white to prevent HDR halos.
            val edgeDamp = (4f * norm * (1f - norm)).coerceIn(0.15f, 1f)
            val y = (base + amount * edgeDamp * (base - blurred[i])).roundToInt().coerceIn(0, 255)
            out[i] = -0x1000000 or (y shl 16) or (y shl 8) or y
        }
        return out
    }

    /**
     * Full automatic B&W conversion for an exact width x height ARGB pixel buffer.
     * Guarantees every output pixel satisfies R == G == B and A == 255.
     */
    fun processPixels(argb: IntArray, width: Int, height: Int): IntArray {
        require(argb.size == width * height) { "Pixel array size ${argb.size} != ${width}x$height" }
        val luma = extractLuma(argb)
        val stats = analyzeRegion(luma, width, height)
        val lut = buildToneLut(stats)
        return applyLutAndClarity(luma, width, height, lut, stats, includeClarity = true)
    }

    /**
     * Edge-clamped O(W*H) two-pass separable sliding-window box blur.
     * Safe for arbitrary odd and even widths/heights.
     */
    private fun separableBoxBlur(src: IntArray, width: Int, height: Int, radius: Int): FloatArray {
        val window = radius * 2 + 1
        val invWindow = 1f / window.toFloat()
        val horiz = FloatArray(src.size)
        val dst = FloatArray(src.size)

        // Horizontal pass
        for (y in 0 until height) {
            val row = y * width
            var sum = 0
            for (k in -radius..radius) {
                val cx = k.coerceIn(0, width - 1)
                sum += src[row + cx]
            }
            horiz[row] = sum * invWindow
            for (x in 1 until width) {
                val addX = (x + radius).coerceIn(0, width - 1)
                val remX = (x - radius - 1).coerceIn(0, width - 1)
                sum += src[row + addX] - src[row + remX]
                horiz[row + x] = sum * invWindow
            }
        }

        // Vertical pass
        for (x in 0 until width) {
            var sum = 0f
            for (k in -radius..radius) {
                val cy = k.coerceIn(0, height - 1)
                sum += horiz[cy * width + x]
            }
            dst[x] = sum * invWindow
            for (y in 1 until height) {
                val addY = (y + radius).coerceIn(0, height - 1)
                val remY = (y - radius - 1).coerceIn(0, height - 1)
                sum += horiz[addY * width + x] - horiz[remY * width + x]
                dst[y * width + x] = sum * invWindow
            }
        }

        return dst
    }
}
