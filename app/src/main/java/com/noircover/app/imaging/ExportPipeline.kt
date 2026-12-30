package com.noircover.app.imaging

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.noircover.app.core.AutoBwProcessor
import com.noircover.app.core.BatchQueueController
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ExifOrientationMapper
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntBounds
import com.noircover.app.core.IntCropSquare
import com.noircover.app.data.ExportConfig
import com.noircover.app.data.ExportFormat
import com.noircover.app.data.ExportResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * Full-resolution export pipeline running off the main thread:
 * 1. Exact integer side x side cropped decode (BitmapRegionDecoder + EXIF inverse math, with safe full-decode fallback).
 * 2. Automatic scene-aware B&W processing strictly on the cropped region.
 * 3. Optional high-quality scaling (zero scaling for Native).
 * 4. Post-scale locked vector Parental Advisory SVG badge compositing.
 * 5. Scoped Storage MediaStore save to Pictures/AlbumCovers/.
 */
object ExportPipeline {

    private const val PREVIEW_DIALOG_MAX_EDGE = 1024
    private const val RELATIVE_PICTURES_DIR = "Pictures/AlbumCovers"
    private val TIMESTAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

    suspend fun export(
        context: Context,
        loaded: LoadedSourceImage,
        crop: IntCropSquare,
        config: ExportConfig,
        badgeRenderer: ParentalAdvisoryRenderer,
        transform: ImageTransform = ImageTransform(),
        batchTimestamp: String? = null,
        batchSequence: Int? = null,
        previewMaxEdge: Int = PREVIEW_DIALOG_MAX_EDGE
    ): ExportResult = export(
        context = context,
        metadata = loaded.toMetadata(),
        crop = crop,
        config = config,
        badgeRenderer = badgeRenderer,
        transform = transform,
        batchTimestamp = batchTimestamp,
        batchSequence = batchSequence,
        previewMaxEdge = previewMaxEdge
    )

    suspend fun export(
        context: Context,
        metadata: SourceImageMetadata,
        crop: IntCropSquare,
        config: ExportConfig,
        badgeRenderer: ParentalAdvisoryRenderer,
        transform: ImageTransform = ImageTransform(),
        batchTimestamp: String? = null,
        batchSequence: Int? = null,
        previewMaxEdge: Int = PREVIEW_DIALOG_MAX_EDGE
    ): ExportResult = withContext(Dispatchers.Default) {
        val baseW = metadata.sourceWidth
        val baseH = metadata.sourceHeight
        val rotationDeg = transform.normalizedRotation
        val safeCrop = CropGeometry.clampRotated(crop, baseW, baseH, rotationDeg)

        // 1. Decode exact side x side cropped square in post-transform orientation.
        val cropped = if (transform.isLossless) {
            decodeExactSquareCrop(context, metadata, safeCrop, transform)
        } else {
            decodeStraightenedSquareCrop(context, metadata, safeCrop, transform, baseW, baseH)
        }
        check(cropped.width == safeCrop.side && cropped.height == safeCrop.side) {
            "Cropped bitmap ${cropped.width}x${cropped.height} != expected ${safeCrop.side}x${safeCrop.side}"
        }

        // 2. Full-auto adaptive B&W pass strictly on cropped side x side pixels.
        val side = safeCrop.side
        val rawPixels = IntArray(side * side)
        cropped.getPixels(rawPixels, 0, side, 0, 0, side, side)
        cropped.recycle()

        val bwPixels = AutoBwProcessor.processPixels(rawPixels, side, side)
        val bwBitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        bwBitmap.setPixels(bwPixels, 0, side, 0, 0, side, side)

        // 3. Optional high-quality scaling (zero scaling for Native).
        val targetSide = config.resolveTargetSide(side)
        val finalBitmap = if (targetSide == side) {
            bwBitmap
        } else {
            val scaled = Bitmap.createBitmap(targetSide, targetSide, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(scaled)
            canvas.drawColor(Color.BLACK)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            canvas.drawBitmap(
                bwBitmap,
                Rect(0, 0, side, side),
                Rect(0, 0, targetSide, targetSide),
                paint
            )
            bwBitmap.recycle()
            scaled
        }

        // 4. Composite locked vector PA badge AFTER B&W and AFTER scaling.
        badgeRenderer.drawOntoCanvas(Canvas(finalBitmap), targetSide)

        // 5. Save cleanly to Pictures/AlbumCovers/.
        val timestamp = batchTimestamp ?: LocalDateTime.now().format(TIMESTAMP_FMT)
        val displayName = BatchQueueController.buildExportDisplayName(
            timestamp = timestamp,
            format = config.format,
            batchSequence = batchSequence
        )
        val saved = saveToPictures(context, finalBitmap, displayName, config.format)

        // 6. Generate memory-safe modal/thumbnail preview bitmap.
        val safeMaxEdge = previewMaxEdge.coerceAtLeast(1)
        val dialogSide = minOf(targetSide, safeMaxEdge)
        val previewBitmap = if (targetSide == dialogSide) {
            finalBitmap.copy(Bitmap.Config.ARGB_8888, false).also { finalBitmap.recycle() }
        } else {
            val scaledPreview = Bitmap.createScaledBitmap(finalBitmap, dialogSide, dialogSide, true)
            if (scaledPreview !== finalBitmap) finalBitmap.recycle()
            scaledPreview
        }

        ExportResult(
            uri = saved.uri,
            displayName = saved.displayName,
            sidePx = targetSide,
            format = config.format,
            fileSizeBytes = saved.fileSizeBytes,
            previewBitmap = previewBitmap
        )
    }

    private fun decodeExactSquareCrop(
        context: Context,
        metadata: SourceImageMetadata,
        crop: IntCropSquare,
        transform: ImageTransform
    ): Bitmap {
        val userOrientation = transform.losslessDiscreteOrientation
        val effectiveOrientation = ExifOrientationMapper.compose(
            userOrientation,
            metadata.exifOrientation
        )
        if (metadata.canUseRegionDecoder) {
            val regionResult = tryDecodeRectWithRegionDecoder(
                context = context,
                metadata = metadata,
                rect = IntBounds(crop.x, crop.y, crop.x + crop.side, crop.y + crop.side),
                effectiveOrientation = effectiveOrientation
            )
            if (regionResult != null) return regionResult
        }
        return decodeRectWithFullFallback(
            context = context,
            metadata = metadata,
            rect = IntBounds(crop.x, crop.y, crop.x + crop.side, crop.y + crop.side),
            userDiscreteOrientation = userOrientation,
            effectiveOrientation = effectiveOrientation
        )
    }

    private fun decodeStraightenedSquareCrop(
        context: Context,
        metadata: SourceImageMetadata,
        crop: IntCropSquare,
        transform: ImageTransform,
        baseW: Int,
        baseH: Int
    ): Bitmap {
        val userOrientation = transform.baseFlipOrientation
        val rotationDeg = transform.normalizedRotation
        val effectiveOrientation = ExifOrientationMapper.compose(
            userOrientation,
            metadata.exifOrientation
        )
        val patchBounds = CropGeometry.computeInverseSourceBoundingBox(
            crop = crop,
            baseW = baseW,
            baseH = baseH,
            straightenDegrees = rotationDeg,
            padPx = 2
        )
        val patchBitmap = (if (metadata.canUseRegionDecoder) {
            tryDecodeRectWithRegionDecoder(context, metadata, patchBounds, effectiveOrientation)
        } else {
            null
        }) ?: decodeRectWithFullFallback(context, metadata, patchBounds, userOrientation, effectiveOrientation)

        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(baseW, baseH, rotationDeg)
        val out = Bitmap.createBitmap(crop.side, crop.side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        val matrix = Matrix().apply {
            postTranslate(
                patchBounds.left.toFloat() - baseW * 0.5f,
                patchBounds.top.toFloat() - baseH * 0.5f
            )
            postRotate(rotationDeg)
            postTranslate(
                rotW * 0.5f - crop.x.toFloat(),
                rotH * 0.5f - crop.y.toFloat()
            )
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(patchBitmap, matrix, paint)
        if (!patchBitmap.isRecycled && patchBitmap !== out) {
            patchBitmap.recycle()
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun tryDecodeRectWithRegionDecoder(
        context: Context,
        metadata: SourceImageMetadata,
        rect: IntBounds,
        effectiveOrientation: Int
    ): Bitmap? {
        return try {
            val stream = context.contentResolver.openInputStream(metadata.uri) ?: return null
            val decoder = stream.use { s ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(s)
                } else {
                    BitmapRegionDecoder.newInstance(s, false)
                }
            } ?: return null

            try {
                if (decoder.width != metadata.rawWidth || decoder.height != metadata.rawHeight) {
                    return null
                }
                val rawRect = ExifOrientationMapper.mapDisplayRectToRawRect(
                    x = rect.left,
                    y = rect.top,
                    width = rect.width,
                    height = rect.height,
                    rawW = metadata.rawWidth,
                    rawH = metadata.rawHeight,
                    orientation = effectiveOrientation
                )
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = true
                }
                val regionBmp = decoder.decodeRegion(
                    Rect(rawRect.left, rawRect.top, rawRect.right, rawRect.bottom),
                    opts
                ) ?: return null

                if (regionBmp.width != rawRect.width || regionBmp.height != rawRect.height) {
                    regionBmp.recycle()
                    return null
                }
                val flattened = ImageLoader.ensureFlattenedSoftwareArgb8888(regionBmp, recycleInput = true)
                val oriented = ImageLoader.applyExifOrientationExact(flattened, effectiveOrientation, recycleInput = true)
                if (oriented.width != rect.width || oriented.height != rect.height) {
                    oriented.recycle()
                    return null
                }
                oriented
            } finally {
                decoder.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeRectWithFullFallback(
        context: Context,
        metadata: SourceImageMetadata,
        rect: IntBounds,
        userDiscreteOrientation: Int,
        effectiveOrientation: Int
    ): Bitmap {
        val oriented = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // ImageDecoder already applies metadata.exifOrientation; apply only the user's discrete transform.
            val source = ImageDecoder.createSource(context.contentResolver, metadata.uri)
            val decoded = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
            val flattened = ImageLoader.ensureFlattenedSoftwareArgb8888(decoded, recycleInput = true)
            ImageLoader.applyExifOrientationExact(flattened, userDiscreteOrientation, recycleInput = true)
        } else {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = true
            }
            val decoded = context.contentResolver.openInputStream(metadata.uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: throw IOException("Failed to decode full image for export")
            val software = ImageLoader.ensureFlattenedSoftwareArgb8888(decoded, recycleInput = true)
            ImageLoader.applyExifOrientationExact(software, effectiveOrientation, recycleInput = true)
        }

        if (oriented.width < rect.right || oriented.height < rect.bottom) {
            oriented.recycle()
            throw IOException(
                "Decoded image (${oriented.width}x${oriented.height}) smaller than rect $rect"
            )
        }
        val cropped = Bitmap.createBitmap(oriented, rect.left, rect.top, rect.width, rect.height)
        if (cropped !== oriented) oriented.recycle()
        return cropped
    }

    private data class SavedFileInfo(
        val uri: Uri,
        val displayName: String,
        val fileSizeBytes: Long
    )

    private fun compressBitmap(bitmap: Bitmap, format: ExportFormat, out: java.io.OutputStream) {
        val ok = when (format) {
            ExportFormat.PNG -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            ExportFormat.JPEG -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            ExportFormat.WEBP -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, out)
                } else {
                    @Suppress("DEPRECATION")
                    bitmap.compress(Bitmap.CompressFormat.WEBP, 95, out)
                }
            }
        }
        if (!ok) throw IOException("Failed to compress exported image as ${format.label}")
    }

    private fun saveToPictures(
        context: Context,
        bitmap: Bitmap,
        displayName: String,
        format: ExportFormat
    ): SavedFileInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, RELATIVE_PICTURES_DIR)
                put(MediaStore.Images.Media.WIDTH, bitmap.width)
                put(MediaStore.Images.Media.HEIGHT, bitmap.height)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Failed to create MediaStore entry")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    compressBitmap(bitmap, format, out)
                    out.flush()
                } ?: throw IOException("Failed to open output stream for $uri")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)

                val sizeBytes = queryFileSize(context, uri)
                return SavedFileInfo(uri = uri, displayName = displayName, fileSizeBytes = sizeBytes)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        }

        // API 26-28 public Pictures directory fallback.
        @Suppress("DEPRECATION")
        val picturesDir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            "AlbumCovers"
        )
        if (!picturesDir.exists() && !picturesDir.mkdirs()) {
            throw IOException("Could not create directory ${picturesDir.absolutePath}")
        }
        val targetFile = uniqueFile(picturesDir, displayName, format.extension)
        FileOutputStream(targetFile).use { out ->
            compressBitmap(bitmap, format, out)
            out.flush()
        }
        MediaScannerConnection.scanFile(
            context,
            arrayOf(targetFile.absolutePath),
            arrayOf(format.mimeType),
            null
        )
        val shareUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            targetFile
        )
        return SavedFileInfo(
            uri = shareUri,
            displayName = targetFile.name,
            fileSizeBytes = targetFile.length()
        )
    }

    private fun uniqueFile(dir: File, displayName: String, extension: String): File {
        var candidate = File(dir, displayName)
        if (!candidate.exists()) return candidate
        val stem = displayName.substringBeforeLast('.')
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$idx.$extension")
            idx++
        }
        return candidate
    }

    private fun queryFileSize(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Images.Media.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0) else 0L
            } ?: 0L
        } catch (_: Throwable) {
            0L
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "Saved"
        val kb = bytes / 1024.0
        return if (kb < 1024.0) {
            "${kb.roundToInt()} KB"
        } else {
            val mb = kb / 1024.0
            String.format(java.util.Locale.US, "%.2f MB", mb)
        }
    }
}
