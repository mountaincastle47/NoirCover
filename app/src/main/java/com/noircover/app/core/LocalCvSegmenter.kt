package com.noircover.app.core

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Tier-3 pure-Kotlin computer vision segmenter:
 * - Automatic main-subject saliency segmentation using border color models + center prior + Otsu threshold.
 * - Edge-aware color-distance lasso segmentation (GrabCut-lite) for offline / fallback Circle-to-Select.
 *
 * Zero Android framework imports so all algorithms are unit-testable on the JVM.
 */
object LocalCvSegmenter {

    /**
     * Automatically isolates the primary salient subject against the border background palette.
     * Returns `null` when the image is effectively uniform or yields no plausible foreground object.
     */
    fun detectMainSubject(
        argbPixels: IntArray,
        width: Int,
        height: Int
    ): SubjectMask? {
        if (width < 8 || height < 8 || argbPixels.size != width * height) return null

        val borderSamples = sampleBorderColors(argbPixels, width, height)
        if (borderSamples.isEmpty()) return null
        val bgClusters = buildColorClusters(borderSamples, k = 4)
        if (bgClusters.isEmpty()) return null

        val total = width * height
        val saliency = FloatArray(total)
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val invRx = 1f / max(1f, width * 0.5f)
        val invRy = 1f / max(1f, height * 0.5f)

        var maxSal = 0f
        var rawColorDiffMax = 0f

        for (y in 0 until height) {
            val ny = (y - cy) * invRy
            val nySq = ny * ny
            val row = y * width
            for (x in 0 until width) {
                val c = argbPixels[row + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val distSq = minDistSqToClusters(r, g, b, bgClusters)
                val dist = sqrt(distSq)
                if (dist > rawColorDiffMax) rawColorDiffMax = dist

                val nx = (x - cx) * invRx
                val prior = 0.35f + 0.65f * exp(-(nx * nx + nySq) / 0.70f).toFloat()
                val sal = dist * prior
                saliency[row + x] = sal
                if (sal > maxSal) maxSal = sal
            }
        }

        // Uniform / nearly flat image check.
        if (rawColorDiffMax < 18f || maxSal < 10f) return null

        val bins = IntArray(256)
        val invMax = 255f / maxSal
        for (i in 0 until total) {
            val b = (saliency[i] * invMax).toInt().coerceIn(0, 255)
            bins[b]++
        }
        val otsuBin = computeOtsuThreshold(bins, total)
        val threshold = max(maxSal * (otsuBin / 255f), 11f)

        val raw = ByteArray(total)
        for (i in 0 until total) {
            if (saliency[i] >= threshold) raw[i] = 1
        }

        val cleaned = SubjectMaskGeometry.morphCloseAndClean(SubjectMask(width, height, raw))
        val largest = SubjectMaskGeometry.keepLargestComponent(cleaned, minPixels = max(8, total / 400))
        val selected = largest.countSelected()
        val frac = selected.toDouble() / total.toDouble()
        if (frac < 0.005 || frac > 0.94) return null
        return largest
    }

    /**
     * Finds the highest-saliency seed point in normalized `[0, 1]` coordinates (used to prompt MediaPipe
     * when ML Kit is unavailable). Falls back cleanly to `(0.5f, 0.5f)` on flat images.
     */
    fun findSaliencyPeakNorm(
        argbPixels: IntArray,
        width: Int,
        height: Int
    ): NormPoint {
        val mask = detectMainSubject(argbPixels, width, height)
        if (mask != null) {
            val c = SubjectMaskGeometry.maskCentroid(mask)
            if (c != null) {
                return NormPoint(
                    x = (c.first / width.toFloat()).coerceIn(0f, 1f),
                    y = (c.second / height.toFloat()).coerceIn(0f, 1f)
                )
            }
        }
        return NormPoint(0.5f, 0.5f)
    }

    /**
     * Edge-aware color-distance lasso segmenter: samples foreground prototypes from the inner core of
     * the user's lasso and background prototypes from a padded outer ring, runs 2 iterations of
     * color-likelihood + 4-neighbor gradient-weighted smoothing, and falls back to the rasterized
     * lasso interior if color separation is too ambiguous.
     */
    fun segmentFromLasso(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        polygonMaskPts: List<Pair<Float, Float>>
    ): SubjectMask? {
        if (width < 4 || height < 4 || argbPixels.size != width * height || polygonMaskPts.size < 3) {
            return null
        }

        val lasso = SubjectMaskGeometry.rasterizePolygon(width, height, polygonMaskPts)
        val lassoArea = lasso.countSelected()
        if (lassoArea < 4) return null

        val bounds = SubjectMaskGeometry.polygonBoundsAndCentroid(polygonMaskPts, width, height)?.first
            ?: return lasso

        val bw = bounds.width
        val bh = bounds.height
        val padX = max(4, (bw * 0.22f).toInt())
        val padY = max(4, (bh * 0.22f).toInt())
        val roiL = (bounds.left - padX).coerceIn(0, width - 1)
        val roiT = (bounds.top - padY).coerceIn(0, height - 1)
        val roiR = (bounds.right + padX).coerceIn(roiL + 1, width)
        val roiB = (bounds.bottom + padY).coerceIn(roiT + 1, height)

        val fgSamples = ArrayList<Int>(256)
        val bgSamples = ArrayList<Int>(256)

        val roiW = roiR - roiL
        val roiH = roiB - roiT
        val sampleStride = max(1, sqrt((roiW * roiH) / 600.0).toInt())

        for (y in roiT until roiB step sampleStride) {
            val row = y * width
            for (x in roiL until roiR step sampleStride) {
                val idx = row + x
                if (lasso.pixels[idx].toInt() != 0) {
                    // Prefer core interior pixels (away from lasso border) as foreground seeds.
                    val nearEdge = x < bounds.left + bw / 8 || x > bounds.right - bw / 8 ||
                        y < bounds.top + bh / 8 || y > bounds.bottom - bh / 8
                    if (!nearEdge) {
                        fgSamples.add(argbPixels[idx])
                    }
                } else {
                    bgSamples.add(argbPixels[idx])
                }
            }
        }

        // If core sampling was too sparse (very thin lasso), sample all lasso pixels.
        if (fgSamples.size < 6) {
            for (y in bounds.top until bounds.bottom) {
                val row = y * width
                for (x in bounds.left until bounds.right) {
                    if (lasso.pixels[row + x].toInt() != 0) {
                        fgSamples.add(argbPixels[row + x])
                    }
                }
            }
        }
        if (bgSamples.size < 6 || fgSamples.size < 4) return lasso

        val fgClusters = buildColorClusters(fgSamples, k = 6)
        val bgClusters = buildColorClusters(bgSamples, k = 6)
        if (fgClusters.isEmpty() || bgClusters.isEmpty()) return lasso

        // Working ROI state (0 = bg, 1 = fg).
        val labels = ByteArray(roiW * roiH)
        val unary = FloatArray(roiW * roiH) // Positive favors foreground, negative favors background.
        val lumas = FloatArray(roiW * roiH)

        for (ry in 0 until roiH) {
            val sy = roiT + ry
            val srcRow = sy * width
            val dstRow = ry * roiW
            for (rx in 0 until roiW) {
                val sx = roiL + rx
                val sIdx = srcRow + sx
                val c = argbPixels[sIdx]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                lumas[dstRow + rx] = 0.2126f * r + 0.7152f * g + 0.0722f * b

                val dFg = sqrt(minDistSqToClusters(r, g, b, fgClusters))
                val dBg = sqrt(minDistSqToClusters(r, g, b, bgClusters))
                val inside = lasso.pixels[sIdx].toInt() != 0
                // Mild spatial bias keeping selection anchored inside the user's loop.
                val bias = if (inside) 6f else -10f
                val score = (dBg - dFg) + bias
                unary[dstRow + rx] = score
                labels[dstRow + rx] = if (inside && score > -18f) 1 else if (!inside && score > 16f) 1 else 0
            }
        }

        // 2 passes of edge-aware local smoothness (Potts energy weighted by inverse color gradient).
        val nextLabels = ByteArray(roiW * roiH)
        repeat(2) {
            for (ry in 0 until roiH) {
                val row = ry * roiW
                for (rx in 0 until roiW) {
                    val idx = row + rx
                    val lSelf = lumas[idx]
                    var smooth = 0f
                    if (rx > 0) {
                        val n = idx - 1
                        val w = edgeWeight(lSelf, lumas[n])
                        smooth += if (labels[n].toInt() != 0) w else -w
                    }
                    if (rx + 1 < roiW) {
                        val n = idx + 1
                        val w = edgeWeight(lSelf, lumas[n])
                        smooth += if (labels[n].toInt() != 0) w else -w
                    }
                    if (ry > 0) {
                        val n = idx - roiW
                        val w = edgeWeight(lSelf, lumas[n])
                        smooth += if (labels[n].toInt() != 0) w else -w
                    }
                    if (ry + 1 < roiH) {
                        val n = idx + roiW
                        val w = edgeWeight(lSelf, lumas[n])
                        smooth += if (labels[n].toInt() != 0) w else -w
                    }
                    nextLabels[idx] = if (unary[idx] + smooth * 7.5f > 0f) 1 else 0
                }
            }
            System.arraycopy(nextLabels, 0, labels, 0, labels.size)
        }

        // Write back into full mask coordinates, restricted to ROI.
        val full = ByteArray(width * height)
        for (ry in 0 until roiH) {
            val dstRow = (roiT + ry) * width
            val srcRow = ry * roiW
            for (rx in 0 until roiW) {
                full[dstRow + roiL + rx] = labels[srcRow + rx]
            }
        }

        val cleaned = SubjectMaskGeometry.morphCloseAndClean(SubjectMask(width, height, full))
        val largest = SubjectMaskGeometry.keepLargestComponent(cleaned, minPixels = max(4, lassoArea / 40))

        val overlap = countOverlap(largest, lasso)
        val count = largest.countSelected()
        // If result collapsed or missed the user's lasso, return the exact lasso interior.
        if (count < max(4, (lassoArea * 0.04).toInt()) || overlap < max(2, (lassoArea * 0.04).toInt())) {
            return lasso
        }
        return largest
    }

    private fun countOverlap(a: SubjectMask, b: SubjectMask): Int {
        var count = 0
        for (i in a.pixels.indices) {
            if (a.pixels[i].toInt() != 0 && b.pixels[i].toInt() != 0) count++
        }
        return count
    }

    private fun edgeWeight(l1: Float, l2: Float): Float {
        val diff = l1 - l2
        return exp(-(diff * diff) / 600f).toFloat()
    }

    private fun sampleBorderColors(argb: IntArray, w: Int, h: Int): List<Int> {
        val marginX = max(1, (w * 0.06f).toInt())
        val marginY = max(1, (h * 0.06f).toInt())
        val stride = max(1, sqrt((w * h) / 2500.0).toInt())
        val out = ArrayList<Int>(256)
        for (y in 0 until h step stride) {
            val isTopOrBottom = y < marginY || y >= h - marginY
            val row = y * w
            for (x in 0 until w step stride) {
                val isLeftOrRight = x < marginX || x >= w - marginX
                if (isTopOrBottom || isLeftOrRight) {
                    out.add(argb[row + x])
                }
            }
        }
        return out
    }

    /**
     * Lightweight deterministic k-means clustering in RGB space (`[r, g, b]`).
     */
    private fun buildColorClusters(samples: List<Int>, k: Int): Array<FloatArray> {
        if (samples.isEmpty()) return emptyArray()
        val numClusters = min(k, samples.size)
        val centers = Array(numClusters) { i ->
            val idx = ((i.toLong() * (samples.size - 1)) / max(1, numClusters - 1)).toInt()
            val c = samples[idx]
            floatArrayOf(
                ((c ushr 16) and 0xFF).toFloat(),
                ((c ushr 8) and 0xFF).toFloat(),
                (c and 0xFF).toFloat()
            )
        }
        val sumR = FloatArray(numClusters)
        val sumG = FloatArray(numClusters)
        val sumB = FloatArray(numClusters)
        val counts = IntArray(numClusters)

        repeat(4) {
            sumR.fill(0f)
            sumG.fill(0f)
            sumB.fill(0f)
            counts.fill(0)

            for (c in samples) {
                val r = ((c ushr 16) and 0xFF).toFloat()
                val g = ((c ushr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                var bestIdx = 0
                var bestDist = Float.POSITIVE_INFINITY
                for (ci in 0 until numClusters) {
                    val dr = r - centers[ci][0]
                    val dg = g - centers[ci][1]
                    val db = b - centers[ci][2]
                    val d = dr * dr + dg * dg + db * db
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = ci
                    }
                }
                sumR[bestIdx] += r
                sumG[bestIdx] += g
                sumB[bestIdx] += b
                counts[bestIdx]++
            }
            for (ci in 0 until numClusters) {
                val cnt = counts[ci]
                if (cnt > 0) {
                    centers[ci][0] = sumR[ci] / cnt
                    centers[ci][1] = sumG[ci] / cnt
                    centers[ci][2] = sumB[ci] / cnt
                }
            }
        }
        return centers
    }

    private fun minDistSqToClusters(r: Int, g: Int, b: Int, clusters: Array<FloatArray>): Float {
        var minD = Float.POSITIVE_INFINITY
        for (c in clusters) {
            val dr = r - c[0]
            val dg = g - c[1]
            val db = b - c[2]
            val d = dr * dr + dg * dg + db * db
            if (d < minD) minD = d
        }
        return minD
    }

    private fun computeOtsuThreshold(hist: IntArray, total: Int): Int {
        var sum = 0.0
        for (t in 0..255) {
            sum += t * hist[t]
        }
        var sumB = 0.0
        var wB = 0
        var varMax = -1.0
        var threshold = 128

        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t]
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF.toDouble() * (mB - mF) * (mB - mF)
            if (between > varMax) {
                varMax = between
                threshold = t
            }
        }
        return threshold
    }
}
