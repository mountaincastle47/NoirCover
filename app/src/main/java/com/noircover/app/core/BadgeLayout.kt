package com.noircover.app.core

import kotlin.math.roundToInt

data class BadgePlacement(
    val leftPx: Int,
    val topPx: Int,
    val widthPx: Int,
    val heightPx: Int
)

/**
 * Locked commercial album-cover placement for the Parental Advisory label.
 * Derived from RIAA CD standard proportions rounded for digital legibility.
 */
object BadgeLayout {
    const val BADGE_WIDTH_RATIO = 0.220f
    const val BADGE_MARGIN_RIGHT_RATIO = 0.045f
    const val BADGE_MARGIN_BOTTOM_RATIO = 0.045f

    /** Intrinsic viewBox aspect ratio of Parental_Advisory_label.svg (147.48752 / 92.179688). */
    const val DEFAULT_SVG_ASPECT_RATIO = 147.48752f / 92.179688f

    fun compute(
        outputSide: Int,
        svgAspectRatio: Float = DEFAULT_SVG_ASPECT_RATIO
    ): BadgePlacement {
        require(outputSide >= 1) { "outputSide must be >= 1, got $outputSide" }
        val safeAspect = if (svgAspectRatio.isFinite() && svgAspectRatio > 0f) {
            svgAspectRatio
        } else {
            DEFAULT_SVG_ASPECT_RATIO
        }
        val badgeWidthPx = (outputSide * BADGE_WIDTH_RATIO).roundToInt().coerceIn(1, outputSide)
        val badgeHeightPx = (badgeWidthPx / safeAspect).roundToInt().coerceIn(1, outputSide)
        val marginRightPx = (outputSide * BADGE_MARGIN_RIGHT_RATIO).roundToInt()
        val marginBottomPx = (outputSide * BADGE_MARGIN_BOTTOM_RATIO).roundToInt()
        val badgeLeftPx = (outputSide - marginRightPx - badgeWidthPx)
            .coerceIn(0, outputSide - badgeWidthPx)
        val badgeTopPx = (outputSide - marginBottomPx - badgeHeightPx)
            .coerceIn(0, outputSide - badgeHeightPx)
        return BadgePlacement(
            leftPx = badgeLeftPx,
            topPx = badgeTopPx,
            widthPx = badgeWidthPx,
            heightPx = badgeHeightPx
        )
    }
}
