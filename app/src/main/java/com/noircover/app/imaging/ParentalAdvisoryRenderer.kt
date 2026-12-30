package com.noircover.app.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import com.caverock.androidsvg.PreserveAspectRatio
import com.caverock.androidsvg.SVG
import com.noircover.app.core.BadgeLayout
import com.noircover.app.core.BadgePlacement

/**
 * Loads the bundled Parental_Advisory_label.svg once from assets and rasterizes it
 * directly onto Android Canvas at exact target pixel dimensions with zero text-font dependency.
 */
class ParentalAdvisoryRenderer(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var cachedSvg: SVG? = null

    val aspectRatio: Float by lazy {
        val vb = getSvg().documentViewBox
        if (vb != null && vb.width() > 0f && vb.height() > 0f) {
            vb.width() / vb.height()
        } else {
            BadgeLayout.DEFAULT_SVG_ASPECT_RATIO
        }
    }

    private fun getSvg(): SVG {
        cachedSvg?.let { return it }
        synchronized(this) {
            cachedSvg?.let { return it }
            val loaded = SVG.getFromAsset(appContext.assets, ASSET_NAME)
            loaded.documentPreserveAspectRatio = PreserveAspectRatio.STRETCH
            cachedSvg = loaded
            return loaded
        }
    }

    /**
     * Composites the vector PA label at the exact locked commercial placement
     * for a square cover of side [outputSide].
     */
    fun drawOntoCanvas(canvas: Canvas, outputSide: Int): BadgePlacement {
        val placement = BadgeLayout.compute(outputSide, aspectRatio)
        val svg = getSvg()
        synchronized(this) {
            val saveCount = canvas.save()
            canvas.translate(placement.leftPx.toFloat(), placement.topPx.toFloat())
            canvas.clipRect(0f, 0f, placement.widthPx.toFloat(), placement.heightPx.toFloat())
            svg.setDocumentWidth(placement.widthPx.toFloat())
            svg.setDocumentHeight(placement.heightPx.toFloat())
            svg.renderToCanvas(canvas, RectF(0f, 0f, placement.widthPx.toFloat(), placement.heightPx.toFloat()))
            canvas.restoreToCount(saveCount)
        }
        return placement
    }

    /**
     * Renders a crisp rasterized badge bitmap for live Compose overlay display.
     */
    fun renderBadgeBitmap(widthPx: Int, heightPx: Int): Bitmap {
        val w = widthPx.coerceAtLeast(1)
        val h = heightPx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val svg = getSvg()
        synchronized(this) {
            svg.setDocumentWidth(w.toFloat())
            svg.setDocumentHeight(h.toFloat())
            svg.renderToCanvas(canvas, RectF(0f, 0f, w.toFloat(), h.toFloat()))
        }
        return bitmap
    }

    companion object {
        const val ASSET_NAME = "Parental_Advisory_label.svg"
    }
}
