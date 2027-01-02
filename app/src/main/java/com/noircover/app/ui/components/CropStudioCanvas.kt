package com.noircover.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noircover.app.core.BadgeLayout
import com.noircover.app.core.CornerHandle
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.ImageTransform
import com.noircover.app.core.IntCropSquare
import com.noircover.app.core.NormPoint
import com.noircover.app.core.PromptPin
import com.noircover.app.core.SubjectMaskGeometry
import com.noircover.app.imaging.ParentalAdvisoryRenderer
import com.noircover.app.ui.theme.StudioColors
import kotlin.math.hypot
import kotlin.math.roundToInt

private sealed interface DragMode {
    data object None : DragMode
    data class Pan(val startCrop: IntCropSquare, val startPointer: Offset) : DragMode
    data class ResizeCorner(
        val handle: CornerHandle,
        val startCrop: IntCropSquare,
        val startPointer: Offset
    ) : DragMode
    data class Pinch(val startCrop: IntCropSquare, val startDistance: Float) : DragMode
}

@Composable
fun CropStudioCanvas(
    sourceKey: Any,
    orientedPreviewBitmap: Bitmap,
    baseWidth: Int,
    baseHeight: Int,
    isFlippedHorizontal: Boolean,
    straightenDegrees: Float,
    isStraightening: Boolean,
    crop: IntCropSquare,
    gradedPreviewBitmap: Bitmap?,
    showGrid: Boolean,
    showSubjectOverlay: Boolean,
    subjectOverlayBitmap: Bitmap?,
    subjectAnchorCanvasPoint: Offset?,
    isCircleSelectMode: Boolean,
    interactivePins: List<PromptPin> = emptyList(),
    tapPinPositive: Boolean = true,
    hasActiveSession: Boolean = false,
    onSetTapPinPolarity: (Boolean) -> Unit = {},
    onUndoPin: () -> Unit = {},
    onResetSession: () -> Unit = {},
    onDoneInteractive: () -> Unit = {},
    onTapSelect: (NormPoint) -> Unit,
    onCircleDrawn: (List<NormPoint>) -> Unit,
    badgeRenderer: ParentalAdvisoryRenderer,
    onInteractionStart: () -> Unit,
    onCropChanged: (IntCropSquare) -> Unit,
    onInteractionEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val handleTouchRadiusPx = with(density) { 28.dp.toPx() }
    val handleArmLengthPx = with(density) { 18.dp.toPx() }
    val handleStrokePx = with(density) { 3.dp.toPx() }
    val borderStrokePx = with(density) { 1.dp.toPx() }
    val gridStrokePx = with(density) { 0.85.dp.toPx() }
    val fineGridStrokePx = with(density) { 0.65.dp.toPx() }
    val crosshairArmPx = with(density) { 10.dp.toPx() }
    val minCircleSpanPx = with(density) { 12.dp.toPx() }

    val orientedImage = remember(orientedPreviewBitmap) { orientedPreviewBitmap.asImageBitmap() }
    val gradedImage = remember(gradedPreviewBitmap) { gradedPreviewBitmap?.asImageBitmap() }
    val subjectOverlayImage = remember(subjectOverlayBitmap) { subjectOverlayBitmap?.asImageBitmap() }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var liveCirclePts by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var liveTapIndicator by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(liveTapIndicator) {
        if (liveTapIndicator != null) {
            delay(450L)
            liveTapIndicator = null
        }
    }

    val currentCrop by rememberUpdatedState(crop)
    val currentBaseW by rememberUpdatedState(baseWidth)
    val currentBaseH by rememberUpdatedState(baseHeight)
    val currentFlip by rememberUpdatedState(isFlippedHorizontal)
    val currentAngle by rememberUpdatedState(straightenDegrees)
    val currentCircleMode by rememberUpdatedState(isCircleSelectMode)
    val currentOnTapSelect by rememberUpdatedState(onTapSelect)
    val currentOnCircleDrawn by rememberUpdatedState(onCircleDrawn)
    val currentOnStart by rememberUpdatedState(onInteractionStart)
    val currentOnChange by rememberUpdatedState(onCropChanged)
    val currentOnEnd by rememberUpdatedState(onInteractionEnd)

    fun computeImageRect(container: IntSize, srcW: Int, srcH: Int): Rect {
        if (container.width <= 0 || container.height <= 0 || srcW <= 0 || srcH <= 0) return Rect.Zero
        val imgAspect = srcW.toFloat() / srcH.toFloat()
        val viewAspect = container.width.toFloat() / container.height.toFloat()
        val w: Float
        val h: Float
        if (imgAspect > viewAspect) {
            w = container.width.toFloat()
            h = w / imgAspect
        } else {
            h = container.height.toFloat()
            w = h * imgAspect
        }
        val left = (container.width - w) * 0.5f
        val top = (container.height - h) * 0.5f
        return Rect(offset = Offset(left, top), size = Size(w, h))
    }

    fun cropToScreenRect(c: IntCropSquare, rotRect: Rect, rotW: Int, rotH: Int): Rect {
        val sx = rotRect.width / rotW.toFloat()
        val sy = rotRect.height / rotH.toFloat()
        val left = rotRect.left + c.x * sx
        val top = rotRect.top + c.y * sy
        val side = c.side * sx
        return Rect(left, top, left + side, top + side)
    }

    val (rotWNow, rotHNow) = CropGeometry.rotatedCanvasSize(baseWidth, baseHeight, straightenDegrees)
    val rotRectNow = computeImageRect(canvasSize, rotWNow, rotHNow)
    val cropRectNow = if (rotRectNow.width > 0f) {
        cropToScreenRect(crop, rotRectNow, rotWNow, rotHNow)
    } else {
        Rect.Zero
    }
    val badgePlacementNow = if (cropRectNow.width >= 4f) {
        BadgeLayout.compute(cropRectNow.width.roundToInt().coerceAtLeast(1), badgeRenderer.aspectRatio)
    } else {
        null
    }
    // Quantize badge render size slightly to avoid unnecessary allocations during fluid resize.
    val badgeRenderWidth = ((badgePlacementNow?.widthPx ?: 0) + 7) / 8 * 8
    val badgeImage = remember(badgeRenderWidth) {
        if (badgeRenderWidth >= 8) {
            val h = (badgeRenderWidth / badgeRenderer.aspectRatio).roundToInt().coerceAtLeast(1)
            badgeRenderer.renderBadgeBitmap(badgeRenderWidth, h).asImageBitmap()
        } else {
            null
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { canvasSize = it }
                .pointerInput(sourceKey) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val bw = currentBaseW
                        val bh = currentBaseH
                        val angle = currentAngle
                        val (rotW, rotH) = CropGeometry.rotatedCanvasSize(bw, bh, angle)
                        val rotRect = computeImageRect(canvasSize, rotW, rotH)
                        if (rotRect.width <= 0f || rotRect.height <= 0f) return@awaitEachGesture

                        // Circle/Tap-to-Select mode intercepts 1-finger gestures:
                        // - Quick tap (< 12dp drag) -> instant SlimSAM Tap-to-Select
                        // - Dragged loop (>= 12dp span) -> SlimSAM Box + Points Circle-to-Select
                        if (currentCircleMode) {
                            val pts = ArrayList<Offset>(64)
                            pts.add(down.position)
                            liveCirclePts = listOf(down.position)
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    pts.add(pressed[0].position)
                                    liveCirclePts = pts.toList()
                                    pressed[0].consume()
                                }
                                var minX = Float.POSITIVE_INFINITY
                                var minY = Float.POSITIVE_INFINITY
                                var maxX = Float.NEGATIVE_INFINITY
                                var maxY = Float.NEGATIVE_INFINITY
                                for (p in pts) {
                                    if (p.x < minX) minX = p.x
                                    if (p.y < minY) minY = p.y
                                    if (p.x > maxX) maxX = p.x
                                    if (p.y > maxY) maxY = p.y
                                }
                                val transform = ImageTransform(
                                    isFlippedHorizontal = currentFlip,
                                    rotationDegrees = angle
                                )
                                val span = hypot(maxX - minX, maxY - minY)
                                if (span < minCircleSpanPx) {
                                    if (rotRect.contains(down.position)) {
                                        val rx = (down.position.x - rotRect.left) * (rotW.toDouble() / rotRect.width.toDouble())
                                        val ry = (down.position.y - rotRect.top) * (rotH.toDouble() / rotRect.height.toDouble())
                                        val tapNorm = SubjectMaskGeometry.rotatedCanvasToBaseNorm(rx, ry, bw, bh, transform)
                                        liveTapIndicator = down.position
                                        currentOnTapSelect(tapNorm)
                                    }
                                } else if (pts.size >= 3) {
                                    val normPts = pts.map { p ->
                                        val rx = (p.x - rotRect.left) * (rotW.toDouble() / rotRect.width.toDouble())
                                        val ry = (p.y - rotRect.top) * (rotH.toDouble() / rotRect.height.toDouble())
                                        SubjectMaskGeometry.rotatedCanvasToBaseNorm(rx, ry, bw, bh, transform)
                                    }
                                    currentOnCircleDrawn(normPts)
                                }
                            } finally {
                                liveCirclePts = emptyList()
                            }
                            return@awaitEachGesture
                        }

                        val startCrop = currentCrop
                        val cropScreen = cropToScreenRect(startCrop, rotRect, rotW, rotH)

                        val corners = listOf(
                            CornerHandle.TOP_LEFT to cropScreen.topLeft,
                            CornerHandle.TOP_RIGHT to cropScreen.topRight,
                            CornerHandle.BOTTOM_LEFT to cropScreen.bottomLeft,
                            CornerHandle.BOTTOM_RIGHT to cropScreen.bottomRight
                        )
                        val hitCorner = corners
                            .map { (h, pt) -> h to hypot(down.position.x - pt.x, down.position.y - pt.y) }
                            .filter { it.second <= handleTouchRadiusPx }
                            .minByOrNull { it.second }
                            ?.first

                        var mode: DragMode = when {
                            hitCorner != null -> DragMode.ResizeCorner(
                                handle = hitCorner,
                                startCrop = startCrop,
                                startPointer = down.position
                            )

                            cropScreen.inflate(handleTouchRadiusPx * 0.35f).contains(down.position) ->
                                DragMode.Pan(
                                    startCrop = startCrop,
                                    startPointer = down.position
                                )

                            else -> DragMode.None
                        }

                        if (mode is DragMode.None) return@awaitEachGesture

                        var interacted = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed: List<PointerInputChange> = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                if (!interacted) {
                                    interacted = true
                                    currentOnStart()
                                }

                                val activeBw = currentBaseW
                                val activeBh = currentBaseH
                                val activeAngle = currentAngle
                                val (activeRotW, activeRotH) = CropGeometry.rotatedCanvasSize(
                                    activeBw, activeBh, activeAngle
                                )
                                val activeRotRect = computeImageRect(canvasSize, activeRotW, activeRotH)

                                if (pressed.size >= 2) {
                                    val p0 = pressed[0].position
                                    val p1 = pressed[1].position
                                    val dist = hypot(p1.x - p0.x, p1.y - p0.y).coerceAtLeast(10f)
                                    val pinchMode = mode as? DragMode.Pinch ?: DragMode.Pinch(
                                        startCrop = currentCrop,
                                        startDistance = dist
                                    ).also { mode = it }
                                    val zoom = dist / pinchMode.startDistance
                                    val updated = CropGeometry.pinchResizeFromAnchorRotated(
                                        startCrop = pinchMode.startCrop,
                                        zoomFactor = zoom,
                                        baseW = activeBw,
                                        baseH = activeBh,
                                        straightenDegrees = activeAngle
                                    )
                                    currentOnChange(updated)
                                    pressed.forEach { it.consume() }
                                } else {
                                    val pt = pressed[0].position
                                    when (val active = mode) {
                                        is DragMode.Pan -> {
                                            val updated = CropGeometry.panFromAnchorRotated(
                                                startCrop = active.startCrop,
                                                totalScreenDx = pt.x - active.startPointer.x,
                                                totalScreenDy = pt.y - active.startPointer.y,
                                                renderedW = activeRotRect.width,
                                                renderedH = activeRotRect.height,
                                                baseW = activeBw,
                                                baseH = activeBh,
                                                straightenDegrees = activeAngle
                                            )
                                            currentOnChange(updated)
                                            pressed[0].consume()
                                        }

                                        is DragMode.ResizeCorner -> {
                                            val updated = CropGeometry.resizeCornerFromAnchorRotated(
                                                startCrop = active.startCrop,
                                                handle = active.handle,
                                                totalScreenDx = pt.x - active.startPointer.x,
                                                totalScreenDy = pt.y - active.startPointer.y,
                                                renderedW = activeRotRect.width,
                                                renderedH = activeRotRect.height,
                                                baseW = activeBw,
                                                baseH = activeBh,
                                                straightenDegrees = activeAngle
                                            )
                                            currentOnChange(updated)
                                            pressed[0].consume()
                                        }

                                        is DragMode.Pinch -> {
                                            // Second finger lifted: transition smoothly back to pan from current crop.
                                            mode = DragMode.Pan(
                                                startCrop = currentCrop,
                                                startPointer = pt
                                            )
                                            pressed[0].consume()
                                        }

                                        DragMode.None -> Unit
                                    }
                                }
                            }
                        } finally {
                            if (interacted) {
                                currentOnEnd()
                            }
                        }
                    }
                }
        ) {
            if (rotRectNow.width <= 0f || rotRectNow.height <= 0f) return@Canvas

            val pxPerSrc = rotRectNow.width / rotWNow.toFloat()
            val baseScreenW = baseWidth * pxPerSrc
            val baseScreenH = baseHeight * pxPerSrc
            val baseTopLeft = Offset(
                x = rotRectNow.center.x - baseScreenW * 0.5f,
                y = rotRectNow.center.y - baseScreenH * 0.5f
            )
            val baseDstOffset = IntOffset(baseTopLeft.x.roundToInt(), baseTopLeft.y.roundToInt())
            val baseDstSize = IntSize(baseScreenW.roundToInt().coerceAtLeast(1), baseScreenH.roundToInt().coerceAtLeast(1))
            val baseRectSize = Size(baseScreenW, baseScreenH)
            val hasRotation = CropGeometry.exactCardinalAngle(straightenDegrees) != 0

            // 1. Oriented original image dimmed by scrim outside the 1:1 crop square.
            if (hasRotation) {
                withTransform({
                    rotate(degrees = straightenDegrees, pivot = rotRectNow.center)
                }) {
                    drawImage(
                        image = orientedImage,
                        dstOffset = baseDstOffset,
                        dstSize = baseDstSize
                    )
                    drawRect(
                        color = StudioColors.CropScrim,
                        topLeft = baseTopLeft,
                        size = baseRectSize
                    )
                }
            } else {
                drawImage(
                    image = orientedImage,
                    dstOffset = baseDstOffset,
                    dstSize = baseDstSize
                )
                drawRect(
                    color = StudioColors.CropScrim,
                    topLeft = baseTopLeft,
                    size = baseRectSize
                )
            }

            // 2. Live WYSIWYG auto B&W preview + strictly upright PA badge & grid clipped inside crop square.
            clipRect(
                left = cropRectNow.left,
                top = cropRectNow.top,
                right = cropRectNow.right,
                bottom = cropRectNow.bottom
            ) {
                if (hasRotation) {
                    withTransform({
                        rotate(degrees = straightenDegrees, pivot = rotRectNow.center)
                    }) {
                        drawImage(
                            image = gradedImage ?: orientedImage,
                            dstOffset = baseDstOffset,
                            dstSize = baseDstSize
                        )
                    }
                } else {
                    drawImage(
                        image = gradedImage ?: orientedImage,
                        dstOffset = baseDstOffset,
                        dstSize = baseDstSize
                    )
                }

                if (badgeImage != null && badgePlacementNow != null) {
                    val bLeft = (cropRectNow.left + badgePlacementNow.leftPx).roundToInt()
                    val bTop = (cropRectNow.top + badgePlacementNow.topPx).roundToInt()
                    drawImage(
                        image = badgeImage,
                        dstOffset = IntOffset(bLeft, bTop),
                        dstSize = IntSize(badgePlacementNow.widthPx, badgePlacementNow.heightPx)
                    )
                }

                // 3. Temporary fine 6x6 leveling grid while straightening, or optional 3x3 Rule-of-Thirds grid.
                if (isStraightening) {
                    val stepW = cropRectNow.width / 6f
                    val stepH = cropRectNow.height / 6f
                    for (i in 1..5) {
                        val isCenter = i == 3
                        val color = if (isCenter) StudioColors.Crosshair else StudioColors.GridLine
                        val stroke = if (isCenter) gridStrokePx * 1.15f else fineGridStrokePx
                        val vx = cropRectNow.left + stepW * i
                        val hy = cropRectNow.top + stepH * i
                        drawLine(
                            color = color,
                            start = Offset(vx, cropRectNow.top),
                            end = Offset(vx, cropRectNow.bottom),
                            strokeWidth = stroke
                        )
                        drawLine(
                            color = color,
                            start = Offset(cropRectNow.left, hy),
                            end = Offset(cropRectNow.right, hy),
                            strokeWidth = stroke
                        )
                    }
                } else if (showGrid) {
                    val thirdW = cropRectNow.width / 3f
                    val thirdH = cropRectNow.height / 3f
                    for (i in 1..2) {
                        val vx = cropRectNow.left + thirdW * i
                        val hy = cropRectNow.top + thirdH * i
                        drawLine(
                            color = StudioColors.GridLine,
                            start = Offset(vx, cropRectNow.top),
                            end = Offset(vx, cropRectNow.bottom),
                            strokeWidth = gridStrokePx
                        )
                        drawLine(
                            color = StudioColors.GridLine,
                            start = Offset(cropRectNow.left, hy),
                            end = Offset(cropRectNow.right, hy),
                            strokeWidth = gridStrokePx
                        )
                    }
                    val cx = cropRectNow.center.x
                    val cy = cropRectNow.center.y
                    drawLine(
                        color = StudioColors.Crosshair,
                        start = Offset(cx - crosshairArmPx, cy),
                        end = Offset(cx + crosshairArmPx, cy),
                        strokeWidth = gridStrokePx * 1.3f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = StudioColors.Crosshair,
                        start = Offset(cx, cy - crosshairArmPx),
                        end = Offset(cx, cy + crosshairArmPx),
                        strokeWidth = gridStrokePx * 1.3f,
                        cap = StrokeCap.Round
                    )
                }
            }

            // 4. Crisp 1dp white crop border + 4 L-shaped corner handles.
            drawRect(
                color = Color.White,
                topLeft = cropRectNow.topLeft,
                size = cropRectNow.size,
                style = Stroke(width = borderStrokePx)
            )
            drawCornerHandles(
                rect = cropRectNow,
                armLength = handleArmLengthPx,
                strokeWidth = handleStrokePx
            )

            // 5. Optional translucent subject mask overlay + active center anchor crosshair.
            if (showSubjectOverlay && subjectOverlayImage != null) {
                withTransform({
                    if (hasRotation) {
                        rotate(degrees = straightenDegrees, pivot = rotRectNow.center)
                    }
                    if (isFlippedHorizontal) {
                        scale(scaleX = -1f, scaleY = 1f, pivot = rotRectNow.center)
                    }
                }) {
                    drawImage(
                        image = subjectOverlayImage,
                        dstOffset = baseDstOffset,
                        dstSize = baseDstSize,
                        alpha = 0.36f
                    )
                }
            }

            if (showSubjectOverlay && subjectAnchorCanvasPoint != null) {
                val ax = rotRectNow.left + subjectAnchorCanvasPoint.x * pxPerSrc
                val ay = rotRectNow.top + subjectAnchorCanvasPoint.y * pxPerSrc
                val r = 6.dp.toPx()
                drawCircle(
                    color = StudioColors.SubjectCyan,
                    radius = r,
                    center = Offset(ax, ay),
                    style = Stroke(width = 1.8.dp.toPx())
                )
                drawLine(
                    color = StudioColors.SubjectCyan,
                    start = Offset(ax - r * 1.8f, ay),
                    end = Offset(ax + r * 1.8f, ay),
                    strokeWidth = 1.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = StudioColors.SubjectCyan,
                    start = Offset(ax, ay - r * 1.8f),
                    end = Offset(ax, ay + r * 1.8f),
                    strokeWidth = 1.6.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // 5b. Interactive sticker-maker prompt pins (+ green / - red) in rotated canvas space.
            if (isCircleSelectMode && interactivePins.isNotEmpty()) {
                val pinTransform = ImageTransform(
                    isFlippedHorizontal = isFlippedHorizontal,
                    rotationDegrees = straightenDegrees
                )
                val pinRadius = 7.dp.toPx()
                val pinOutline = 1.6.dp.toPx()
                val glyphHalf = 3.2.dp.toPx()
                val glyphStroke = 1.8.dp.toPx()
                for (pin in interactivePins) {
                    val (rx, ry) = SubjectMaskGeometry.baseNormToRotatedCanvas(
                        nx = pin.point.x.toDouble(),
                        ny = pin.point.y.toDouble(),
                        baseW = baseWidth,
                        baseH = baseHeight,
                        transform = pinTransform
                    )
                    val sx = (rotRectNow.left + rx * pxPerSrc).toFloat()
                    val sy = (rotRectNow.top + ry * pxPerSrc).toFloat()
                    val center = Offset(sx, sy)
                    val fillColor = if (pin.positive) Color(0xFF22C55E) else Color(0xFFEF4444)
                    drawCircle(color = fillColor, radius = pinRadius, center = center)
                    drawCircle(
                        color = Color.White,
                        radius = pinRadius,
                        center = center,
                        style = Stroke(width = pinOutline)
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(sx - glyphHalf, sy),
                        end = Offset(sx + glyphHalf, sy),
                        strokeWidth = glyphStroke,
                        cap = StrokeCap.Round
                    )
                    if (pin.positive) {
                        drawLine(
                            color = Color.White,
                            start = Offset(sx, sy - glyphHalf),
                            end = Offset(sx, sy + glyphHalf),
                            strokeWidth = glyphStroke,
                            cap = StrokeCap.Round
                        )
                    }
                }
            }

            // 6. Live glowing dashed loop while user draws a Circle-to-Select region.
            if (liveCirclePts.size >= 2) {
                val path = Path().apply {
                    moveTo(liveCirclePts[0].x, liveCirclePts[0].y)
                    for (i in 1 until liveCirclePts.size) {
                        lineTo(liveCirclePts[i].x, liveCirclePts[i].y)
                    }
                }
                drawPath(
                    path = path,
                    color = StudioColors.SubjectCyan,
                    style = Stroke(
                        width = 2.6.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                    )
                )
            }

            // 7. Brief cyan tap ring feedback for Tap-to-Select.
            liveTapIndicator?.let { tapPt ->
                drawCircle(
                    color = StudioColors.SubjectCyan.copy(alpha = 0.25f),
                    radius = 18.dp.toPx(),
                    center = tapPt
                )
                drawCircle(
                    color = StudioColors.SubjectCyan,
                    radius = 18.dp.toPx(),
                    center = tapPt,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawCircle(
                    color = StudioColors.SubjectCyan,
                    radius = 3.5.dp.toPx(),
                    center = tapPt
                )
            }
        }

        if (isCircleSelectMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xD80E0E10))
                    .border(1.dp, StudioColors.Outline, RoundedCornerShape(999.dp))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                InteractiveBarPill(
                    label = "+ Add",
                    active = tapPinPositive,
                    activeBg = Color(0xFF22C55E),
                    activeFg = Color(0xFF0A0A0C),
                    borderColor = if (tapPinPositive) Color(0xFF22C55E) else StudioColors.Outline,
                    onClick = { onSetTapPinPolarity(true) }
                )
                InteractiveBarPill(
                    label = "− Cut",
                    active = !tapPinPositive,
                    activeBg = Color(0xFFEF4444),
                    activeFg = Color.White,
                    borderColor = if (!tapPinPositive) Color(0xFFEF4444) else StudioColors.Outline,
                    onClick = { onSetTapPinPolarity(false) }
                )
                InteractiveBarPill(
                    label = "Undo",
                    enabled = interactivePins.isNotEmpty(),
                    onClick = onUndoPin
                )
                InteractiveBarPill(
                    label = "New",
                    enabled = hasActiveSession,
                    onClick = onResetSession
                )
                InteractiveBarPill(
                    label = "Done",
                    active = false,
                    inactiveFg = Color(0xFF22D3EE),
                    borderColor = Color(0xFF22D3EE).copy(alpha = 0.7f),
                    onClick = onDoneInteractive
                )
            }
        }
    }
}

@Composable
private fun InteractiveBarPill(
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    activeBg: Color = StudioColors.SubjectCyan,
    activeFg: Color = StudioColors.Background,
    inactiveFg: Color = StudioColors.TextPrimary,
    borderColor: Color = StudioColors.Outline,
    onClick: () -> Unit
) {
    val bg = if (active) activeBg else Color(0xFF1A1A1F)
    val fg = when {
        !enabled -> StudioColors.TextSecondary.copy(alpha = 0.4f)
        active -> activeFg
        else -> inactiveFg
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, if (enabled) borderColor else StudioColors.Outline.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

private fun DrawScope.drawCornerHandles(
    rect: Rect,
    armLength: Float,
    strokeWidth: Float
) {
    val arm = armLength.coerceAtMost(rect.width * 0.35f)
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Square)
    val path = Path().apply {
        // Top-left
        moveTo(rect.left, rect.top + arm)
        lineTo(rect.left, rect.top)
        lineTo(rect.left + arm, rect.top)
        // Top-right
        moveTo(rect.right - arm, rect.top)
        lineTo(rect.right, rect.top)
        lineTo(rect.right, rect.top + arm)
        // Bottom-left
        moveTo(rect.left, rect.bottom - arm)
        lineTo(rect.left, rect.bottom)
        lineTo(rect.left + arm, rect.bottom)
        // Bottom-right
        moveTo(rect.right - arm, rect.bottom)
        lineTo(rect.right, rect.bottom)
        lineTo(rect.right, rect.bottom - arm)
    }
    drawPath(path = path, color = Color.White, style = stroke)
}
