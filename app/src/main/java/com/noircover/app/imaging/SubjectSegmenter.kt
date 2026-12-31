package com.noircover.app.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter.InteractiveSegmenterOptions
import com.google.mediapipe.tasks.vision.interactivesegmenter.InteractiveSegmenter.RegionOfInterest
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter as MlKitSubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.noircover.app.core.LocalCvSegmenter
import com.noircover.app.core.NormPoint
import com.noircover.app.core.SubjectMask
import com.noircover.app.core.SubjectMaskGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SegmentationEngine(val label: String) {
    ML_KIT("ML Kit"),
    MEDIAPIPE("MediaPipe"),
    LOCAL_CV("Local CV"),
    MANUAL("Manual")
}

data class SubjectDetectionResult(
    val mask: SubjectMask,
    val engine: SegmentationEngine
)

/**
 * 3-tier hybrid on-device subject segmentation engine:
 * - Tier 1: Google ML Kit Subject Segmentation (Play Services, foreground + individual subjects).
 * - Tier 2: MediaPipe Interactive Segmenter (`magic_touch.tflite`, 100% offline bundled neural model).
 * - Tier 3: Pure-Kotlin CV (`LocalCvSegmenter`, border saliency + edge-aware lasso fallback).
 *
 * All native calls are serialized under a single [Mutex] on [Dispatchers.Default].
 */
class SubjectSegmenter(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    private var mlKitClient: MlKitSubjectSegmenter? = null
    private var mediaPipeClient: InteractiveSegmenter? = null
    private var mediaPipeInitFailed = false

    // Per-image cached ML Kit individual subject masks for instant Circle-to-Select switching.
    private var cachedKey: Any? = null
    private var cachedSubjects: List<SubjectMask> = emptyList()

    private fun getOrCreateMlKit(): MlKitSubjectSegmenter {
        mlKitClient?.let { return it }
        val subjectOptions = SubjectSegmenterOptions.SubjectResultOptions.Builder()
            .enableConfidenceMask()
            .build()
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .enableMultipleSubjects(subjectOptions)
            .build()
        return SubjectSegmentation.getClient(options).also { mlKitClient = it }
    }

    private fun getOrCreateMediaPipe(): InteractiveSegmenter? {
        if (mediaPipeInitFailed) return null
        mediaPipeClient?.let { return it }
        return try {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath(MAGIC_TOUCH_ASSET)
                .setDelegate(Delegate.CPU)
                .build()
            val options = InteractiveSegmenterOptions.builder()
                .setBaseOptions(baseOptions)
                .setOutputConfidenceMasks(true)
                .setOutputCategoryMask(false)
                .build()
            InteractiveSegmenter.createFromOptions(appContext, options).also {
                mediaPipeClient = it
            }
        } catch (_: Throwable) {
            mediaPipeInitFailed = true
            null
        }
    }

    suspend fun detectMainSubject(
        sourceBitmap: Bitmap,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = withContext(Dispatchers.Default) {
        mutex.withLock {
            val (workBmp, _) = prepareWorkingBitmap(sourceBitmap)
            val mw = workBmp.width
            val mh = workBmp.height
            val pixels = IntArray(mw * mh)
            workBmp.getPixels(pixels, 0, mw, 0, 0, mw, mh)

            // Tier 1: ML Kit Subject Segmentation (Android <= 15; GMS 16.0.0-beta1 crashes natively in drishti_gl_runn on API 36+).
            if (isMlKitSupportedOnDevice()) {
                val mlMask = runMlKitAuto(workBmp, cacheKey)
                if (mlMask != null && isValidMaskFraction(mlMask, minFrac = 0.004, maxFrac = 0.96)) {
                    return@withContext SubjectDetectionResult(
                        mask = mlMask,
                        engine = SegmentationEngine.ML_KIT
                    )
                }
            }

            // Tier 2: Bundled offline MediaPipe MagicTouch (CPU delegate), seeded by Local CV saliency interior points.
            val cvMask = LocalCvSegmenter.detectMainSubject(pixels, mw, mh)
            val seedPoints = if (cvMask != null && !cvMask.isEmpty()) {
                SubjectMaskGeometry.sampleInteriorPoints(cvMask, maxPoints = 12)
            } else {
                listOf(LocalCvSegmenter.findSaliencyPeakNorm(pixels, mw, mh))
            }
            val mpMask = runMediaPipePoints(workBmp, seedPoints)
                ?: if (seedPoints.size > 1) runMediaPipePoints(workBmp, listOf(seedPoints.first())) else null
            if (mpMask != null && isValidMaskFraction(mpMask, minFrac = 0.004, maxFrac = 0.95)) {
                return@withContext SubjectDetectionResult(
                    mask = mpMask,
                    engine = SegmentationEngine.MEDIAPIPE
                )
            }

            // Tier 3: Pure-Kotlin border saliency + Otsu CV fallback.
            if (cvMask != null && !cvMask.isEmpty()) {
                return@withContext SubjectDetectionResult(
                    mask = cvMask,
                    engine = SegmentationEngine.LOCAL_CV
                )
            }

            null
        }
    }

    suspend fun segmentFromCircle(
        sourceBitmap: Bitmap,
        polygonBaseNorm: List<NormPoint>,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = withContext(Dispatchers.Default) {
        if (polygonBaseNorm.size < 3) return@withContext null
        mutex.withLock {
            val (workBmp, _) = prepareWorkingBitmap(sourceBitmap)
            val mw = workBmp.width
            val mh = workBmp.height
            val pixels = IntArray(mw * mh)
            workBmp.getPixels(pixels, 0, mw, 0, 0, mw, mh)

            val polyMaskPts = polygonBaseNorm.map {
                (it.x * mw).coerceIn(0f, (mw - 1).toFloat()) to
                    (it.y * mh).coerceIn(0f, (mh - 1).toFloat())
            }
            val lassoMask = SubjectMaskGeometry.rasterizePolygon(mw, mh, polyMaskPts)
            val lassoArea = lassoMask.countSelected()
            if (lassoArea < 4) return@withContext null

            val (bounds, _) = SubjectMaskGeometry.polygonBoundsAndCentroid(polyMaskPts, mw, mh)
                ?: return@withContext SubjectDetectionResult(lassoMask, SegmentationEngine.LOCAL_CV)
            val paddedBoundsMask = buildPaddedBoxMask(mw, mh, bounds, padFactor = 0.25f)

            val candidates = ArrayList<ScoredCandidate>(3)

            // Candidate A — Tier 2: MediaPipe MagicTouch using interior scribble / center seed.
            val interiorPts = SubjectMaskGeometry.sampleInteriorPoints(lassoMask, maxPoints = 16)
            val mpRaw = if (interiorPts.isNotEmpty()) {
                runMediaPipePoints(workBmp, interiorPts)
                    ?: runMediaPipePoints(workBmp, listOf(interiorPts.first()))
            } else {
                null
            }
            if (mpRaw != null) {
                val constrained = restrictToBox(mpRaw, bounds, padFactor = 0.28f)
                val cleaned = SubjectMaskGeometry.morphCloseAndClean(constrained)
                val score = scoreCandidate(cleaned, lassoMask, paddedBoundsMask, engineBonus = 0.08)
                if (score > 0.0) {
                    candidates.add(ScoredCandidate(cleaned, SegmentationEngine.MEDIAPIPE, score))
                }
            }

            // Candidate B — Tier 1: ML Kit cached multi-subject match OR padded ROI re-segmentation (API <= 35 only).
            if (isMlKitSupportedOnDevice()) {
                val mlCandidate = findCachedMlKitMatch(lassoMask, cacheKey, mw, mh)
                    ?: runMlKitRoi(workBmp, bounds)
                if (mlCandidate != null) {
                    val cleaned = SubjectMaskGeometry.morphCloseAndClean(mlCandidate)
                    val score = scoreCandidate(cleaned, lassoMask, paddedBoundsMask, engineBonus = 0.10)
                    if (score > 0.0) {
                        candidates.add(ScoredCandidate(cleaned, SegmentationEngine.ML_KIT, score))
                    }
                }
            }

            // Candidate C — Tier 3: Pure-Kotlin edge-aware color-distance lasso segmenter.
            val cvMask = LocalCvSegmenter.segmentFromLasso(pixels, mw, mh, polyMaskPts)
            if (cvMask != null && !cvMask.isEmpty()) {
                val score = scoreCandidate(cvMask, lassoMask, paddedBoundsMask, engineBonus = 0.0)
                if (score > 0.0) {
                    candidates.add(ScoredCandidate(cvMask, SegmentationEngine.LOCAL_CV, score))
                }
            }

            val best = candidates.maxByOrNull { it.score }
            if (best != null) {
                SubjectDetectionResult(best.mask, best.engine)
            } else {
                SubjectDetectionResult(lassoMask, SegmentationEngine.LOCAL_CV)
            }
        }
    }

    private fun isMlKitSupportedOnDevice(): Boolean = Build.VERSION.SDK_INT <= 35

    private fun padBitmapTo16Aligned(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val alignedW = ((w + 15) / 16) * 16
        val alignedH = ((h + 15) / 16) * 16
        if (w == alignedW && h == alignedH && source.config == Bitmap.Config.ARGB_8888) {
            return source
        }
        val out = Bitmap.createBitmap(alignedW, alignedH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(source, 0f, 0f, null)
        return out
    }

    private suspend fun runMlKitAuto(workBmp: Bitmap, cacheKey: Any?): SubjectMask? {
        val mw = workBmp.width
        val mh = workBmp.height
        val alignedBmp = padBitmapTo16Aligned(workBmp)
        val aw = alignedBmp.width
        val ah = alignedBmp.height
        val result = withTimeoutOrNull(ML_KIT_TIMEOUT_MS) {
            runCatching {
                val input = InputImage.fromBitmap(alignedBmp, 0)
                getOrCreateMlKit().process(input).await()
            }.getOrNull()
        } ?: return null

        val extractedSubjects = ArrayList<SubjectMask>(result.subjects.size)
        for (subject in result.subjects) {
            val maskBuf = subject.confidenceMask ?: continue
            val m = floatBufferSubregionToMask(
                buffer = maskBuf,
                subW = subject.width,
                subH = subject.height,
                startX = subject.startX,
                startY = subject.startY,
                fullW = mw,
                fullH = mh,
                threshold = 0.5f
            )
            if (m != null && !m.isEmpty()) {
                extractedSubjects.add(m)
            }
        }

        if (cacheKey != null) {
            cachedKey = cacheKey
            cachedSubjects = extractedSubjects
        }

        // Prefer combined foreground mask if present and well-formed (crop back to mw x mh).
        val fgBuf = result.foregroundConfidenceMask
        if (fgBuf != null) {
            val fgMask = floatBufferSubregionToMask(
                buffer = fgBuf,
                subW = aw,
                subH = ah,
                startX = 0,
                startY = 0,
                fullW = mw,
                fullH = mh,
                threshold = 0.5f
            )
            if (fgMask != null && !fgMask.isEmpty()) {
                return SubjectMaskGeometry.morphCloseAndClean(fgMask)
            }
        }

        // Otherwise merge prominent individual subjects (>= 30% of largest area).
        if (extractedSubjects.isEmpty()) return null
        val maxArea = extractedSubjects.maxOf { it.countSelected() }
        val combined = ByteArray(mw * mh)
        for (s in extractedSubjects) {
            if (s.countSelected() >= maxArea * 0.30) {
                for (i in combined.indices) {
                    if (s.pixels[i].toInt() != 0) combined[i] = 1
                }
            }
        }
        return SubjectMaskGeometry.morphCloseAndClean(SubjectMask(mw, mh, combined))
    }

    private fun findCachedMlKitMatch(
        lassoMask: SubjectMask,
        cacheKey: Any?,
        targetW: Int,
        targetH: Int
    ): SubjectMask? {
        if (cacheKey == null || cacheKey != cachedKey || cachedSubjects.isEmpty()) return null
        var best: SubjectMask? = null
        var bestIoU = 0.0
        for (subj in cachedSubjects) {
            val resized = if (subj.width == targetW && subj.height == targetH) {
                subj
            } else {
                SubjectMaskGeometry.resizeNearest(subj, targetW, targetH)
            }
            val iou = SubjectMaskGeometry.computeIoU(resized, lassoMask)
            if (iou > bestIoU) {
                bestIoU = iou
                best = resized
            }
        }
        return if (bestIoU >= 0.30) best else null
    }

    private suspend fun runMlKitRoi(
        workBmp: Bitmap,
        bounds: com.noircover.app.core.IntBounds
    ): SubjectMask? {
        val mw = workBmp.width
        val mh = workBmp.height
        val padX = max(8, (bounds.width * 0.25f).toInt())
        val padY = max(8, (bounds.height * 0.25f).toInt())
        val roiL = (bounds.left - padX).coerceIn(0, mw - 1)
        val roiT = (bounds.top - padY).coerceIn(0, mh - 1)
        val roiR = (bounds.right + padX).coerceIn(roiL + 1, mw)
        val roiB = (bounds.bottom + padY).coerceIn(roiT + 1, mh)
        val roiW = roiR - roiL
        val roiH = roiB - roiT
        if (roiW < 16 || roiH < 16) return null

        val roiBmp = Bitmap.createBitmap(workBmp, roiL, roiT, roiW, roiH)
        val alignedRoiBmp = padBitmapTo16Aligned(roiBmp)
        val result = withTimeoutOrNull(ML_KIT_TIMEOUT_MS) {
            runCatching {
                getOrCreateMlKit().process(InputImage.fromBitmap(alignedRoiBmp, 0)).await()
            }.getOrNull()
        } ?: return null
        val fgBuf = result.foregroundConfidenceMask ?: return null
        return floatBufferSubregionToMask(
            buffer = fgBuf,
            subW = alignedRoiBmp.width,
            subH = alignedRoiBmp.height,
            startX = roiL,
            startY = roiT,
            fullW = mw,
            fullH = mh,
            threshold = 0.5f
        )
    }

    private fun runMediaPipePoints(
        workBmp: Bitmap,
        points: List<NormPoint>
    ): SubjectMask? {
        if (points.isEmpty()) return null
        val seg = getOrCreateMediaPipe() ?: return null
        return try {
            val mpImage = BitmapImageBuilder(workBmp).build()
            val roi = if (points.size == 1) {
                RegionOfInterest.create(
                    NormalizedKeypoint.create(
                        points[0].x.coerceIn(0f, 1f),
                        points[0].y.coerceIn(0f, 1f)
                    )
                )
            } else {
                RegionOfInterest.create(
                    points.map {
                        NormalizedKeypoint.create(
                            it.x.coerceIn(0f, 1f),
                            it.y.coerceIn(0f, 1f)
                        )
                    }
                )
            }
            val result = seg.segment(mpImage, roi)
            val confOpt = result.confidenceMasks()
            if (!confOpt.isPresent) return null
            val masks = confOpt.get()
            if (masks.isEmpty()) return null

            // MagicTouch float32 outputs [background, foreground] confidence masks.
            val fgImage = if (masks.size >= 2) masks[1] else masks[0]
            val floatBuf = ByteBufferExtractor.extract(fgImage).asFloatBuffer()
            floatBuf.rewind()
            val outW = fgImage.width
            val outH = fgImage.height
            val rawMask = floatBufferToMask(floatBuf, outW, outH, threshold = 0.5f) ?: return null
            val resized = if (outW != workBmp.width || outH != workBmp.height) {
                SubjectMaskGeometry.resizeNearest(rawMask, workBmp.width, workBmp.height)
            } else {
                rawMask
            }
            SubjectMaskGeometry.morphCloseAndClean(resized)
        } catch (_: Throwable) {
            null
        }
    }

    private fun floatBufferToMask(
        buffer: FloatBuffer,
        w: Int,
        h: Int,
        threshold: Float
    ): SubjectMask? {
        val total = w * h
        if (buffer.capacity() < total) return null
        buffer.rewind()
        val out = ByteArray(total)
        for (i in 0 until total) {
            out[i] = if (buffer.get(i) >= threshold) 1 else 0
        }
        return SubjectMask(w, h, out)
    }

    private fun floatBufferSubregionToMask(
        buffer: FloatBuffer,
        subW: Int,
        subH: Int,
        startX: Int,
        startY: Int,
        fullW: Int,
        fullH: Int,
        threshold: Float
    ): SubjectMask? {
        val subTotal = subW * subH
        if (subW <= 0 || subH <= 0 || buffer.capacity() < subTotal) return null
        buffer.rewind()
        val out = ByteArray(fullW * fullH)
        for (sy in 0 until subH) {
            val fy = startY + sy
            if (fy !in 0 until fullH) continue
            val dstRow = fy * fullW
            val srcRow = sy * subW
            for (sx in 0 until subW) {
                val fx = startX + sx
                if (fx !in 0 until fullW) continue
                if (buffer.get(srcRow + sx) >= threshold) {
                    out[dstRow + fx] = 1
                }
            }
        }
        return SubjectMask(fullW, fullH, out)
    }

    private fun buildPaddedBoxMask(
        w: Int,
        h: Int,
        bounds: com.noircover.app.core.IntBounds,
        padFactor: Float
    ): SubjectMask {
        val px = max(4, (bounds.width * padFactor).toInt())
        val py = max(4, (bounds.height * padFactor).toInt())
        val l = (bounds.left - px).coerceIn(0, w - 1)
        val t = (bounds.top - py).coerceIn(0, h - 1)
        val r = (bounds.right + px).coerceIn(l + 1, w)
        val b = (bounds.bottom + py).coerceIn(t + 1, h)
        val out = ByteArray(w * h)
        for (y in t until b) {
            val row = y * w
            for (x in l until r) {
                out[row + x] = 1
            }
        }
        return SubjectMask(w, h, out)
    }

    private fun restrictToBox(
        mask: SubjectMask,
        bounds: com.noircover.app.core.IntBounds,
        padFactor: Float
    ): SubjectMask {
        val w = mask.width
        val h = mask.height
        val px = max(6, (bounds.width * padFactor).toInt())
        val py = max(6, (bounds.height * padFactor).toInt())
        val l = (bounds.left - px).coerceIn(0, w - 1)
        val t = (bounds.top - py).coerceIn(0, h - 1)
        val r = (bounds.right + px).coerceIn(l + 1, w)
        val b = (bounds.bottom + py).coerceIn(t + 1, h)
        val out = ByteArray(w * h)
        for (y in t until b) {
            val row = y * w
            for (x in l until r) {
                out[row + x] = mask.pixels[row + x]
            }
        }
        return SubjectMask(w, h, out)
    }

    private fun scoreCandidate(
        candidate: SubjectMask,
        lassoMask: SubjectMask,
        paddedBoxMask: SubjectMask,
        engineBonus: Double
    ): Double {
        val candArea = candidate.countSelected()
        val lassoArea = lassoMask.countSelected()
        if (candArea == 0 || lassoArea == 0) return -1.0
        val areaRatio = candArea.toDouble() / lassoArea.toDouble()
        if (areaRatio < 0.05 || areaRatio > 1.85) return -1.0
        val iou = SubjectMaskGeometry.computeIoU(candidate, lassoMask)
        val containment = SubjectMaskGeometry.computeContainment(candidate, paddedBoxMask)
        if (iou < 0.10 || containment < 0.50) return -1.0
        return iou * 0.65 + containment * 0.35 + engineBonus
    }

    private fun isValidMaskFraction(mask: SubjectMask, minFrac: Double, maxFrac: Double): Boolean {
        val frac = mask.countSelected().toDouble() / (mask.width.toDouble() * mask.height.toDouble())
        return frac in minFrac..maxFrac
    }

    private fun prepareWorkingBitmap(source: Bitmap): Pair<Bitmap, Boolean> {
        val (tw, th) = SubjectMaskGeometry.maskDimensionsFor(
            source.width,
            source.height,
            SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
        )
        if (source.width == tw && source.height == th && source.config == Bitmap.Config.ARGB_8888) {
            return source to false
        }
        val scaled = Bitmap.createScaledBitmap(source, tw, th, true)
        val argb = if (scaled.config == Bitmap.Config.ARGB_8888) {
            scaled
        } else {
            val copy = scaled.copy(Bitmap.Config.ARGB_8888, false)
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            copy
        }
        return argb to (argb !== source)
    }

    override fun close() {
        runCatching { mlKitClient?.close() }
        mlKitClient = null
        runCatching { mediaPipeClient?.close() }
        mediaPipeClient = null
        cachedKey = null
        cachedSubjects = emptyList()
    }

    private data class ScoredCandidate(
        val mask: SubjectMask,
        val engine: SegmentationEngine,
        val score: Double
    )

    companion object {
        private const val MAGIC_TOUCH_ASSET = "magic_touch.tflite"
        private const val ML_KIT_TIMEOUT_MS = 6000L
    }
}
