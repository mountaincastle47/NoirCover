package com.noircover.app.core

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class PromptPin(
    val point: NormPoint,
    val positive: Boolean
)

/**
 * Accumulates an optional drawn-circle bounding box plus chronological user refinement pins
 * (`+` include / `−` exclude) for Instagram-sticker-style iterative SlimSAM segmentation.
 */
data class InteractivePromptSession(
    val initialBoxNorm: FloatArray? = null,
    val initialCircleMask: SubjectMask? = null,
    val seedPins: List<PromptPin> = emptyList(),
    val userPins: List<PromptPin> = emptyList()
) {
    val isEmpty: Boolean
        get() = initialBoxNorm == null && seedPins.isEmpty() && userPins.isEmpty()

    fun withAddedPin(point: NormPoint, positive: Boolean): InteractivePromptSession {
        val clamped = NormPoint(point.x.coerceIn(0f, 1f), point.y.coerceIn(0f, 1f))
        return copy(userPins = userPins + PromptPin(clamped, positive))
    }

    fun withoutLastPin(): InteractivePromptSession {
        if (userPins.isEmpty()) return this
        return copy(userPins = userPins.dropLast(1))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is InteractivePromptSession) return false
        val boxEq = (initialBoxNorm == null && other.initialBoxNorm == null) ||
            (initialBoxNorm != null && other.initialBoxNorm != null && initialBoxNorm.contentEquals(other.initialBoxNorm))
        return boxEq && initialCircleMask == other.initialCircleMask &&
            seedPins == other.seedPins && userPins == other.userPins
    }

    override fun hashCode(): Int {
        var r = initialBoxNorm?.contentHashCode() ?: 0
        r = 31 * r + (initialCircleMask?.hashCode() ?: 0)
        r = 31 * r + seedPins.hashCode()
        r = 31 * r + userPins.hashCode()
        return r
    }

    companion object {
        fun fromCircle(
            polygonBaseNorm: List<NormPoint>,
            workW: Int,
            workH: Int
        ): InteractivePromptSession {
            if (polygonBaseNorm.size < 3) {
                return if (polygonBaseNorm.isNotEmpty()) {
                    InteractivePromptSession().withAddedPin(polygonBaseNorm[0], true)
                } else {
                    InteractivePromptSession()
                }
            }
            val polyWorkPts = polygonBaseNorm.map {
                (it.x.coerceIn(0f, 1f) * workW).coerceIn(0f, (workW - 1).toFloat()) to
                    (it.y.coerceIn(0f, 1f) * workH).coerceIn(0f, (workH - 1).toFloat())
            }
            val circleMask = SubjectMaskGeometry.rasterizePolygon(workW, workH, polyWorkPts)
            val (bounds, fallbackCenter) = SubjectMaskGeometry.polygonBoundsAndCentroid(polyWorkPts, workW, workH)
                ?: return InteractivePromptSession().withAddedPin(polygonBaseNorm[0], true)

            val boxNorm = floatArrayOf(
                (bounds.left.toFloat() / workW.toFloat()).coerceIn(0f, 1f),
                (bounds.top.toFloat() / workH.toFloat()).coerceIn(0f, 1f),
                (bounds.right.toFloat() / workW.toFloat()).coerceIn(0f, 1f),
                (bounds.bottom.toFloat() / workH.toFloat()).coerceIn(0f, 1f)
            )

            val seeds = ArrayList<PromptPin>(10)
            val interior = OnnxSegmentationCodec.selectWellSpacedInteriorPoints(circleMask, bounds, maxPoints = 3)
            if (interior.isEmpty()) {
                val c = SubjectMaskGeometry.maskCentroid(circleMask) ?: fallbackCenter
                seeds.add(
                    PromptPin(
                        NormPoint(
                            (c.first / workW.toFloat()).coerceIn(0f, 1f),
                            (c.second / workH.toFloat()).coerceIn(0f, 1f)
                        ),
                        positive = true
                    )
                )
            } else {
                for (pt in interior) seeds.add(PromptPin(pt, positive = true))
            }

            val cx = (bounds.left + bounds.right) * 0.5f
            val cy = (bounds.top + bounds.bottom) * 0.5f
            val rx = max(4f, bounds.width * 0.60f)
            val ry = max(4f, bounds.height * 0.60f)
            val ringCount = 6
            for (i in 0 until ringCount) {
                val theta = (2.0 * PI * i) / ringCount.toDouble()
                val ix = (cx + cos(theta).toFloat() * rx).roundToInt()
                val iy = (cy + sin(theta).toFloat() * ry).roundToInt()
                if (ix in 0 until workW && iy in 0 until workH && circleMask.pixels[iy * workW + ix].toInt() == 0) {
                    seeds.add(
                        PromptPin(
                            NormPoint(
                                ((ix + 0.5f) / workW.toFloat()).coerceIn(0f, 1f),
                                ((iy + 0.5f) / workH.toFloat()).coerceIn(0f, 1f)
                            ),
                            positive = false
                        )
                    )
                }
            }

            return InteractivePromptSession(
                initialBoxNorm = boxNorm,
                initialCircleMask = circleMask,
                seedPins = seeds,
                userPins = emptyList()
            )
        }
    }
}

data class SamImageTransform(
    val origW: Int,
    val origH: Int,
    val scaledW: Int,
    val scaledH: Int,
    val scale: Float,
    val padSize: Int = 1024
)

data class SamPrompt(
    val points: FloatArray,
    val labels: LongArray,
    val numPoints: Int,
    val isCirclePrompt: Boolean,
    val anchorNorm: NormPoint,
    val positiveNorms: List<NormPoint> = listOf(anchorNorm),
    val negativeNorms: List<NormPoint> = emptyList(),
    val circleMask: SubjectMask? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SamPrompt) return false
        return numPoints == other.numPoints &&
            isCirclePrompt == other.isCirclePrompt &&
            anchorNorm == other.anchorNorm &&
            positiveNorms == other.positiveNorms &&
            negativeNorms == other.negativeNorms &&
            points.contentEquals(other.points) &&
            labels.contentEquals(other.labels) &&
            circleMask == other.circleMask
    }

    override fun hashCode(): Int {
        var result = points.contentHashCode()
        result = 31 * result + labels.contentHashCode()
        result = 31 * result + numPoints
        result = 31 * result + isCirclePrompt.hashCode()
        result = 31 * result + anchorNorm.hashCode()
        result = 31 * result + positiveNorms.hashCode()
        result = 31 * result + negativeNorms.hashCode()
        result = 31 * result + (circleMask?.hashCode() ?: 0)
        return result
    }
}

/**
 * Pure-Kotlin tensor preprocessing, iterative prompt encoding, and mask post-processing for
 * RMBG-1.4 (`model_quantized.onnx`) and SlimSAM-77 (`vision_encoder_quantized.onnx` +
 * `prompt_encoder_mask_decoder_quantized.onnx`).
 */
object OnnxSegmentationCodec {

    const val RMBG_INPUT_SIZE = 1024
    const val SAM_PAD_SIZE = 1024

    private const val IMAGENET_MEAN_R = 0.485f
    private const val IMAGENET_MEAN_G = 0.456f
    private const val IMAGENET_MEAN_B = 0.406f
    private const val IMAGENET_INV_STD_R = 1f / 0.229f
    private const val IMAGENET_INV_STD_G = 1f / 0.224f
    private const val IMAGENET_INV_STD_B = 1f / 0.225f

    const val SAM_LABEL_NEGATIVE = 0L
    const val SAM_LABEL_POSITIVE = 1L
    const val SAM_LABEL_BOX_TOP_LEFT = 2L
    const val SAM_LABEL_BOX_BOTTOM_RIGHT = 3L

    fun packRmbgInput(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        targetSize: Int = RMBG_INPUT_SIZE
    ): FloatArray {
        require(width > 0 && height > 0 && targetSize > 0)
        require(argbPixels.size == width * height)

        val plane = targetSize * targetSize
        val out = FloatArray(3 * plane)
        val gOffset = plane
        val bOffset = plane * 2
        val inv255 = 1f / 255f

        val scaleX = width.toFloat() / targetSize.toFloat()
        val scaleY = height.toFloat() / targetSize.toFloat()

        for (dy in 0 until targetSize) {
            val sy = ((dy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (height - 1).toFloat())
            val y0 = floor(sy).toInt()
            val y1 = min(y0 + 1, height - 1)
            val wy = sy - y0
            val oneMinusWy = 1f - wy
            val row0 = y0 * width
            val row1 = y1 * width
            val dstRow = dy * targetSize

            for (dx in 0 until targetSize) {
                val sx = ((dx + 0.5f) * scaleX - 0.5f).coerceIn(0f, (width - 1).toFloat())
                val x0 = floor(sx).toInt()
                val x1 = min(x0 + 1, width - 1)
                val wx = sx - x0
                val oneMinusWx = 1f - wx

                val c00 = argbPixels[row0 + x0]
                val c10 = argbPixels[row0 + x1]
                val c01 = argbPixels[row1 + x0]
                val c11 = argbPixels[row1 + x1]

                val w00 = oneMinusWx * oneMinusWy
                val w10 = wx * oneMinusWy
                val w01 = oneMinusWx * wy
                val w11 = wx * wy

                val r = ((c00 ushr 16) and 0xFF) * w00 +
                    ((c10 ushr 16) and 0xFF) * w10 +
                    ((c01 ushr 16) and 0xFF) * w01 +
                    ((c11 ushr 16) and 0xFF) * w11
                val g = ((c00 ushr 8) and 0xFF) * w00 +
                    ((c10 ushr 8) and 0xFF) * w10 +
                    ((c01 ushr 8) and 0xFF) * w01 +
                    ((c11 ushr 8) and 0xFF) * w11
                val b = (c00 and 0xFF) * w00 +
                    (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 +
                    (c11 and 0xFF) * w11

                val idx = dstRow + dx
                out[idx] = r * inv255 - 0.5f
                out[gOffset + idx] = g * inv255 - 0.5f
                out[bOffset + idx] = b * inv255 - 0.5f
            }
        }
        return out
    }

    fun decodeRmbgOutput(
        rawMap: FloatArray,
        mapW: Int,
        mapH: Int,
        targetW: Int,
        targetH: Int,
        threshold: Float = 0.5f,
        minRatioOfLargest: Double = 0.15,
        minAreaFraction: Double = 0.0025
    ): SubjectMask? {
        if (mapW <= 0 || mapH <= 0 || targetW <= 0 || targetH <= 0) return null
        if (rawMap.size < mapW * mapH) return null

        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY
        val mapTotal = mapW * mapH
        for (i in 0 until mapTotal) {
            val v = rawMap[i]
            if (!v.isFinite()) continue
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }
        val span = maxVal - minVal
        if (!span.isFinite() || span < 1e-5f) return null

        val invSpan = 1f / span
        val out = ByteArray(targetW * targetH)
        val scaleX = mapW.toFloat() / targetW.toFloat()
        val scaleY = mapH.toFloat() / targetH.toFloat()

        for (dy in 0 until targetH) {
            val sy = ((dy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (mapH - 1).toFloat())
            val y0 = floor(sy).toInt()
            val y1 = min(y0 + 1, mapH - 1)
            val wy = sy - y0
            val oneMinusWy = 1f - wy
            val row0 = y0 * mapW
            val row1 = y1 * mapW
            val dstRow = dy * targetW

            for (dx in 0 until targetW) {
                val sx = ((dx + 0.5f) * scaleX - 0.5f).coerceIn(0f, (mapW - 1).toFloat())
                val x0 = floor(sx).toInt()
                val x1 = min(x0 + 1, mapW - 1)
                val wx = sx - x0
                val oneMinusWx = 1f - wx

                val v00 = (rawMap[row0 + x0] - minVal) * invSpan
                val v10 = (rawMap[row0 + x1] - minVal) * invSpan
                val v01 = (rawMap[row1 + x0] - minVal) * invSpan
                val v11 = (rawMap[row1 + x1] - minVal) * invSpan

                val valNorm = (v00 * oneMinusWx + v10 * wx) * oneMinusWy +
                    (v01 * oneMinusWx + v11 * wx) * wy
                out[dstRow + dx] = if (valNorm >= threshold) 1 else 0
            }
        }

        val minComponentPx = max(16, (targetW * targetH * minAreaFraction).toInt())
        val rawMask = SubjectMask(targetW, targetH, out)
        val filtered = filterProminentForegroundGroup(
            mask = rawMask,
            minRatioOfLargest = minRatioOfLargest,
            minComponentPixels = minComponentPx
        )
        if (filtered.isEmpty()) return null
        return SubjectMaskGeometry.morphCloseAndClean(filtered)
    }

    fun filterProminentForegroundGroup(
        mask: SubjectMask,
        minRatioOfLargest: Double = 0.15,
        minComponentPixels: Int = 16
    ): SubjectMask {
        val w = mask.width
        val h = mask.height
        val src = mask.pixels
        val visited = ByteArray(w * h)
        val queue = IntArray(w * h)
        val comps = ArrayList<IntArray>(8)
        var largest = 0

        for (start in src.indices) {
            if (src[start].toInt() == 0 || visited[start].toInt() != 0) continue
            var head = 0
            var tail = 0
            visited[start] = 1
            queue[tail++] = start
            while (head < tail) {
                val idx = queue[head++]
                val x = idx % w
                val y = idx / w
                if (x > 0) {
                    val n = idx - 1
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1; queue[tail++] = n
                    }
                }
                if (x + 1 < w) {
                    val n = idx + 1
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1; queue[tail++] = n
                    }
                }
                if (y > 0) {
                    val n = idx - w
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1; queue[tail++] = n
                    }
                }
                if (y + 1 < h) {
                    val n = idx + w
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1; queue[tail++] = n
                    }
                }
            }
            if (tail > largest) largest = tail
            comps.add(queue.copyOf(tail))
        }

        val minKeep = max(minComponentPixels, (largest * minRatioOfLargest).toInt())
        val out = ByteArray(w * h)
        for (comp in comps) {
            if (comp.size >= minKeep) {
                for (idx in comp) out[idx] = 1
            }
        }
        return SubjectMask(w, h, out)
    }

    fun computeSamTransform(
        origW: Int,
        origH: Int,
        padSize: Int = SAM_PAD_SIZE
    ): SamImageTransform {
        require(origW > 0 && origH > 0 && padSize > 0)
        val scale = padSize.toFloat() / max(origW, origH).toFloat()
        val scaledW = (origW * scale).roundToInt().coerceIn(1, padSize)
        val scaledH = (origH * scale).roundToInt().coerceIn(1, padSize)
        return SamImageTransform(origW, origH, scaledW, scaledH, scale, padSize)
    }

    fun packSamInput(
        argbPixels: IntArray,
        origW: Int,
        origH: Int,
        transform: SamImageTransform
    ): FloatArray {
        require(origW == transform.origW && origH == transform.origH)
        require(argbPixels.size == origW * origH)

        val pad = transform.padSize
        val plane = pad * pad
        val out = FloatArray(3 * plane)
        val gOffset = plane
        val bOffset = plane * 2
        val inv255 = 1f / 255f

        val scaleX = origW.toFloat() / transform.scaledW.toFloat()
        val scaleY = origH.toFloat() / transform.scaledH.toFloat()

        for (dy in 0 until transform.scaledH) {
            val sy = ((dy + 0.5f) * scaleY - 0.5f).coerceIn(0f, (origH - 1).toFloat())
            val y0 = floor(sy).toInt()
            val y1 = min(y0 + 1, origH - 1)
            val wy = sy - y0
            val oneMinusWy = 1f - wy
            val row0 = y0 * origW
            val row1 = y1 * origW
            val dstRow = dy * pad

            for (dx in 0 until transform.scaledW) {
                val sx = ((dx + 0.5f) * scaleX - 0.5f).coerceIn(0f, (origW - 1).toFloat())
                val x0 = floor(sx).toInt()
                val x1 = min(x0 + 1, origW - 1)
                val wx = sx - x0
                val oneMinusWx = 1f - wx

                val c00 = argbPixels[row0 + x0]
                val c10 = argbPixels[row0 + x1]
                val c01 = argbPixels[row1 + x0]
                val c11 = argbPixels[row1 + x1]

                val w00 = oneMinusWx * oneMinusWy
                val w10 = wx * oneMinusWy
                val w01 = oneMinusWx * wy
                val w11 = wx * wy

                val r = (((c00 ushr 16) and 0xFF) * w00 +
                    ((c10 ushr 16) and 0xFF) * w10 +
                    ((c01 ushr 16) and 0xFF) * w01 +
                    ((c11 ushr 16) and 0xFF) * w11) * inv255
                val g = (((c00 ushr 8) and 0xFF) * w00 +
                    ((c10 ushr 8) and 0xFF) * w10 +
                    ((c01 ushr 8) and 0xFF) * w01 +
                    ((c11 ushr 8) and 0xFF) * w11) * inv255
                val b = ((c00 and 0xFF) * w00 +
                    (c10 and 0xFF) * w10 +
                    (c01 and 0xFF) * w01 +
                    (c11 and 0xFF) * w11) * inv255

                val idx = dstRow + dx
                out[idx] = (r - IMAGENET_MEAN_R) * IMAGENET_INV_STD_R
                out[gOffset + idx] = (g - IMAGENET_MEAN_G) * IMAGENET_INV_STD_G
                out[bOffset + idx] = (b - IMAGENET_MEAN_B) * IMAGENET_INV_STD_B
            }
        }
        return out
    }

    fun buildSessionPrompt(
        session: InteractivePromptSession,
        transform: SamImageTransform
    ): SamPrompt? {
        if (session.isEmpty) return null
        val toSamX = { nx: Float ->
            (nx.coerceIn(0f, 1f) * transform.scaledW).coerceIn(0f, (transform.scaledW - 1).toFloat())
        }
        val toSamY = { ny: Float ->
            (ny.coerceIn(0f, 1f) * transform.scaledH).coerceIn(0f, (transform.scaledH - 1).toFloat())
        }

        val ptsList = ArrayList<Float>(32)
        val lblList = ArrayList<Long>(16)
        val posNorms = ArrayList<NormPoint>(8)
        val negNorms = ArrayList<NormPoint>(8)

        val baseBox = session.initialBoxNorm?.copyOf()
        if (baseBox != null) {
            for (pin in session.userPins) {
                if (pin.positive) {
                    baseBox[0] = min(baseBox[0], (pin.point.x - 0.02f).coerceIn(0f, 1f))
                    baseBox[1] = min(baseBox[1], (pin.point.y - 0.02f).coerceIn(0f, 1f))
                    baseBox[2] = max(baseBox[2], (pin.point.x + 0.02f).coerceIn(0f, 1f))
                    baseBox[3] = max(baseBox[3], (pin.point.y + 0.02f).coerceIn(0f, 1f))
                }
            }
            ptsList.add(toSamX(baseBox[0])); ptsList.add(toSamY(baseBox[1])); lblList.add(SAM_LABEL_BOX_TOP_LEFT)
            ptsList.add(toSamX(baseBox[2])); ptsList.add(toSamY(baseBox[3])); lblList.add(SAM_LABEL_BOX_BOTTOM_RIGHT)
        }

        val activePins: List<PromptPin> = if (session.userPins.isEmpty()) {
            session.seedPins
        } else if (session.userPins.any { it.positive }) {
            session.userPins
        } else {
            // Only negative pins added after a circle -> keep non-conflicting interior positive seeds.
            val kept = ArrayList<PromptPin>()
            for (sp in session.seedPins) {
                if (!sp.positive) continue
                val closeToNeg = session.userPins.any { up ->
                    !up.positive && hypot(sp.point.x - up.point.x, sp.point.y - up.point.y) < 0.08f
                }
                if (!closeToNeg) kept.add(sp)
            }
            kept.addAll(session.userPins)
            kept
        }

        for (i in activePins.indices) {
            val pin = activePins[i]
            val superseded = ((i + 1) until activePins.size).any { j ->
                val later = activePins[j]
                later.positive != pin.positive &&
                    hypot(later.point.x - pin.point.x, later.point.y - pin.point.y) < 0.055f
            }
            if (superseded) continue
            ptsList.add(toSamX(pin.point.x))
            ptsList.add(toSamY(pin.point.y))
            if (pin.positive) {
                lblList.add(SAM_LABEL_POSITIVE)
                posNorms.add(pin.point)
            } else {
                lblList.add(SAM_LABEL_NEGATIVE)
                negNorms.add(pin.point)
            }
        }

        if (lblList.isEmpty()) return null
        val isInitialCircle = session.initialCircleMask != null && session.userPins.isEmpty()
        val anchor = posNorms.firstOrNull() ?: NormPoint(0.5f, 0.5f)
        return SamPrompt(
            points = ptsList.toFloatArray(),
            labels = lblList.toLongArray(),
            numPoints = lblList.size,
            isCirclePrompt = isInitialCircle,
            anchorNorm = anchor,
            positiveNorms = posNorms,
            negativeNorms = negNorms,
            circleMask = if (isInitialCircle) session.initialCircleMask else null
        )
    }

    fun buildTapPrompt(
        tapBaseNorm: NormPoint,
        transform: SamImageTransform
    ): SamPrompt = buildSessionPrompt(
        InteractivePromptSession().withAddedPin(tapBaseNorm, true),
        transform
    )!!

    fun buildCirclePrompt(
        polygonBaseNorm: List<NormPoint>,
        workW: Int,
        workH: Int,
        transform: SamImageTransform
    ): SamPrompt = buildSessionPrompt(
        InteractivePromptSession.fromCircle(polygonBaseNorm, workW, workH),
        transform
    )!!

    internal fun selectWellSpacedInteriorPoints(
        mask: SubjectMask,
        bounds: IntBounds,
        maxPoints: Int
    ): List<NormPoint> {
        val w = mask.width
        val h = mask.height
        val p = mask.pixels
        val candidates = ArrayList<Pair<Int, Int>>(maxPoints)

        fun tryAdd(x: Int, y: Int) {
            if (candidates.size >= maxPoints) return
            val cx = x.coerceIn(0, w - 1)
            val cy = y.coerceIn(0, h - 1)
            if (p[cy * w + cx].toInt() != 0 && candidates.none { it.first == cx && it.second == cy }) {
                candidates.add(cx to cy)
            }
        }

        SubjectMaskGeometry.maskCentroid(mask)?.let { (mx, my) -> tryAdd(mx.toInt(), my.toInt()) }
        val bw = bounds.width.toFloat()
        val bh = bounds.height.toFloat()
        val offsets = arrayOf(0.33f to 0.33f, 0.67f to 0.33f, 0.33f to 0.67f, 0.67f to 0.67f)
        for ((ox, oy) in offsets) {
            tryAdd((bounds.left + bw * ox).toInt(), (bounds.top + bh * oy).toInt())
        }
        if (candidates.isEmpty()) {
            return SubjectMaskGeometry.sampleInteriorPoints(mask, maxPoints = maxPoints)
        }
        return candidates.map { (x, y) ->
            NormPoint(
                x = ((x + 0.5f) / w.toFloat()).coerceIn(0f, 1f),
                y = ((y + 0.5f) / h.toFloat()).coerceIn(0f, 1f)
            )
        }
    }

    fun decodeSamMultiMask(
        predMasks: FloatArray,
        iouScores: FloatArray,
        numMasks: Int,
        maskH: Int,
        maskW: Int,
        transform: SamImageTransform,
        targetW: Int,
        targetH: Int,
        prompt: SamPrompt
    ): SubjectMask? {
        if (numMasks <= 0 || maskH <= 0 || maskW <= 0 || targetW <= 0 || targetH <= 0) return null
        val maskPlane = maskH * maskW
        if (predMasks.size < numMasks * maskPlane || iouScores.size < numMasks) return null

        val validW = (transform.scaledW.toFloat() / transform.padSize.toFloat()) * maskW.toFloat()
        val validH = (transform.scaledH.toFloat() / transform.padSize.toFloat()) * maskH.toFloat()
        val maxValidX = (maskW - 1).toFloat()
        val maxValidY = (maskH - 1).toFloat()
        val totalPx = (targetW * targetH).toDouble()

        val circleMaskAligned = prompt.circleMask?.let {
            if (it.width == targetW && it.height == targetH) it
            else SubjectMaskGeometry.resizeNearest(it, targetW, targetH)
        }

        var bestMask: SubjectMask? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (m in 0 until numMasks) {
            val baseOffset = m * maskPlane
            val out = ByteArray(targetW * targetH)
            var count = 0

            for (dy in 0 until targetH) {
                val sy = (((dy + 0.5f) / targetH.toFloat()) * validH - 0.5f).coerceIn(0f, maxValidY)
                val y0 = floor(sy).toInt()
                val y1 = min(y0 + 1, maskH - 1)
                val wy = sy - y0
                val oneMinusWy = 1f - wy
                val row0 = baseOffset + y0 * maskW
                val row1 = baseOffset + y1 * maskW
                val dstRow = dy * targetW

                for (dx in 0 until targetW) {
                    val sx = (((dx + 0.5f) / targetW.toFloat()) * validW - 0.5f).coerceIn(0f, maxValidX)
                    val x0 = floor(sx).toInt()
                    val x1 = min(x0 + 1, maskW - 1)
                    val wx = sx - x0
                    val oneMinusWx = 1f - wx

                    val logit = (predMasks[row0 + x0] * oneMinusWx + predMasks[row0 + x1] * wx) * oneMinusWy +
                        (predMasks[row1 + x0] * oneMinusWx + predMasks[row1 + x1] * wx) * wy
                    if (logit > 0f) {
                        out[dstRow + dx] = 1
                        count++
                    }
                }
            }

            if (count == 0) continue
            val areaFrac = count.toDouble() / totalPx
            val iouPred = iouScores[m].toDouble().coerceIn(0.0, 1.5)
            val candidate = SubjectMask(targetW, targetH, out)

            val posRecall = if (prompt.positiveNorms.isEmpty()) 1.0 else {
                prompt.positiveNorms.count { p ->
                    val ax = (p.x * targetW).toInt().coerceIn(0, targetW - 1)
                    val ay = (p.y * targetH).toInt().coerceIn(0, targetH - 1)
                    out[ay * targetW + ax].toInt() != 0
                }.toDouble() / prompt.positiveNorms.size.toDouble()
            }
            val negReject = if (prompt.negativeNorms.isEmpty()) 1.0 else {
                prompt.negativeNorms.count { p ->
                    val ax = (p.x * targetW).toInt().coerceIn(0, targetW - 1)
                    val ay = (p.y * targetH).toInt().coerceIn(0, targetH - 1)
                    out[ay * targetW + ax].toInt() == 0
                }.toDouble() / prompt.negativeNorms.size.toDouble()
            }

            val score = if (prompt.isCirclePrompt && circleMaskAligned != null) {
                val overlapIoU = SubjectMaskGeometry.computeIoU(candidate, circleMaskAligned)
                val containment = SubjectMaskGeometry.computeContainment(candidate, circleMaskAligned)
                if (areaFrac > 0.96 || areaFrac < 0.001) {
                    -10.0 + iouPred
                } else {
                    iouPred * 0.45 + overlapIoU * 0.30 + containment * 0.10 + posRecall * 0.10 + negReject * 0.05
                }
            } else {
                var s = iouPred * 0.65 + posRecall * 0.35 + negReject * 0.30
                if (areaFrac !in 0.001..0.95) s -= 1.0
                if (areaFrac >= 0.02) s += 0.04
                s
            }

            if (score > bestScore) {
                bestScore = score
                bestMask = candidate
            }
        }

        val chosen = bestMask ?: return null
        val cleaned = if (prompt.isCirclePrompt && circleMaskAligned != null) {
            keepComponentsOverlappingSeed(chosen, circleMaskAligned, prompt.positiveNorms)
        } else if (prompt.positiveNorms.isNotEmpty()) {
            keepComponentsForPositivePoints(chosen, prompt.positiveNorms)
        } else {
            SubjectMaskGeometry.keepLargestComponent(chosen, minPixels = 8)
        }
        if (cleaned.isEmpty()) return null
        return SubjectMaskGeometry.morphCloseAndClean(cleaned)
    }

    private fun keepComponentsForPositivePoints(
        mask: SubjectMask,
        positiveNorms: List<NormPoint>
    ): SubjectMask {
        val w = mask.width
        val h = mask.height
        val src = mask.pixels
        val rMax = max(3, min(w, h) / 40)
        val visited = ByteArray(w * h)
        val queue = IntArray(w * h)
        var keptAny = false

        for (p in positiveNorms) {
            val ax = (p.x * w).toInt().coerceIn(0, w - 1)
            val ay = (p.y * h).toInt().coerceIn(0, h - 1)
            val anchorIdx = ay * w + ax

            var seed = if (src[anchorIdx].toInt() != 0) anchorIdx else -1
            if (seed < 0) {
                search@ for (r in 1..rMax) {
                    val y0 = (ay - r).coerceAtLeast(0)
                    val y1 = (ay + r).coerceAtMost(h - 1)
                    val x0 = (ax - r).coerceAtLeast(0)
                    val x1 = (ax + r).coerceAtMost(w - 1)
                    for (y in y0..y1) {
                        val row = y * w
                        for (x in x0..x1) {
                            if (src[row + x].toInt() != 0) {
                                seed = row + x
                                break@search
                            }
                        }
                    }
                }
            }
            if (seed < 0 || visited[seed].toInt() != 0) continue

            var head = 0
            var tail = 0
            visited[seed] = 1
            queue[tail++] = seed
            while (head < tail) {
                val idx = queue[head++]
                val x = idx % w
                val y = idx / w
                if (x > 0 && src[idx - 1].toInt() != 0 && visited[idx - 1].toInt() == 0) {
                    visited[idx - 1] = 1; queue[tail++] = idx - 1
                }
                if (x + 1 < w && src[idx + 1].toInt() != 0 && visited[idx + 1].toInt() == 0) {
                    visited[idx + 1] = 1; queue[tail++] = idx + 1
                }
                if (y > 0 && src[idx - w].toInt() != 0 && visited[idx - w].toInt() == 0) {
                    visited[idx - w] = 1; queue[tail++] = idx - w
                }
                if (y + 1 < h && src[idx + w].toInt() != 0 && visited[idx + w].toInt() == 0) {
                    visited[idx + w] = 1; queue[tail++] = idx + w
                }
            }
            if (tail >= 8) keptAny = true
        }
        return if (keptAny) SubjectMask(w, h, visited) else SubjectMaskGeometry.keepLargestComponent(mask, 8)
    }

    private fun keepComponentsOverlappingSeed(
        mask: SubjectMask,
        seedMask: SubjectMask,
        positiveNorms: List<NormPoint>
    ): SubjectMask {
        val w = mask.width
        val h = mask.height
        val src = mask.pixels
        val seed = seedMask.pixels
        val visited = ByteArray(w * h)
        val queue = IntArray(w * h)
        val out = ByteArray(w * h)
        var keptAny = false

        for (start in src.indices) {
            if (src[start].toInt() == 0 || visited[start].toInt() != 0) continue
            var head = 0
            var tail = 0
            var hitsSeed = 0
            visited[start] = 1
            queue[tail++] = start
            while (head < tail) {
                val idx = queue[head++]
                if (seed[idx].toInt() != 0) hitsSeed++
                val x = idx % w
                val y = idx / w
                if (x > 0 && src[idx - 1].toInt() != 0 && visited[idx - 1].toInt() == 0) {
                    visited[idx - 1] = 1; queue[tail++] = idx - 1
                }
                if (x + 1 < w && src[idx + 1].toInt() != 0 && visited[idx + 1].toInt() == 0) {
                    visited[idx + 1] = 1; queue[tail++] = idx + 1
                }
                if (y > 0 && src[idx - w].toInt() != 0 && visited[idx - w].toInt() == 0) {
                    visited[idx - w] = 1; queue[tail++] = idx - w
                }
                if (y + 1 < h && src[idx + w].toInt() != 0 && visited[idx + w].toInt() == 0) {
                    visited[idx + w] = 1; queue[tail++] = idx + w
                }
            }
            if (tail >= 8 && (hitsSeed >= 4 || hitsSeed.toDouble() / tail.toDouble() >= 0.08)) {
                for (i in 0 until tail) out[queue[i]] = 1
                keptAny = true
            }
        }
        return if (keptAny) SubjectMask(w, h, out) else keepComponentsForPositivePoints(mask, positiveNorms)
    }
}
