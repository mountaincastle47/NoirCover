package com.noircover.app.imaging

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.noircover.app.core.InteractivePromptSession
import com.noircover.app.core.LocalCvSegmenter
import com.noircover.app.core.NormPoint
import com.noircover.app.core.OnnxSegmentationCodec
import com.noircover.app.core.SamImageTransform
import com.noircover.app.core.SamPrompt
import com.noircover.app.core.SubjectMask
import com.noircover.app.core.SubjectMaskGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

enum class SegmentationEngine(val label: String) {
    RMBG("RMBG-1.4"),
    SLIM_SAM("SlimSAM"),
    LOCAL_CV("Local CV"),
    MANUAL("Manual")
}

data class SubjectDetectionResult(
    val mask: SubjectMask,
    val engine: SegmentationEngine
)

/**
 * Fully offline, cross-API-level ONNX Runtime subject segmentation engine:
 * - Auto Detect: `rmbg_1_4_quantized.onnx` (BRIA RMBG-1.4 / IS-Net, 1024px studio foreground matting).
 * - Tap & Circle-to-Select: `slimsam_encoder_quantized.onnx` + `slimsam_decoder_quantized.onnx`
 *   (SlimSAM-77 uniform, cached per-image embeddings for instant re-prompting).
 * - Emergency fallback: pure-Kotlin `LocalCvSegmenter` (only if ONNX fails to run).
 *
 * All native ONNX Runtime calls are serialized under a single [Mutex] on [Dispatchers.Default].
 */
class SubjectSegmenter(context: Context) : Closeable {

    private val appContext = context.applicationContext
    private val mutex = Mutex()

    private var ortEnv: OrtEnvironment? = null
    private var rmbgSession: OrtSession? = null
    private var samEncoderSession: OrtSession? = null
    private var samDecoderSession: OrtSession? = null

    private var rmbgInitFailed = false
    private var samInitFailed = false

    // Per-image cached SlimSAM vision encoder output for instant (<100ms) tap/circle switching.
    private var cachedSam: CachedSamEmbedding? = null

    private data class CachedSamEmbedding(
        val cacheKey: Any,
        val transform: SamImageTransform,
        val imageEmbeddings: FloatArray,
        val embShape: LongArray,
        val posEmbeddings: FloatArray,
        val posShape: LongArray
    )

    private fun getOrtEnv(): OrtEnvironment {
        ortEnv?.let { return it }
        return OrtEnvironment.getEnvironment().also { ortEnv = it }
    }

    private fun ensureModelFile(assetName: String): File {
        val modelDir = File(appContext.noBackupFilesDir, MODEL_CACHE_DIR)
        if (!modelDir.exists()) modelDir.mkdirs()
        val outFile = File(modelDir, assetName)
        val expectedSize = appContext.assets.openFd(assetName).use { it.length }
        if (outFile.isFile && expectedSize > 0L && outFile.length() == expectedSize) {
            return outFile
        }
        val tmpFile = File(modelDir, "$assetName.tmp")
        appContext.assets.open(assetName).use { input ->
            tmpFile.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        if (outFile.exists()) outFile.delete()
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            tmpFile.delete()
        }
        Log.i(TAG, "Extracted $assetName (${outFile.length()} bytes)")
        return outFile
    }

    private fun createSessionOptions(): OrtSession.SessionOptions {
        return OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
            setIntraOpNumThreads(threads)
        }
    }

    private fun getOrCreateRmbgSession(): OrtSession? {
        if (rmbgInitFailed) return null
        rmbgSession?.let { return it }
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val file = ensureModelFile(RMBG_ASSET)
            val env = getOrtEnv()
            createSessionOptions().use { opts ->
                env.createSession(file.absolutePath, opts).also {
                    rmbgSession = it
                    Log.i(TAG, "Loaded $RMBG_ASSET in ${SystemClock.elapsedRealtime() - t0}ms")
                }
            }
        } catch (t: Throwable) {
            rmbgInitFailed = true
            Log.e(TAG, "Failed to initialize RMBG-1.4 session", t)
            null
        }
    }

    private fun getOrCreateSamSessions(): Pair<OrtSession, OrtSession>? {
        if (samInitFailed) return null
        val enc = samEncoderSession
        val dec = samDecoderSession
        if (enc != null && dec != null) return enc to dec
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val encFile = ensureModelFile(SAM_ENCODER_ASSET)
            val decFile = ensureModelFile(SAM_DECODER_ASSET)
            val env = getOrtEnv()
            createSessionOptions().use { opts ->
                val loadedEnc = enc ?: env.createSession(encFile.absolutePath, opts).also {
                    samEncoderSession = it
                }
                val loadedDec = dec ?: env.createSession(decFile.absolutePath, opts).also {
                    samDecoderSession = it
                }
                Log.i(TAG, "Loaded SlimSAM sessions in ${SystemClock.elapsedRealtime() - t0}ms")
                loadedEnc to loadedDec
            }
        } catch (t: Throwable) {
            samInitFailed = true
            Log.e(TAG, "Failed to initialize SlimSAM sessions", t)
            null
        }
    }

    suspend fun detectMainSubject(
        sourceBitmap: Bitmap,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = withContext(Dispatchers.Default) {
        mutex.withLock {
            val (mw, mh) = SubjectMaskGeometry.maskDimensionsFor(
                sourceBitmap.width,
                sourceBitmap.height,
                SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
            )

            // Primary: RMBG-1.4 quantized ONNX (1024x1024 studio salient object detector).
            val rmbgMask = runRmbg(sourceBitmap, mw, mh)
            if (rmbgMask != null && isValidMaskFraction(rmbgMask, minFrac = 0.0025, maxFrac = 0.97)) {
                return@withContext SubjectDetectionResult(
                    mask = rmbgMask,
                    engine = SegmentationEngine.RMBG
                )
            }

            // Emergency fallback only if ONNX failed or returned an empty mask.
            Log.w(TAG, "Falling back to LocalCvSegmenter for auto-detect (cacheKey=$cacheKey)")
            val (workBmp, recycledTemp) = prepareWorkingBitmap(sourceBitmap, mw, mh)
            val pixels = IntArray(mw * mh)
            workBmp.getPixels(pixels, 0, mw, 0, 0, mw, mh)
            if (recycledTemp && !workBmp.isRecycled) workBmp.recycle()

            val cvMask = LocalCvSegmenter.detectMainSubject(pixels, mw, mh)
            if (cvMask != null && !cvMask.isEmpty()) {
                return@withContext SubjectDetectionResult(
                    mask = cvMask,
                    engine = SegmentationEngine.LOCAL_CV
                )
            }
            null
        }
    }

    suspend fun segmentFromSession(
        sourceBitmap: Bitmap,
        session: InteractivePromptSession,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = withContext(Dispatchers.Default) {
        if (session.isEmpty) return@withContext null
        mutex.withLock {
            val (mw, mh) = SubjectMaskGeometry.maskDimensionsFor(
                sourceBitmap.width,
                sourceBitmap.height,
                SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
            )
            val embedding = ensureSamEmbedding(sourceBitmap, cacheKey)
            if (embedding != null) {
                val prompt = OnnxSegmentationCodec.buildSessionPrompt(session, embedding.transform)
                if (prompt != null) {
                    val samMask = runSamDecoder(embedding, prompt, mw, mh)
                    if (samMask != null && !samMask.isEmpty()) {
                        return@withContext SubjectDetectionResult(
                            mask = samMask,
                            engine = SegmentationEngine.SLIM_SAM
                        )
                    }
                }
            }
            if (session.initialCircleMask != null && session.userPins.isEmpty() && !session.initialCircleMask.isEmpty()) {
                return@withContext SubjectDetectionResult(
                    mask = session.initialCircleMask,
                    engine = SegmentationEngine.LOCAL_CV
                )
            }
            null
        }
    }

    suspend fun segmentFromTap(
        sourceBitmap: Bitmap,
        tapBaseNorm: NormPoint,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = segmentFromSession(
        sourceBitmap = sourceBitmap,
        session = InteractivePromptSession().withAddedPin(tapBaseNorm, true),
        cacheKey = cacheKey
    )

    suspend fun segmentFromCircle(
        sourceBitmap: Bitmap,
        polygonBaseNorm: List<NormPoint>,
        cacheKey: Any? = null
    ): SubjectDetectionResult? = withContext(Dispatchers.Default) {
        if (polygonBaseNorm.size < 3) return@withContext null
        mutex.withLock {
            val (mw, mh) = SubjectMaskGeometry.maskDimensionsFor(
                sourceBitmap.width,
                sourceBitmap.height,
                SubjectMaskGeometry.DEFAULT_MASK_MAX_EDGE
            )

            // Primary: SlimSAM-77 with Box + Interior Positive + Exterior Negative Ring prompt.
            val embedding = ensureSamEmbedding(sourceBitmap, cacheKey)
            if (embedding != null) {
                val session = InteractivePromptSession.fromCircle(polygonBaseNorm, mw, mh)
                val prompt = OnnxSegmentationCodec.buildSessionPrompt(session, embedding.transform)
                if (prompt != null) {
                    val samMask = runSamDecoder(embedding, prompt, mw, mh)
                    if (samMask != null && !samMask.isEmpty()) {
                        return@withContext SubjectDetectionResult(
                            mask = samMask,
                            engine = SegmentationEngine.SLIM_SAM
                        )
                    }
                }
            }

            // Emergency fallback: pure-Kotlin edge-aware color-distance lasso segmenter.
            Log.w(TAG, "Falling back to LocalCvSegmenter for circle-select (cacheKey=$cacheKey)")
            val (workBmp, recycledTemp) = prepareWorkingBitmap(sourceBitmap, mw, mh)
            val pixels = IntArray(mw * mh)
            workBmp.getPixels(pixels, 0, mw, 0, 0, mw, mh)
            if (recycledTemp && !workBmp.isRecycled) workBmp.recycle()

            val polyMaskPts = polygonBaseNorm.map {
                (it.x * mw).coerceIn(0f, (mw - 1).toFloat()) to
                    (it.y * mh).coerceIn(0f, (mh - 1).toFloat())
            }
            val cvMask = LocalCvSegmenter.segmentFromLasso(pixels, mw, mh, polyMaskPts)
            if (cvMask != null && !cvMask.isEmpty()) {
                return@withContext SubjectDetectionResult(cvMask, SegmentationEngine.LOCAL_CV)
            }
            val lassoMask = SubjectMaskGeometry.rasterizePolygon(mw, mh, polyMaskPts)
            if (!lassoMask.isEmpty()) {
                SubjectDetectionResult(lassoMask, SegmentationEngine.LOCAL_CV)
            } else {
                null
            }
        }
    }

    private fun runRmbg(sourceBitmap: Bitmap, targetW: Int, targetH: Int): SubjectMask? {
        val session = getOrCreateRmbgSession() ?: return null
        val env = getOrtEnv()
        return try {
            val tStart = SystemClock.elapsedRealtime()
            val argb = extractArgbPixels(sourceBitmap)
            val nchw = OnnxSegmentationCodec.packRmbgInput(
                argbPixels = argb,
                width = sourceBitmap.width,
                height = sourceBitmap.height,
                targetSize = OnnxSegmentationCodec.RMBG_INPUT_SIZE
            )
            val tPre = SystemClock.elapsedRealtime()

            val shape = longArrayOf(
                1L, 3L,
                OnnxSegmentationCodec.RMBG_INPUT_SIZE.toLong(),
                OnnxSegmentationCodec.RMBG_INPUT_SIZE.toLong()
            )
            val rawOut = OnnxTensor.createTensor(env, FloatBuffer.wrap(nchw), shape).use { inputTensor ->
                session.run(mapOf(RMBG_INPUT_NAME to inputTensor)).use { result ->
                    val outTensor = result.get(0) as OnnxTensor
                    val buf = outTensor.floatBuffer
                    val arr = FloatArray(buf.remaining())
                    buf.get(arr)
                    val outInfo = outTensor.info.shape
                    val outH = if (outInfo.size >= 4) outInfo[2].toInt() else OnnxSegmentationCodec.RMBG_INPUT_SIZE
                    val outW = if (outInfo.size >= 4) outInfo[3].toInt() else OnnxSegmentationCodec.RMBG_INPUT_SIZE
                    Triple(arr, outW, outH)
                }
            }
            val tInf = SystemClock.elapsedRealtime()

            val mask = OnnxSegmentationCodec.decodeRmbgOutput(
                rawMap = rawOut.first,
                mapW = rawOut.second,
                mapH = rawOut.third,
                targetW = targetW,
                targetH = targetH
            )
            val tEnd = SystemClock.elapsedRealtime()
            val cov = if (mask != null) {
                "%.1f%%".format(mask.countSelected() * 100.0 / (targetW * targetH))
            } else {
                "null"
            }
            Log.i(
                TAG,
                "RMBG-1.4 done: pre=${tPre - tStart}ms inf=${tInf - tPre}ms post=${tEnd - tInf}ms " +
                    "total=${tEnd - tStart}ms coverage=$cov (${sourceBitmap.width}x${sourceBitmap.height} -> ${targetW}x$targetH)"
            )
            mask
        } catch (t: Throwable) {
            Log.e(TAG, "RMBG-1.4 inference failed", t)
            null
        }
    }

    private fun ensureSamEmbedding(sourceBitmap: Bitmap, cacheKey: Any?): CachedSamEmbedding? {
        val effectiveKey = cacheKey ?: System.identityHashCode(sourceBitmap)
        val existing = cachedSam
        if (existing != null && existing.cacheKey == effectiveKey &&
            existing.transform.origW == sourceBitmap.width &&
            existing.transform.origH == sourceBitmap.height
        ) {
            return existing
        }

        val (encSession, _) = getOrCreateSamSessions() ?: return null
        val env = getOrtEnv()
        return try {
            val tStart = SystemClock.elapsedRealtime()
            val transform = OnnxSegmentationCodec.computeSamTransform(
                origW = sourceBitmap.width,
                origH = sourceBitmap.height,
                padSize = OnnxSegmentationCodec.SAM_PAD_SIZE
            )
            val argb = extractArgbPixels(sourceBitmap)
            val nchw = OnnxSegmentationCodec.packSamInput(
                argbPixels = argb,
                origW = sourceBitmap.width,
                origH = sourceBitmap.height,
                transform = transform
            )
            val tPre = SystemClock.elapsedRealtime()
            val shape = longArrayOf(1L, 3L, transform.padSize.toLong(), transform.padSize.toLong())

            val computed = OnnxTensor.createTensor(env, FloatBuffer.wrap(nchw), shape).use { inputTensor ->
                encSession.run(mapOf(SAM_ENC_INPUT_NAME to inputTensor)).use { result ->
                    val embTensor = result.get(SAM_EMB_NAME).orElse(result.get(0)) as OnnxTensor
                    val posTensor = result.get(SAM_POS_EMB_NAME).orElse(result.get(1)) as OnnxTensor

                    val embBuf = embTensor.floatBuffer
                    val embArr = FloatArray(embBuf.remaining())
                    embBuf.get(embArr)

                    val posBuf = posTensor.floatBuffer
                    val posArr = FloatArray(posBuf.remaining())
                    posBuf.get(posArr)

                    CachedSamEmbedding(
                        cacheKey = effectiveKey,
                        transform = transform,
                        imageEmbeddings = embArr,
                        embShape = embTensor.info.shape.clone(),
                        posEmbeddings = posArr,
                        posShape = posTensor.info.shape.clone()
                    )
                }
            }
            val tEnd = SystemClock.elapsedRealtime()
            cachedSam = computed
            Log.i(
                TAG,
                "SlimSAM encoder cached: pre=${tPre - tStart}ms inf=${tEnd - tPre}ms " +
                    "total=${tEnd - tStart}ms scaled=${transform.scaledW}x${transform.scaledH}"
            )
            computed
        } catch (t: Throwable) {
            Log.e(TAG, "SlimSAM encoder failed", t)
            null
        }
    }

    private fun runSamDecoder(
        embedding: CachedSamEmbedding,
        prompt: SamPrompt,
        targetW: Int,
        targetH: Int
    ): SubjectMask? {
        val (_, decSession) = getOrCreateSamSessions() ?: return null
        val env = getOrtEnv()
        return try {
            val tStart = SystemClock.elapsedRealtime()
            val n = prompt.numPoints.toLong()
            val ptsShape = longArrayOf(1L, 1L, n, 2L)
            val lblShape = longArrayOf(1L, 1L, n)

            val raw = OnnxTensor.createTensor(env, FloatBuffer.wrap(prompt.points), ptsShape).use { ptsT ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(prompt.labels), lblShape).use { lblT ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(embedding.imageEmbeddings), embedding.embShape).use { embT ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(embedding.posEmbeddings), embedding.posShape).use { posT ->
                            val feed = mapOf(
                                SAM_DEC_POINTS_NAME to ptsT,
                                SAM_DEC_LABELS_NAME to lblT,
                                SAM_EMB_NAME to embT,
                                SAM_POS_EMB_NAME to posT
                            )
                            decSession.run(feed).use { result ->
                                val iouT = result.get(SAM_IOU_NAME).orElse(result.get(0)) as OnnxTensor
                                val maskT = result.get(SAM_MASKS_NAME).orElse(result.get(1)) as OnnxTensor

                                val iouBuf = iouT.floatBuffer
                                val iouArr = FloatArray(iouBuf.remaining())
                                iouBuf.get(iouArr)

                                val maskBuf = maskT.floatBuffer
                                val maskArr = FloatArray(maskBuf.remaining())
                                maskBuf.get(maskArr)

                                val mShape = maskT.info.shape
                                val numMasks = if (mShape.size >= 5) mShape[2].toInt() else 3
                                val mh = if (mShape.size >= 5) mShape[3].toInt() else 256
                                val mw = if (mShape.size >= 5) mShape[4].toInt() else 256
                                Quad(maskArr, iouArr, numMasks, mh to mw)
                            }
                        }
                    }
                }
            }
            val tInf = SystemClock.elapsedRealtime()

            val decoded = OnnxSegmentationCodec.decodeSamMultiMask(
                predMasks = raw.masks,
                iouScores = raw.ious,
                numMasks = raw.numMasks,
                maskH = raw.dims.first,
                maskW = raw.dims.second,
                transform = embedding.transform,
                targetW = targetW,
                targetH = targetH,
                prompt = prompt
            )
            val tEnd = SystemClock.elapsedRealtime()
            val mode = if (prompt.isCirclePrompt) "circle" else "tap"
            val cov = if (decoded != null) {
                "%.1f%%".format(decoded.countSelected() * 100.0 / (targetW * targetH))
            } else {
                "null"
            }
            Log.i(
                TAG,
                "SlimSAM decoder ($mode, pts=${prompt.numPoints}): inf=${tInf - tStart}ms " +
                    "post=${tEnd - tInf}ms total=${tEnd - tStart}ms ious=${raw.ious.joinToString(",") { "%.2f".format(it) }} " +
                    "coverage=$cov"
            )
            decoded
        } catch (t: Throwable) {
            Log.e(TAG, "SlimSAM decoder failed", t)
            null
        }
    }

    private fun extractArgbPixels(source: Bitmap): IntArray {
        val w = source.width
        val h = source.height
        val safeBmp = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }
        val pixels = IntArray(w * h)
        safeBmp.getPixels(pixels, 0, w, 0, 0, w, h)
        if (safeBmp !== source && !safeBmp.isRecycled) safeBmp.recycle()
        return pixels
    }

    private fun prepareWorkingBitmap(source: Bitmap, tw: Int, th: Int): Pair<Bitmap, Boolean> {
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

    private fun isValidMaskFraction(mask: SubjectMask, minFrac: Double, maxFrac: Double): Boolean {
        val frac = mask.countSelected().toDouble() / (mask.width.toDouble() * mask.height.toDouble())
        return frac in minFrac..maxFrac
    }

    override fun close() {
        cachedSam = null
        runCatching { rmbgSession?.close() }
        rmbgSession = null
        runCatching { samEncoderSession?.close() }
        samEncoderSession = null
        runCatching { samDecoderSession?.close() }
        samDecoderSession = null
        runCatching { ortEnv?.close() }
        ortEnv = null
    }

    private class Quad(
        val masks: FloatArray,
        val ious: FloatArray,
        val numMasks: Int,
        val dims: Pair<Int, Int>
    )

    companion object {
        private const val TAG = "SubjectSegmenter"
        private const val MODEL_CACHE_DIR = "onnx_v130"

        private const val RMBG_ASSET = "rmbg_1_4_quantized.onnx"
        private const val SAM_ENCODER_ASSET = "slimsam_encoder_quantized.onnx"
        private const val SAM_DECODER_ASSET = "slimsam_decoder_quantized.onnx"

        private const val RMBG_INPUT_NAME = "input"
        private const val SAM_ENC_INPUT_NAME = "pixel_values"
        private const val SAM_EMB_NAME = "image_embeddings"
        private const val SAM_POS_EMB_NAME = "image_positional_embeddings"
        private const val SAM_DEC_POINTS_NAME = "input_points"
        private const val SAM_DEC_LABELS_NAME = "input_labels"
        private const val SAM_IOU_NAME = "iou_scores"
        private const val SAM_MASKS_NAME = "pred_masks"
    }
}
