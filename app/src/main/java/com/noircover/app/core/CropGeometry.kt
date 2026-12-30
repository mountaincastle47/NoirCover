package com.noircover.app.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Canonical 1:1 crop rectangle stored in exact post-EXIF integer source-image pixels.
 * Invariants against post-EXIF (sourceW, sourceH):
 * - minSide(sourceW, sourceH) <= side <= min(sourceW, sourceH)
 * - 0 <= x <= sourceW - side
 * - 0 <= y <= sourceH - side
 */
data class IntCropSquare(
    val x: Int,
    val y: Int,
    val side: Int
)

enum class CornerHandle {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

enum class NudgeDirection {
    UP,
    DOWN,
    LEFT,
    RIGHT
}

data class IntBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object CropGeometry {

    fun minSide(sourceW: Int, sourceH: Int): Int {
        require(sourceW > 0 && sourceH > 0) { "Source dimensions must be positive: ${sourceW}x$sourceH" }
        return minOf(64, minOf(sourceW, sourceH)).coerceAtLeast(1)
    }

    /**
     * Initializes the crop box:
     * - For 1:1 images (even or odd, e.g. 1001x1001), returns exact full square (0, 0, sourceW).
     * - For non-square images, returns the largest centered 1:1 square.
     */
    fun initialCrop(sourceW: Int, sourceH: Int): IntCropSquare {
        require(sourceW > 0 && sourceH > 0) { "Source dimensions must be positive: ${sourceW}x$sourceH" }
        val maxSide = minOf(sourceW, sourceH)
        return IntCropSquare(
            x = (sourceW - maxSide) / 2,
            y = (sourceH - maxSide) / 2,
            side = maxSide
        )
    }

    fun clamp(crop: IntCropSquare, sourceW: Int, sourceH: Int): IntCropSquare {
        val minS = minSide(sourceW, sourceH)
        val maxS = minOf(sourceW, sourceH)
        val side = crop.side.coerceIn(minS, maxS)
        val x = crop.x.coerceIn(0, sourceW - side)
        val y = crop.y.coerceIn(0, sourceH - side)
        return IntCropSquare(x = x, y = y, side = side)
    }

    fun nudge(
        crop: IntCropSquare,
        direction: NudgeDirection,
        stepPx: Int,
        sourceW: Int,
        sourceH: Int
    ): IntCropSquare {
        val safe = clamp(crop, sourceW, sourceH)
        val step = stepPx.coerceAtLeast(1)
        val maxX = sourceW - safe.side
        val maxY = sourceH - safe.side
        return when (direction) {
            NudgeDirection.UP -> safe.copy(y = (safe.y - step).coerceIn(0, maxY))
            NudgeDirection.DOWN -> safe.copy(y = (safe.y + step).coerceIn(0, maxY))
            NudgeDirection.LEFT -> safe.copy(x = (safe.x - step).coerceIn(0, maxX))
            NudgeDirection.RIGHT -> safe.copy(x = (safe.x + step).coerceIn(0, maxX))
        }
    }

    /**
     * Moves the crop square to the exact center of the source image WITHOUT changing `side`.
     */
    fun centerPreservingSize(
        crop: IntCropSquare,
        sourceW: Int,
        sourceH: Int
    ): IntCropSquare {
        val minS = minSide(sourceW, sourceH)
        val maxS = minOf(sourceW, sourceH)
        val side = crop.side.coerceIn(minS, maxS)
        return IntCropSquare(
            x = (sourceW - side) / 2,
            y = (sourceH - side) / 2,
            side = side
        )
    }

    /**
     * Restores the largest centered 1:1 square (distinct from size-preserving Center).
     */
    fun fitMax(sourceW: Int, sourceH: Int): IntCropSquare = initialCrop(sourceW, sourceH)

    /**
     * Anchor-based panning: always maps the total screen drag delta from gesture start
     * directly against exact (sourceW, sourceH) to prevent cumulative float drift.
     */
    fun panFromAnchor(
        startCrop: IntCropSquare,
        totalScreenDx: Float,
        totalScreenDy: Float,
        renderedW: Float,
        renderedH: Float,
        sourceW: Int,
        sourceH: Int
    ): IntCropSquare {
        val safe = clamp(startCrop, sourceW, sourceH)
        if (renderedW <= 0f || renderedH <= 0f) return safe
        val dxSrc = (totalScreenDx * (sourceW.toFloat() / renderedW)).roundToInt()
        val dySrc = (totalScreenDy * (sourceH.toFloat() / renderedH)).roundToInt()
        return IntCropSquare(
            x = (safe.x + dxSrc).coerceIn(0, sourceW - safe.side),
            y = (safe.y + dySrc).coerceIn(0, sourceH - safe.side),
            side = safe.side
        )
    }

    /**
     * Anchor-pinned 1:1 corner resize. The opposite corner remains strictly locked
     * at its exact integer source coordinate while dragging.
     */
    fun resizeCornerFromAnchor(
        startCrop: IntCropSquare,
        handle: CornerHandle,
        totalScreenDx: Float,
        totalScreenDy: Float,
        renderedW: Float,
        renderedH: Float,
        sourceW: Int,
        sourceH: Int
    ): IntCropSquare {
        val safe = clamp(startCrop, sourceW, sourceH)
        if (renderedW <= 0f || renderedH <= 0f) return safe
        val minS = minSide(sourceW, sourceH)
        val dxSrc = totalScreenDx * (sourceW.toFloat() / renderedW)
        val dySrc = totalScreenDy * (sourceH.toFloat() / renderedH)

        return when (handle) {
            CornerHandle.BOTTOM_RIGHT -> {
                val ax = safe.x
                val ay = safe.y
                val maxS = minOf(sourceW - ax, sourceH - ay)
                val delta = ((dxSrc + dySrc) * 0.5f).roundToInt()
                val newSide = (safe.side + delta).coerceIn(minS, maxS)
                IntCropSquare(x = ax, y = ay, side = newSide)
            }

            CornerHandle.TOP_LEFT -> {
                val ax = safe.x + safe.side
                val ay = safe.y + safe.side
                val maxS = minOf(ax, ay)
                val delta = ((-dxSrc - dySrc) * 0.5f).roundToInt()
                val newSide = (safe.side + delta).coerceIn(minS, maxS)
                IntCropSquare(x = ax - newSide, y = ay - newSide, side = newSide)
            }

            CornerHandle.TOP_RIGHT -> {
                val ax = safe.x
                val ay = safe.y + safe.side
                val maxS = minOf(sourceW - ax, ay)
                val delta = ((dxSrc - dySrc) * 0.5f).roundToInt()
                val newSide = (safe.side + delta).coerceIn(minS, maxS)
                IntCropSquare(x = ax, y = ay - newSide, side = newSide)
            }

            CornerHandle.BOTTOM_LEFT -> {
                val ax = safe.x + safe.side
                val ay = safe.y
                val maxS = minOf(ax, sourceH - ay)
                val delta = ((-dxSrc + dySrc) * 0.5f).roundToInt()
                val newSide = (safe.side + delta).coerceIn(minS, maxS)
                IntCropSquare(x = ax - newSide, y = ay, side = newSide)
            }
        }
    }

    /**
     * Center-anchored 1:1 pinch resize relative to gesture start.
     */
    fun pinchResizeFromAnchor(
        startCrop: IntCropSquare,
        zoomFactor: Float,
        sourceW: Int,
        sourceH: Int
    ): IntCropSquare {
        val safe = clamp(startCrop, sourceW, sourceH)
        if (!zoomFactor.isFinite() || zoomFactor <= 0f) return safe
        val minS = minSide(sourceW, sourceH)
        val maxS = minOf(sourceW, sourceH)
        val centerX = safe.x + safe.side * 0.5f
        val centerY = safe.y + safe.side * 0.5f
        val newSide = (safe.side * zoomFactor).roundToInt().coerceIn(minS, maxS)
        val newX = (centerX - newSide * 0.5f).roundToInt().coerceIn(0, sourceW - newSide)
        val newY = (centerY - newSide * 0.5f).roundToInt().coerceIn(0, sourceH - newSide)
        return IntCropSquare(x = newX, y = newY, side = newSide)
    }

    /**
     * Maps a source-pixel crop square to exact preview-bitmap integer bounds using true float
     * ratios against (sourceW, sourceH) — never assumes previewW * inSampleSize == sourceW.
     */
    fun mapSourceCropToPreviewBounds(
        crop: IntCropSquare,
        sourceW: Int,
        sourceH: Int,
        previewW: Int,
        previewH: Int
    ): IntBounds {
        require(previewW > 0 && previewH > 0) { "Preview dimensions must be positive: ${previewW}x$previewH" }
        val safe = clamp(crop, sourceW, sourceH)
        val scaleX = previewW.toFloat() / sourceW.toFloat()
        val scaleY = previewH.toFloat() / sourceH.toFloat()
        val left = (safe.x * scaleX).roundToInt().coerceIn(0, previewW - 1)
        val top = (safe.y * scaleY).roundToInt().coerceIn(0, previewH - 1)
        val right = ((safe.x + safe.side) * scaleX).roundToInt().coerceIn(left + 1, previewW)
        val bottom = ((safe.y + safe.side) * scaleY).roundToInt().coerceIn(top + 1, previewH)
        return IntBounds(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Returns the exact cardinal angle (0, 90, 180, or 270) when [degrees] lies within
     * quantization tolerance of a right angle after wrapping into [0°, 360°), else null.
     */
    fun exactCardinalAngle(degrees: Float): Int? {
        if (!degrees.isFinite()) return 0
        val norm = ((degrees % 360f) + 360f) % 360f
        return when {
            norm < 0.05f || norm > 359.95f -> 0
            abs(norm - 90f) < 0.05f -> 90
            abs(norm - 180f) < 0.05f -> 180
            abs(norm - 270f) < 0.05f -> 270
            else -> null
        }
    }

    /**
     * Exact (cos, sin) pair avoiding IEEE-754 drift at 0°, 90°, 180°, and 270°.
     */
    fun cosSinForAngle(degrees: Float): Pair<Double, Double> = when (exactCardinalAngle(degrees)) {
        0 -> 1.0 to 0.0
        90 -> 0.0 to 1.0
        180 -> -1.0 to 0.0
        270 -> 0.0 to -1.0
        else -> {
            val rad = Math.toRadians(degrees.toDouble())
            cos(rad) to sin(rad)
        }
    }

    /**
     * Exact bounding box dimensions for a (baseW, baseH) photo rotated by [straightenDegrees].
     */
    fun rotatedCanvasSize(baseW: Int, baseH: Int, straightenDegrees: Float): Pair<Int, Int> {
        require(baseW > 0 && baseH > 0) { "Base dimensions must be positive: ${baseW}x$baseH" }
        return when (exactCardinalAngle(straightenDegrees)) {
            0, 180 -> baseW to baseH
            90, 270 -> baseH to baseW
            else -> {
                val (cosT, sinT) = cosSinForAngle(straightenDegrees)
                val c = abs(cosT)
                val s = abs(sinT)
                val rotW = ceil(baseW * c + baseH * s).toInt().coerceAtLeast(1)
                val rotH = ceil(baseW * s + baseH * c).toInt().coerceAtLeast(1)
                rotW to rotH
            }
        }
    }

    /**
     * Returns true iff all 4 corners of the upright integer crop square (x, y, side)
     * in the rotated canvas frame lie strictly inside the unrotated photo bounds
     * (with a 0.5px safety margin on images >= 3px at non-cardinal angles to prevent bilinear edge bleed).
     */
    fun isSquareInsideRotated(
        x: Int,
        y: Int,
        side: Int,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): Boolean {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return side > 0 && x >= 0 && y >= 0 && x + side <= cardW && y + side <= cardH
        }
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        if (side <= 0 || x < 0 || y < 0 || x + side > rotW || y + side > rotH) return false

        val (cosT, sinT) = cosSinForAngle(straightenDegrees)
        val margin = if (baseW >= 3 && baseH >= 3) 0.5 else 0.0
        val halfW = baseW * 0.5 - margin
        val halfH = baseH * 0.5 - margin
        val rcx = rotW * 0.5
        val rcy = rotH * 0.5

        val x2 = x + side
        val y2 = y + side
        val cornersX = doubleArrayOf(x.toDouble(), x2.toDouble(), x.toDouble(), x2.toDouble())
        val cornersY = doubleArrayOf(y.toDouble(), y.toDouble(), y2.toDouble(), y2.toDouble())
        for (i in 0..3) {
            val dx = cornersX[i] - rcx
            val dy = cornersY[i] - rcy
            val u = dx * cosT + dy * sinT
            val v = -dx * sinT + dy * cosT
            if (abs(u) > halfW + 1e-6 || abs(v) > halfH + 1e-6) {
                return false
            }
        }
        return true
    }

    /**
     * Largest integer square side length that fits strictly inside the rotated photo
     * when centered (accounting for odd/even parity).
     */
    fun maxSideForAngle(baseW: Int, baseH: Int, straightenDegrees: Float): Int {
        require(baseW > 0 && baseH > 0) { "Base dimensions must be positive: ${baseW}x$baseH" }
        if (exactCardinalAngle(straightenDegrees) != null) return minOf(baseW, baseH)
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val (cosT, sinT) = cosSinForAngle(straightenDegrees)
        val k = abs(cosT) + abs(sinT)
        val margin = if (baseW >= 3 && baseH >= 3) 0.5 else 0.0
        val effMin = (minOf(baseW, baseH) - 2.0 * margin).coerceAtLeast(1.0)
        var candidate = floor(effMin / k).toInt().coerceIn(1, minOf(baseW, baseH))
        while (candidate > 1) {
            val cx = (rotW - candidate) / 2
            val cy = (rotH - candidate) / 2
            if (isSquareInsideRotated(cx, cy, candidate, baseW, baseH, straightenDegrees)) {
                break
            }
            candidate--
        }
        return candidate
    }

    fun minSideForAngle(baseW: Int, baseH: Int, straightenDegrees: Float): Int =
        minOf(64, maxSideForAngle(baseW, baseH, straightenDegrees)).coerceAtLeast(1)

    /**
     * Clamps [crop] strictly inside the rotated photo bounds using orthogonal projection
     * in the photo's local (u, v) frame, guaranteeing zero black corner wedges.
     */
    fun clampRotated(
        crop: IntCropSquare,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return clamp(crop, cardW, cardH)
        }
        val minS = minSideForAngle(baseW, baseH, straightenDegrees)
        val maxS = maxSideForAngle(baseW, baseH, straightenDegrees)
        val side = crop.side.coerceIn(minS, maxS)
        if (isSquareInsideRotated(crop.x, crop.y, side, baseW, baseH, straightenDegrees)) {
            return IntCropSquare(crop.x, crop.y, side)
        }

        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val (cosT, sinT) = cosSinForAngle(straightenDegrees)
        val k = abs(cosT) + abs(sinT)
        val margin = if (baseW >= 3 && baseH >= 3) 0.5 else 0.0
        val h = side * 0.5
        val uMax = (baseW * 0.5 - margin - h * k).coerceAtLeast(0.0)
        val vMax = (baseH * 0.5 - margin - h * k).coerceAtLeast(0.0)
        val rcx = rotW * 0.5
        val rcy = rotH * 0.5

        val mx = crop.x + h - rcx
        val my = crop.y + h - rcy
        val u = (mx * cosT + my * sinT).coerceIn(-uMax, uMax)
        val v = (-mx * sinT + my * cosT).coerceIn(-vMax, vMax)
        val pmx = u * cosT - v * sinT
        val pmy = u * sinT + v * cosT
        val targetX = pmx + rcx - h
        val targetY = pmy + rcy - h
        val rx = targetX.roundToInt()
        val ry = targetY.roundToInt()

        if (isSquareInsideRotated(rx, ry, side, baseW, baseH, straightenDegrees)) {
            return IntCropSquare(rx, ry, side)
        }

        var bestX = -1
        var bestY = -1
        var bestDistSq = Double.POSITIVE_INFINITY
        for (oy in -2..2) {
            for (ox in -2..2) {
                val cx = rx + ox
                val cy = ry + oy
                if (isSquareInsideRotated(cx, cy, side, baseW, baseH, straightenDegrees)) {
                    val ddx = cx - targetX
                    val ddy = cy - targetY
                    val dSq = ddx * ddx + ddy * ddy
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq
                        bestX = cx
                        bestY = cy
                    }
                }
            }
        }
        if (bestX >= 0) {
            return IntCropSquare(bestX, bestY, side)
        }
        return IntCropSquare((rotW - side) / 2, (rotH - side) / 2, side)
    }

    fun centerPreservingSizeRotated(
        crop: IntCropSquare,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return centerPreservingSize(crop, cardW, cardH)
        }
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val minS = minSideForAngle(baseW, baseH, straightenDegrees)
        val maxS = maxSideForAngle(baseW, baseH, straightenDegrees)
        val side = crop.side.coerceIn(minS, maxS)
        return clampRotated(
            IntCropSquare((rotW - side) / 2, (rotH - side) / 2, side),
            baseW,
            baseH,
            straightenDegrees
        )
    }

    fun fitMaxRotated(baseW: Int, baseH: Int, straightenDegrees: Float): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return fitMax(cardW, cardH)
        }
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val maxS = maxSideForAngle(baseW, baseH, straightenDegrees)
        return IntCropSquare((rotW - maxS) / 2, (rotH - maxS) / 2, maxS)
    }

    /**
     * Nudges strictly along the requested axis (perpendicular axis never drifts),
     * stopping cleanly against slanted rotated edges.
     */
    fun nudgeRotated(
        crop: IntCropSquare,
        direction: NudgeDirection,
        stepPx: Int,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return nudge(crop, direction, stepPx, cardW, cardH)
        }
        val safe = clampRotated(crop, baseW, baseH, straightenDegrees)
        val step = stepPx.coerceAtLeast(1)
        val dx = when (direction) {
            NudgeDirection.LEFT -> -1
            NudgeDirection.RIGHT -> 1
            else -> 0
        }
        val dy = when (direction) {
            NudgeDirection.UP -> -1
            NudgeDirection.DOWN -> 1
            else -> 0
        }

        val fullX = safe.x + dx * step
        val fullY = safe.y + dy * step
        if (isSquareInsideRotated(fullX, fullY, safe.side, baseW, baseH, straightenDegrees)) {
            return IntCropSquare(fullX, fullY, safe.side)
        }

        var lo = 0
        var hi = step - 1
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (isSquareInsideRotated(safe.x + dx * mid, safe.y + dy * mid, safe.side, baseW, baseH, straightenDegrees)) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return IntCropSquare(safe.x + dx * best, safe.y + dy * best, safe.side)
    }

    fun panFromAnchorRotated(
        startCrop: IntCropSquare,
        totalScreenDx: Float,
        totalScreenDy: Float,
        renderedW: Float,
        renderedH: Float,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return panFromAnchor(startCrop, totalScreenDx, totalScreenDy, renderedW, renderedH, cardW, cardH)
        }
        val safe = clampRotated(startCrop, baseW, baseH, straightenDegrees)
        if (renderedW <= 0f || renderedH <= 0f) return safe
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val dxSrc = (totalScreenDx * (rotW.toFloat() / renderedW)).roundToInt()
        val dySrc = (totalScreenDy * (rotH.toFloat() / renderedH)).roundToInt()
        return clampRotated(
            IntCropSquare(x = safe.x + dxSrc, y = safe.y + dySrc, side = safe.side),
            baseW,
            baseH,
            straightenDegrees
        )
    }

    fun resizeCornerFromAnchorRotated(
        startCrop: IntCropSquare,
        handle: CornerHandle,
        totalScreenDx: Float,
        totalScreenDy: Float,
        renderedW: Float,
        renderedH: Float,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return resizeCornerFromAnchor(
                startCrop, handle, totalScreenDx, totalScreenDy, renderedW, renderedH, cardW, cardH
            )
        }
        val safe = clampRotated(startCrop, baseW, baseH, straightenDegrees)
        if (renderedW <= 0f || renderedH <= 0f) return safe
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val minS = minSideForAngle(baseW, baseH, straightenDegrees)
        val maxS = maxSideForAngle(baseW, baseH, straightenDegrees)
        val dxSrc = totalScreenDx * (rotW.toFloat() / renderedW)
        val dySrc = totalScreenDy * (rotH.toFloat() / renderedH)

        val delta = when (handle) {
            CornerHandle.BOTTOM_RIGHT -> ((dxSrc + dySrc) * 0.5f).roundToInt()
            CornerHandle.TOP_LEFT -> ((-dxSrc - dySrc) * 0.5f).roundToInt()
            CornerHandle.TOP_RIGHT -> ((dxSrc - dySrc) * 0.5f).roundToInt()
            CornerHandle.BOTTOM_LEFT -> ((-dxSrc + dySrc) * 0.5f).roundToInt()
        }
        val desiredSide = (safe.side + delta).coerceIn(minS, maxS)

        fun buildForSide(s: Int): IntCropSquare = when (handle) {
            CornerHandle.BOTTOM_RIGHT -> IntCropSquare(safe.x, safe.y, s)
            CornerHandle.TOP_LEFT -> IntCropSquare(safe.x + safe.side - s, safe.y + safe.side - s, s)
            CornerHandle.TOP_RIGHT -> IntCropSquare(safe.x, safe.y + safe.side - s, s)
            CornerHandle.BOTTOM_LEFT -> IntCropSquare(safe.x + safe.side - s, safe.y, s)
        }

        val candidate = buildForSide(desiredSide)
        if (isSquareInsideRotated(candidate.x, candidate.y, candidate.side, baseW, baseH, straightenDegrees)) {
            return candidate
        }

        var lo = minS
        var hi = desiredSide - 1
        var bestSide = minS
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val test = buildForSide(mid)
            if (isSquareInsideRotated(test.x, test.y, test.side, baseW, baseH, straightenDegrees)) {
                bestSide = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val anchored = buildForSide(bestSide)
        return if (isSquareInsideRotated(anchored.x, anchored.y, anchored.side, baseW, baseH, straightenDegrees)) {
            anchored
        } else {
            clampRotated(anchored, baseW, baseH, straightenDegrees)
        }
    }

    fun pinchResizeFromAnchorRotated(
        startCrop: IntCropSquare,
        zoomFactor: Float,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float
    ): IntCropSquare {
        if (exactCardinalAngle(straightenDegrees) != null) {
            val (cardW, cardH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
            return pinchResizeFromAnchor(startCrop, zoomFactor, cardW, cardH)
        }
        val safe = clampRotated(startCrop, baseW, baseH, straightenDegrees)
        if (!zoomFactor.isFinite() || zoomFactor <= 0f) return safe
        val minS = minSideForAngle(baseW, baseH, straightenDegrees)
        val maxS = maxSideForAngle(baseW, baseH, straightenDegrees)
        val centerX = safe.x + safe.side * 0.5f
        val centerY = safe.y + safe.side * 0.5f
        val newSide = (safe.side * zoomFactor).roundToInt().coerceIn(minS, maxS)
        val newX = (centerX - newSide * 0.5f).roundToInt()
        val newY = (centerY - newSide * 0.5f).roundToInt()
        return clampRotated(IntCropSquare(newX, newY, newSide), baseW, baseH, straightenDegrees)
    }

    /**
     * Adjusts an anchor crop when the rotation angle changes so the framed subject center
     * tracks the photo and returning toward any cardinal (0°/90°/180°/270°) restores exact size.
     */
    fun adjustCropForStraightenChange(
        anchorCrop: IntCropSquare,
        anchorAngle: Float,
        newAngle: Float,
        baseW: Int,
        baseH: Int
    ): IntCropSquare {
        val (anchorRotW, anchorRotH) = rotatedCanvasSize(baseW, baseH, anchorAngle)
        val (newRotW, newRotH) = rotatedCanvasSize(baseW, baseH, newAngle)

        val (aCos, aSin) = cosSinForAngle(anchorAngle)
        val mx = anchorCrop.x + anchorCrop.side * 0.5 - anchorRotW * 0.5
        val my = anchorCrop.y + anchorCrop.side * 0.5 - anchorRotH * 0.5
        val u = mx * aCos + my * aSin
        val v = -mx * aSin + my * aCos

        val (nCos, nSin) = cosSinForAngle(newAngle)
        val newMx = u * nCos - v * nSin
        val newMy = u * nSin + v * nCos

        val targetX = (newMx + newRotW * 0.5 - anchorCrop.side * 0.5).roundToInt()
        val targetY = (newMy + newRotH * 0.5 - anchorCrop.side * 0.5).roundToInt()
        return clampRotated(
            IntCropSquare(x = targetX, y = targetY, side = anchorCrop.side),
            baseW,
            baseH,
            newAngle
        )
    }

    /**
     * Tight padded integer bounding box in unrotated (baseW, baseH) coordinates
     * enclosing all 4 inverse-rotated corners of [crop].
     */
    fun computeInverseSourceBoundingBox(
        crop: IntCropSquare,
        baseW: Int,
        baseH: Int,
        straightenDegrees: Float,
        padPx: Int = 2
    ): IntBounds {
        if (exactCardinalAngle(straightenDegrees) == 0) {
            val safe = clamp(crop, baseW, baseH)
            return IntBounds(
                left = safe.x,
                top = safe.y,
                right = safe.x + safe.side,
                bottom = safe.y + safe.side
            )
        }
        val (rotW, rotH) = rotatedCanvasSize(baseW, baseH, straightenDegrees)
        val (cosT, sinT) = cosSinForAngle(straightenDegrees)
        val rcx = rotW * 0.5
        val rcy = rotH * 0.5
        val bcx = baseW * 0.5
        val bcy = baseH * 0.5

        val x2 = crop.x + crop.side
        val y2 = crop.y + crop.side
        val cornersX = doubleArrayOf(crop.x.toDouble(), x2.toDouble(), crop.x.toDouble(), x2.toDouble())
        val cornersY = doubleArrayOf(crop.y.toDouble(), crop.y.toDouble(), y2.toDouble(), y2.toDouble())

        var minU = Double.POSITIVE_INFINITY
        var maxU = Double.NEGATIVE_INFINITY
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        for (i in 0..3) {
            val dx = cornersX[i] - rcx
            val dy = cornersY[i] - rcy
            val sx = dx * cosT + dy * sinT + bcx
            val sy = -dx * sinT + dy * cosT + bcy
            if (sx < minU) minU = sx
            if (sx > maxU) maxU = sx
            if (sy < minV) minV = sy
            if (sy > maxV) maxV = sy
        }

        val left = (floor(minU).toInt() - padPx).coerceIn(0, baseW - 1)
        val top = (floor(minV).toInt() - padPx).coerceIn(0, baseH - 1)
        val right = (ceil(maxU).toInt() + padPx).coerceIn(left + 1, baseW)
        val bottom = (ceil(maxV).toInt() + padPx).coerceIn(top + 1, baseH)
        return IntBounds(left = left, top = top, right = right, bottom = bottom)
    }
}
