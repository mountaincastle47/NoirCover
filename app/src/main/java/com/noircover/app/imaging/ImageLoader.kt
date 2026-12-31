package com.noircover.app.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.noircover.app.core.AutoBwProcessor
import com.noircover.app.core.ExifOrientationMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

data class SourceImageMetadata(
    val uri: Uri,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val exifOrientation: Int,
    val canUseRegionDecoder: Boolean,
    val mimeType: String?
)

data class LoadedSourceImage(
    val uri: Uri,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val exifOrientation: Int,
    val canUseRegionDecoder: Boolean,
    val mimeType: String?,
    val previewBitmap: Bitmap,
    val previewLuma: ByteArray
)

fun LoadedSourceImage.toMetadata(): SourceImageMetadata = SourceImageMetadata(
    uri = uri,
    sourceWidth = sourceWidth,
    sourceHeight = sourceHeight,
    rawWidth = rawWidth,
    rawHeight = rawHeight,
    exifOrientation = exifOrientation,
    canUseRegionDecoder = canUseRegionDecoder,
    mimeType = mimeType
)

object ImageLoader {

    private const val PREVIEW_MAX_EDGE = 1600

    suspend fun loadMetadataOnly(context: Context, uri: Uri): SourceImageMetadata = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val mimeType = resolver.getType(uri)

        val exifOrientation = readExifOrientation(context, uri)

        // Probe raw bounds via BitmapFactory first (fast, exact pre-EXIF dimensions).
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val stream = resolver.openInputStream(uri) ?: throw IOException("Could not open image stream")
        stream.use { s ->
            BitmapFactory.decodeStream(s, null, boundsOpts)
        }

        val rawW: Int
        val rawH: Int
        val sourceW: Int
        val sourceH: Int
        val canUseRegionDecoder: Boolean

        if (boundsOpts.outWidth > 0 && boundsOpts.outHeight > 0) {
            rawW = boundsOpts.outWidth
            rawH = boundsOpts.outHeight
            val (dw, dh) = ExifOrientationMapper.displayDimensions(rawW, rawH, exifOrientation)
            sourceW = dw
            sourceH = dh
            canUseRegionDecoder = true
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Fallback for formats where BitmapFactory header probe returns -1 (e.g. AVIF / some DNG).
            val (pw, ph) = probeDimensionsWithImageDecoder(context, uri)
            sourceW = pw
            sourceH = ph
            rawW = pw
            rawH = ph
            canUseRegionDecoder = false
        } else {
            throw IOException("Unsupported image format or unreadable image dimensions")
        }

        SourceImageMetadata(
            uri = uri,
            sourceWidth = sourceW,
            sourceHeight = sourceH,
            rawWidth = rawW,
            rawHeight = rawH,
            exifOrientation = exifOrientation,
            canUseRegionDecoder = canUseRegionDecoder,
            mimeType = mimeType
        )
    }

    suspend fun load(context: Context, uri: Uri): LoadedSourceImage = withContext(Dispatchers.IO) {
        val meta = loadMetadataOnly(context, uri)
        val rawPreview = decodePreviewBitmap(context, uri, meta.rawWidth, meta.rawHeight, meta.exifOrientation)
        val previewBitmap = ensureFlattenedSoftwareArgb8888(rawPreview, recycleInput = true)

        val pixels = IntArray(previewBitmap.width * previewBitmap.height)
        previewBitmap.getPixels(pixels, 0, previewBitmap.width, 0, 0, previewBitmap.width, previewBitmap.height)
        val previewLuma = AutoBwProcessor.extractLuma(pixels)

        LoadedSourceImage(
            uri = meta.uri,
            sourceWidth = meta.sourceWidth,
            sourceHeight = meta.sourceHeight,
            rawWidth = meta.rawWidth,
            rawHeight = meta.rawHeight,
            exifOrientation = meta.exifOrientation,
            canUseRegionDecoder = meta.canUseRegionDecoder,
            mimeType = meta.mimeType,
            previewBitmap = previewBitmap,
            previewLuma = previewLuma
        )
    }

    suspend fun loadProxyBitmapForDetection(
        context: Context,
        uri: Uri,
        meta: SourceImageMetadata,
        maxEdge: Int = 512
    ): Bitmap = withContext(Dispatchers.IO) {
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
                val iw = info.size.width
                val ih = info.size.height
                val maxDim = maxOf(iw, ih)
                if (maxDim > maxEdge) {
                    val scale = maxEdge.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (iw * scale).roundToInt().coerceAtLeast(1),
                        (ih * scale).roundToInt().coerceAtLeast(1)
                    )
                }
            }
        } else {
            var sample = 1
            val maxRaw = maxOf(meta.rawWidth, meta.rawHeight)
            while (maxRaw / sample > maxEdge) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            }
            val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: throw IOException("Failed to decode detection proxy bitmap")
            val flat = ensureFlattenedSoftwareArgb8888(bmp, recycleInput = true)
            applyExifOrientationExact(flat, meta.exifOrientation, recycleInput = true)
        }
        ensureFlattenedSoftwareArgb8888(decoded, recycleInput = true)
    }

    fun readExifOrientation(context: Context, uri: Uri): Int {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    private fun probeDimensionsWithImageDecoder(context: Context, uri: Uri): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            throw IOException("ImageDecoder requires API 28+")
        }
        var detectedW = -1
        var detectedH = -1
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        // ImageDecoder applies EXIF automatically when decoding; probe header size and cancel decode via sentinel.
        val stop = object : RuntimeException("HEADER_ONLY") {}
        try {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                detectedW = info.size.width
                detectedH = info.size.height
                throw stop
            }
        } catch (e: RuntimeException) {
            if (e !== stop) throw e
        }
        if (detectedW <= 0 || detectedH <= 0) {
            throw IOException("Could not determine image dimensions")
        }
        // ImageDecoder.ImageInfo.size reports the post-EXIF orientation dimensions on Android.
        return detectedW to detectedH
    }

    private fun decodePreviewBitmap(
        context: Context,
        uri: Uri,
        rawW: Int,
        rawH: Int,
        exifOrientation: Int
    ): Bitmap {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
                val iw = info.size.width
                val ih = info.size.height
                val maxDim = maxOf(iw, ih)
                if (maxDim > PREVIEW_MAX_EDGE) {
                    val scale = PREVIEW_MAX_EDGE.toFloat() / maxDim.toFloat()
                    val tw = (iw * scale).roundToInt().coerceAtLeast(1)
                    val th = (ih * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(tw, th)
                }
            }
        }

        // API 26-27 fallback: BitmapFactory with power-of-2 subsampling + exact EXIF permutation.
        var sample = 1
        val maxRaw = maxOf(rawW, rawH)
        while (maxRaw / sample > PREVIEW_MAX_EDGE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: throw IOException("Failed to decode image preview")

        val software = ensureFlattenedSoftwareArgb8888(decoded, recycleInput = true)
        return applyExifOrientationExact(software, exifOrientation, recycleInput = true)
    }

    /**
     * Ensures a bitmap is a mutable software ARGB_8888 bitmap (handles hardware & RGBA_F16/HDR)
     * and composites transparent pixels onto solid neutral black (#000000).
     */
    fun ensureFlattenedSoftwareArgb8888(input: Bitmap, recycleInput: Boolean): Bitmap {
        val needsCopy = input.config != Bitmap.Config.ARGB_8888 || !input.isMutable || input.hasAlpha()
        if (!needsCopy) {
            return input
        }
        val out = Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(input, 0f, 0f, paint)
        if (recycleInput && !input.isRecycled && input !== out) {
            input.recycle()
        }
        return out
    }

    /**
     * Applies exact integer EXIF pixel permutation on a mutable ARGB_8888 bitmap.
     */
    fun applyExifOrientationExact(
        input: Bitmap,
        exifOrientation: Int,
        recycleInput: Boolean
    ): Bitmap {
        if (ExifOrientationMapper.isIdentity(exifOrientation)) {
            return input
        }
        val w = input.width
        val h = input.height
        val rawPixels = IntArray(w * h)
        input.getPixels(rawPixels, 0, w, 0, 0, w, h)
        val (oriented, dims) = ExifOrientationMapper.transformPixelsForward(
            rawPixels = rawPixels,
            rawW = w,
            rawH = h,
            orientation = exifOrientation
        )
        val out = Bitmap.createBitmap(dims.first, dims.second, Bitmap.Config.ARGB_8888)
        out.setPixels(oriented, 0, dims.first, 0, 0, dims.first, dims.second)
        if (recycleInput && !input.isRecycled && input !== out) {
            input.recycle()
        }
        return out
    }
}
