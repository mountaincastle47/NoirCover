package com.noircover.app.core

import com.noircover.app.data.SubjectCenterAnchor
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Binary foreground/subject mask stored in post-EXIF unflipped base image coordinate space
 * (`pixels[y * width + x]` is `0` for background and `1` for subject).
 */
data class SubjectMask(
    val width: Int,
    val height: Int,
    val pixels: ByteArray
) {
    init {
        require(width > 0 && height > 0) { "Mask dimensions must be positive: ${width}x$height" }
        require(pixels.size == width * height) {
            "Mask buffer size ${pixels.size} does not match ${width}x$height"
        }
    }

    fun countSelected(): Int {
        var count = 0
        for (i in pixels.indices) {
            if (pixels[i].toInt() != 0) count++
        }
        return count
    }

    fun isEmpty(): Boolean {
        for (i in pixels.indices) {
            if (pixels[i].toInt() != 0) return false
        }
        return true
    }

    fun clone(): SubjectMask = SubjectMask(width, height, pixels.copyOf())

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SubjectMask) return false
        return width == other.width && height == other.height && pixels.contentEquals(other.pixels)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + pixels.contentHashCode()
        return result
    }
}

/**
 * Subject bounds and center metrics expressed in rotated-canvas `(rotW, rotH)` integer-pixel space.
 */
data class SubjectMetrics(
    val minX: Double,
    val minY: Double,
    val maxX: Double,
    val maxY: Double,
    val centroidX: Double,
    val centroidY: Double,
    val pixelCount: Int
) {
    val width: Double get() = (maxX - minX).coerceAtLeast(1.0)
    val height: Double get() = (maxY - minY).coerceAtLeast(1.0)

    fun anchorPoint(anchor: SubjectCenterAnchor): Pair<Double, Double> = when (anchor) {
        SubjectCenterAnchor.BOUNDING_BOX -> ((minX + maxX) * 0.5) to ((minY + maxY) * 0.5)
        SubjectCenterAnchor.CENTROID -> centroidX to centroidY
    }
}

/**
 * Normalized point in `[0f, 1f]` of the post-EXIF unflipped base image.
 */
data class NormPoint(
    val x: Float,
    val y: Float
)

enum class MaskCombineMode {
    REPLACE,
    ADD,
    ERASE
}

/**
 * Pure-Kotlin geometry, coordinate mapping, rasterization, cleanup, and undo/redo history
 * for NoirCover's subject mask engine.
 */
object SubjectMaskGeometry {

    const val DEFAULT_MASK_MAX_EDGE = 512

    fun emptyMask(width: Int, height: Int): SubjectMask =
        SubjectMask(width, height, ByteArray(width * height))

    fun maskDimensionsFor(
        baseW: Int,
        baseH: Int,
        maxEdge: Int = DEFAULT_MASK_MAX_EDGE
    ): Pair<Int, Int> {
        require(baseW > 0 && baseH > 0) { "Base dimensions must be positive: ${baseW}x$baseH" }
        val limit = maxEdge.coerceAtLeast(16)
        val maxDim = max(baseW, baseH)
        if (maxDim <= limit) return baseW to baseH
        val scale = limit.toDouble() / maxDim.toDouble()
        val w = (baseW * scale).roundToInt().coerceAtLeast(1)
        val h = (baseH * scale).roundToInt().coerceAtLeast(1)
        return w to h
    }

    /**
     * Exact forward mapping from unflipped base normalized coords `[0, 1]` to rotated canvas pixels.
     */
    fun baseNormToRotatedCanvas(
        nx: Double,
        ny: Double,
        baseW: Int,
        baseH: Int,
        transform: ImageTransform
    ): Pair<Double, Double> {
        val bx = if (transform.isFlippedHorizontal) (1.0 - nx) * baseW else nx * baseW
        val by = ny * baseH
        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseW, baseH, transform.normalizedRotation)
        val (cosT, sinT) = CropGeometry.cosSinForAngle(transform.normalizedRotation)
        val dx = bx - baseW * 0.5
        val dy = by - baseH * 0.5
        val rx = dx * cosT - dy * sinT + rotW * 0.5
        val ry = dx * sinT + dy * cosT + rotH * 0.5
        return rx to ry
    }

    /**
     * Exact inverse mapping from rotated canvas pixels back to unflipped base normalized coords `[0, 1]`.
     */
    fun rotatedCanvasToBaseNorm(
        rx: Double,
        ry: Double,
        baseW: Int,
        baseH: Int,
        transform: ImageTransform
    ): NormPoint {
        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseW, baseH, transform.normalizedRotation)
        val (cosT, sinT) = CropGeometry.cosSinForAngle(transform.normalizedRotation)
        val dx = rx - rotW * 0.5
        val dy = ry - rotH * 0.5
        val bx = dx * cosT + dy * sinT + baseW * 0.5
        val by = -dx * sinT + dy * cosT + baseH * 0.5
        val u = if (transform.isFlippedHorizontal) 1.0 - (bx / baseW) else bx / baseW
        val v = by / baseH
        return NormPoint(
            x = u.toFloat().coerceIn(0f, 1f),
            y = v.toFloat().coerceIn(0f, 1f)
        )
    }

    /**
     * Computes subject bounding box & pixel center-of-mass in rotated-canvas pixel coordinates.
     * Returns `null` if the mask has zero selected pixels.
     */
    fun computeMetricsInRotatedCanvas(
        mask: SubjectMask,
        baseW: Int,
        baseH: Int,
        transform: ImageTransform
    ): SubjectMetrics? {
        if (baseW <= 0 || baseH <= 0) return null
        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseW, baseH, transform.normalizedRotation)
        val (cosT, sinT) = CropGeometry.cosSinForAngle(transform.normalizedRotation)
        val flip = transform.isFlippedHorizontal
        val mw = mask.width
        val mh = mask.height
        val invMw = 1.0 / mw.toDouble()
        val invMh = 1.0 / mh.toDouble()
        val halfBaseW = baseW * 0.5
        val halfBaseH = baseH * 0.5
        val halfRotW = rotW * 0.5
        val halfRotH = rotH * 0.5
        val pixels = mask.pixels

        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var sumX = 0.0
        var sumY = 0.0
        var count = 0

        for (my in 0 until mh) {
            val ny = (my + 0.5) * invMh
            val dy = ny * baseH - halfBaseH
            val rowOffset = my * mw
            for (mx in 0 until mw) {
                if (pixels[rowOffset + mx].toInt() == 0) continue
                val nx = (mx + 0.5) * invMw
                val bx = if (flip) (1.0 - nx) * baseW else nx * baseW
                val dx = bx - halfBaseW
                val rx = dx * cosT - dy * sinT + halfRotW
                val ry = dx * sinT + dy * cosT + halfRotH

                if (rx < minX) minX = rx
                if (rx > maxX) maxX = rx
                if (ry < minY) minY = ry
                if (ry > maxY) maxY = ry
                sumX += rx
                sumY += ry
                count++
            }
        }

        if (count == 0) return null

        val padX = 0.5 * baseW.toDouble() * invMw
        val padY = 0.5 * baseH.toDouble() * invMh
        val halfCell = max(padX, padY)
        return SubjectMetrics(
            minX = (minX - halfCell).coerceIn(0.0, rotW.toDouble()),
            minY = (minY - halfCell).coerceIn(0.0, rotH.toDouble()),
            maxX = (maxX + halfCell).coerceIn(0.0, rotW.toDouble()),
            maxY = (maxY + halfCell).coerceIn(0.0, rotH.toDouble()),
            centroidX = (sumX / count).coerceIn(0.0, rotW.toDouble()),
            centroidY = (sumY / count).coerceIn(0.0, rotH.toDouble()),
            pixelCount = count
        )
    }

    /**
     * Moves the 1:1 crop square so its center aligns with the subject anchor while
     * strictly preserving `crop.side` (clamped cleanly inside rotated photo bounds).
     */
    fun centerOnSubjectPreservingSize(
        crop: IntCropSquare,
        metrics: SubjectMetrics,
        anchor: SubjectCenterAnchor,
        baseW: Int,
        baseH: Int,
        rotationDegrees: Float
    ): IntCropSquare {
        val minS = CropGeometry.minSideForAngle(baseW, baseH, rotationDegrees)
        val maxS = CropGeometry.maxSideForAngle(baseW, baseH, rotationDegrees)
        val side = crop.side.coerceIn(minS, maxS)
        val (ax, ay) = metrics.anchorPoint(anchor)
        val desiredX = (ax - side * 0.5).roundToInt()
        val desiredY = (ay - side * 0.5).roundToInt()
        return CropGeometry.clampRotated(
            crop = IntCropSquare(x = desiredX, y = desiredY, side = side),
            baseW = baseW,
            baseH = baseH,
            straightenDegrees = rotationDegrees
        )
    }

    /**
     * Resizes and centers the 1:1 crop square tightly around the subject with balanced breathing room.
     */
    fun fitSubjectCrop(
        metrics: SubjectMetrics,
        anchor: SubjectCenterAnchor,
        baseW: Int,
        baseH: Int,
        rotationDegrees: Float,
        paddingRatio: Float = 0.14f
    ): IntCropSquare {
        val minS = CropGeometry.minSideForAngle(baseW, baseH, rotationDegrees)
        val maxS = CropGeometry.maxSideForAngle(baseW, baseH, rotationDegrees)
        val span = max(metrics.width, metrics.height)
        val pad = paddingRatio.coerceAtLeast(0f).toDouble()
        val desiredSide = ceil(span * (1.0 + 2.0 * pad)).toInt().coerceIn(minS, maxS)
        val (ax, ay) = metrics.anchorPoint(anchor)
        val desiredX = (ax - desiredSide * 0.5).roundToInt()
        val desiredY = (ay - desiredSide * 0.5).roundToInt()
        return CropGeometry.clampRotated(
            crop = IntCropSquare(x = desiredX, y = desiredY, side = desiredSide),
            baseW = baseW,
            baseH = baseH,
            straightenDegrees = rotationDegrees
        )
    }

    /**
     * Draws a continuous anti-gap circular brush capsule along `(fromX, fromY) -> (toX, toY)`
     * in mask pixel coordinates. Returns a new [SubjectMask] instance.
     */
    fun applyBrushStroke(
        mask: SubjectMask,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        radiusPx: Float,
        add: Boolean
    ): SubjectMask {
        val out = mask.pixels.copyOf()
        applyBrushStrokeInPlace(
            pixels = out,
            width = mask.width,
            height = mask.height,
            fromX = fromX,
            fromY = fromY,
            toX = toX,
            toY = toY,
            radiusPx = radiusPx,
            value = if (add) 1 else 0
        )
        return SubjectMask(mask.width, mask.height, out)
    }

    fun applyBrushStrokeInPlace(
        pixels: ByteArray,
        width: Int,
        height: Int,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        radiusPx: Float,
        value: Byte
    ) {
        val r = radiusPx.coerceAtLeast(0.75f)
        val rSq = r * r
        val minX = floor(min(fromX, toX) - r).toInt().coerceIn(0, width - 1)
        val maxX = ceil(max(fromX, toX) + r).toInt().coerceIn(0, width - 1)
        val minY = floor(min(fromY, toY) - r).toInt().coerceIn(0, height - 1)
        val maxY = ceil(max(fromY, toY) + r).toInt().coerceIn(0, height - 1)

        val vx = toX - fromX
        val vy = toY - fromY
        val lenSq = vx * vx + vy * vy

        for (y in minY..maxY) {
            val py = y + 0.5f
            val rowOffset = y * width
            for (x in minX..maxX) {
                val px = x + 0.5f
                val distSq = if (lenSq <= 1e-5f) {
                    val dx = px - fromX
                    val dy = py - fromY
                    dx * dx + dy * dy
                } else {
                    val t = (((px - fromX) * vx + (py - fromY) * vy) / lenSq).coerceIn(0f, 1f)
                    val cx = fromX + t * vx
                    val cy = fromY + t * vy
                    val dx = px - cx
                    val dy = py - cy
                    dx * dx + dy * dy
                }
                if (distSq <= rSq) {
                    pixels[rowOffset + x] = value
                }
            }
        }
    }

    /**
     * Exact even-odd scanline polygon rasterizer in mask pixel space.
     */
    fun rasterizePolygon(
        width: Int,
        height: Int,
        polygonMaskPts: List<Pair<Float, Float>>
    ): SubjectMask {
        val out = ByteArray(width * height)
        if (polygonMaskPts.size < 3) return SubjectMask(width, height, out)

        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in polygonMaskPts) {
            if (p.second < minY) minY = p.second
            if (p.second > maxY) maxY = p.second
        }
        val yStart = floor(minY).toInt().coerceIn(0, height - 1)
        val yEnd = ceil(maxY).toInt().coerceIn(0, height - 1)

        val intersections = FloatArray(polygonMaskPts.size)
        val n = polygonMaskPts.size

        for (y in yStart..yEnd) {
            val scanY = y + 0.5f
            var hitCount = 0
            var j = n - 1
            for (i in 0 until n) {
                val yi = polygonMaskPts[i].second
                val yj = polygonMaskPts[j].second
                if ((yi > scanY) != (yj > scanY)) {
                    val xi = polygonMaskPts[i].first
                    val xj = polygonMaskPts[j].first
                    val ix = xi + (scanY - yi) * (xj - xi) / (yj - yi)
                    intersections[hitCount++] = ix
                }
                j = i
            }
            if (hitCount < 2) continue
            // Insertion sort tiny intersection array.
            for (i in 1 until hitCount) {
                val key = intersections[i]
                var k = i - 1
                while (k >= 0 && intersections[k] > key) {
                    intersections[k + 1] = intersections[k]
                    k--
                }
                intersections[k + 1] = key
            }
            val rowOffset = y * width
            var idx = 0
            while (idx + 1 < hitCount) {
                val x0 = ceil(intersections[idx] - 0.5f).toInt().coerceIn(0, width - 1)
                val x1 = floor(intersections[idx + 1] - 0.5f).toInt().coerceIn(0, width - 1)
                if (x0 <= x1) {
                    for (x in x0..x1) {
                        out[rowOffset + x] = 1
                    }
                }
                idx += 2
            }
        }
        return SubjectMask(width, height, out)
    }

    fun applyPolygonLasso(
        base: SubjectMask?,
        width: Int,
        height: Int,
        polygonMaskPts: List<Pair<Float, Float>>,
        mode: MaskCombineMode
    ): SubjectMask {
        val poly = rasterizePolygon(width, height, polygonMaskPts)
        return combineMasks(base, poly, mode)
    }

    fun combineMasks(
        base: SubjectMask?,
        incoming: SubjectMask,
        mode: MaskCombineMode
    ): SubjectMask {
        if (mode == MaskCombineMode.REPLACE || base == null || base.width != incoming.width || base.height != incoming.height) {
            return if (mode == MaskCombineMode.ERASE && base == null) {
                emptyMask(incoming.width, incoming.height)
            } else {
                incoming.clone()
            }
        }
        val out = ByteArray(incoming.pixels.size)
        val b = base.pixels
        val inc = incoming.pixels
        when (mode) {
            MaskCombineMode.ADD -> {
                for (i in out.indices) {
                    out[i] = if (b[i].toInt() != 0 || inc[i].toInt() != 0) 1 else 0
                }
            }
            MaskCombineMode.ERASE -> {
                for (i in out.indices) {
                    out[i] = if (b[i].toInt() != 0 && inc[i].toInt() == 0) 1 else 0
                }
            }
            MaskCombineMode.REPLACE -> Unit
        }
        return SubjectMask(incoming.width, incoming.height, out)
    }

    /**
     * Resizes a binary mask using nearest-neighbor sampling (exact edge preservation).
     */
    fun resizeNearest(mask: SubjectMask, targetW: Int, targetH: Int): SubjectMask {
        if (mask.width == targetW && mask.height == targetH) return mask.clone()
        val out = ByteArray(targetW * targetH)
        val sx = mask.width.toDouble() / targetW.toDouble()
        val sy = mask.height.toDouble() / targetH.toDouble()
        for (y in 0 until targetH) {
            val my = (y * sy).toInt().coerceIn(0, mask.height - 1)
            val srcRow = my * mask.width
            val dstRow = y * targetW
            for (x in 0 until targetW) {
                val mx = (x * sx).toInt().coerceIn(0, mask.width - 1)
                out[dstRow + x] = mask.pixels[srcRow + mx]
            }
        }
        return SubjectMask(targetW, targetH, out)
    }

    /**
     * Keeps only the largest 4-connected foreground component (iterative BFS, stack-safe).
     */
    fun keepLargestComponent(mask: SubjectMask, minPixels: Int = 8): SubjectMask {
        val w = mask.width
        val h = mask.height
        val src = mask.pixels
        val visited = ByteArray(w * h)
        val queue = IntArray(w * h)
        val currentComp = IntArray(w * h)

        var bestComp: IntArray? = null
        var bestSize = 0

        for (start in src.indices) {
            if (src[start].toInt() == 0 || visited[start].toInt() != 0) continue
            var head = 0
            var tail = 0
            var compLen = 0
            visited[start] = 1
            queue[tail++] = start
            while (head < tail) {
                val idx = queue[head++]
                currentComp[compLen++] = idx
                val x = idx % w
                val y = idx / w
                if (x > 0) {
                    val n = idx - 1
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1
                        queue[tail++] = n
                    }
                }
                if (x + 1 < w) {
                    val n = idx + 1
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1
                        queue[tail++] = n
                    }
                }
                if (y > 0) {
                    val n = idx - w
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1
                        queue[tail++] = n
                    }
                }
                if (y + 1 < h) {
                    val n = idx + w
                    if (src[n].toInt() != 0 && visited[n].toInt() == 0) {
                        visited[n] = 1
                        queue[tail++] = n
                    }
                }
            }
            if (compLen > bestSize) {
                bestSize = compLen
                bestComp = currentComp.copyOf(compLen)
            }
        }

        val out = ByteArray(w * h)
        if (bestComp != null && bestSize >= minPixels) {
            for (idx in bestComp) {
                out[idx] = 1
            }
        }
        return SubjectMask(w, h, out)
    }

    /**
     * Lightweight 3x3 morphological closing (dilate then erode) to fill tiny pinholes and
     * smooth jagged edges without blurring corners.
     */
    fun morphCloseAndClean(mask: SubjectMask): SubjectMask {
        val w = mask.width
        val h = mask.height
        if (w < 3 || h < 3) return mask.clone()
        val dilated = morphOp(mask.pixels, w, h, dilate = true)
        val closed = morphOp(dilated, w, h, dilate = false)
        return SubjectMask(w, h, closed)
    }

    private fun morphOp(src: ByteArray, w: Int, h: Int, dilate: Boolean): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val y0 = (y - 1).coerceAtLeast(0)
            val y1 = (y + 1).coerceAtMost(h - 1)
            val rowOffset = y * w
            for (x in 0 until w) {
                val x0 = (x - 1).coerceAtLeast(0)
                val x1 = (x + 1).coerceAtMost(w - 1)
                var hit = if (dilate) false else true
                outer@ for (ny in y0..y1) {
                    val nRow = ny * w
                    for (nx in x0..x1) {
                        val v = src[nRow + nx].toInt() != 0
                        if (dilate && v) {
                            hit = true
                            break@outer
                        }
                        if (!dilate && !v) {
                            hit = false
                            break@outer
                        }
                    }
                }
                out[rowOffset + x] = if (hit) 1 else 0
            }
        }
        return out
    }

    /**
     * Computes IoU (intersection-over-union) between two same-size binary masks.
     */
    fun computeIoU(a: SubjectMask, b: SubjectMask): Double {
        if (a.width != b.width || a.height != b.height) return 0.0
        var intersection = 0
        var union = 0
        for (i in a.pixels.indices) {
            val av = a.pixels[i].toInt() != 0
            val bv = b.pixels[i].toInt() != 0
            if (av && bv) intersection++
            if (av || bv) union++
        }
        return if (union == 0) 0.0 else intersection.toDouble() / union.toDouble()
    }

    /**
     * Fraction of `inner` pixels covered by `candidate`.
     */
    fun computeContainment(candidate: SubjectMask, container: SubjectMask): Double {
        if (candidate.width != container.width || candidate.height != container.height) return 0.0
        var candCount = 0
        var insideCount = 0
        for (i in candidate.pixels.indices) {
            if (candidate.pixels[i].toInt() != 0) {
                candCount++
                if (container.pixels[i].toInt() != 0) insideCount++
            }
        }
        return if (candCount == 0) 0.0 else insideCount.toDouble() / candCount.toDouble()
    }

    /**
     * Distance from point to polygon centroid normalized by polygon span (helper for seed picking).
     */
    fun polygonBoundsAndCentroid(
        polygonMaskPts: List<Pair<Float, Float>>,
        width: Int,
        height: Int
    ): Pair<IntBounds, Pair<Float, Float>>? {
        if (polygonMaskPts.size < 3) return null
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var sx = 0.0
        var sy = 0.0
        for ((x, y) in polygonMaskPts) {
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
            sx += x
            sy += y
        }
        val left = floor(minX).toInt().coerceIn(0, width - 1)
        val top = floor(minY).toInt().coerceIn(0, height - 1)
        val right = ceil(maxX).toInt().coerceIn(left + 1, width)
        val bottom = ceil(maxY).toInt().coerceIn(top + 1, height)
        val cx = (sx / polygonMaskPts.size).toFloat().coerceIn(0f, (width - 1).toFloat())
        val cy = (sy / polygonMaskPts.size).toFloat().coerceIn(0f, (height - 1).toFloat())
        return IntBounds(left, top, right, bottom) to (cx to cy)
    }

    /**
     * Computes interior centroid of a rasterized mask.
     */
    fun maskCentroid(mask: SubjectMask): Pair<Float, Float>? {
        var sx = 0.0
        var sy = 0.0
        var count = 0
        val w = mask.width
        val h = mask.height
        val p = mask.pixels
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (p[row + x].toInt() != 0) {
                    sx += x + 0.5
                    sy += y + 0.5
                    count++
                }
            }
        }
        if (count == 0) return null
        return (sx / count).toFloat() to (sy / count).toFloat()
    }

    /**
     * Approximates a safe distance transform inside the mask to pick interior scribble points.
     */
    fun sampleInteriorPoints(mask: SubjectMask, maxPoints: Int = 18): List<NormPoint> {
        val w = mask.width
        val h = mask.height
        val p = mask.pixels
        val centroid = maskCentroid(mask) ?: return emptyList()
        val chosen = ArrayList<Pair<Int, Int>>(maxPoints)

        // Find bounding box of selected pixels.
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (p[row + x].toInt() != 0) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX) return emptyList()

        val cx = centroid.first.toInt().coerceIn(0, w - 1)
        val cy = centroid.second.toInt().coerceIn(0, h - 1)
        if (p[cy * w + cx].toInt() != 0) {
            chosen.add(cx to cy)
        }

        val stepX = max(1, (maxX - minX) / 5)
        val stepY = max(1, (maxY - minY) / 5)
        for (y in (minY + stepY / 2)..maxY step stepY) {
            if (chosen.size >= maxPoints) break
            val row = y * w
            for (x in (minX + stepX / 2)..maxX step stepX) {
                if (chosen.size >= maxPoints) break
                if (p[row + x].toInt() != 0 && chosen.none { it.first == x && it.second == y }) {
                    // Prefer points slightly away from edges.
                    val inCore = x > 1 && x + 1 < w && y > 1 && y + 1 < h &&
                        p[row + x - 1].toInt() != 0 && p[row + x + 1].toInt() != 0 &&
                        p[(y - 1) * w + x].toInt() != 0 && p[(y + 1) * w + x].toInt() != 0
                    if (inCore) chosen.add(x to y)
                }
            }
        }

        if (chosen.isEmpty()) {
            // Fallback to first few selected pixels.
            for (i in p.indices) {
                if (p[i].toInt() != 0) {
                    chosen.add((i % w) to (i / w))
                    if (chosen.size >= maxPoints) break
                }
            }
        }

        return chosen.map { (x, y) ->
            NormPoint(
                x = ((x + 0.5f) / w.toFloat()).coerceIn(0f, 1f),
                y = ((y + 0.5f) / h.toFloat()).coerceIn(0f, 1f)
            )
        }
    }

    /**
     * Distance between two mask points (utility for tests/gesture filtering).
     */
    fun distance(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        return sqrt(dx * dx + dy * dy)
    }
}

/**
 * Bounded Undo / Redo snapshot stack for manual mask editing sessions.
 */
class MaskHistoryStack(
    initialMask: SubjectMask?,
    private val maxEntries: Int = 20
) {
    private val undoStack = ArrayList<SubjectMask?>()
    private val redoStack = ArrayList<SubjectMask?>()
    var current: SubjectMask? = initialMask?.clone()
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun push(next: SubjectMask?) {
        undoStack.add(current?.clone())
        while (undoStack.size > maxEntries) {
            undoStack.removeAt(0)
        }
        redoStack.clear()
        current = next?.clone()
    }

    fun undo(): SubjectMask? {
        if (undoStack.isEmpty()) return current
        redoStack.add(current?.clone())
        current = undoStack.removeAt(undoStack.lastIndex)?.clone()
        return current?.clone()
    }

    fun redo(): SubjectMask? {
        if (redoStack.isEmpty()) return current
        undoStack.add(current?.clone())
        current = redoStack.removeAt(redoStack.lastIndex)?.clone()
        return current?.clone()
    }

    fun clearHistory(newCurrent: SubjectMask? = current) {
        undoStack.clear()
        redoStack.clear()
        current = newCurrent?.clone()
    }
}
