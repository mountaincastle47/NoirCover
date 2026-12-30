package com.noircover.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.noircover.app.core.BadgeLayout
import com.noircover.app.core.CornerHandle
import com.noircover.app.core.CropGeometry
import com.noircover.app.core.IntCropSquare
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
    straightenDegrees: Float,
    isStraightening: Boolean,
    crop: IntCropSquare,
    gradedPreviewBitmap: Bitmap?,
    showGrid: Boolean,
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

    val orientedImage = remember(orientedPreviewBitmap) { orientedPreviewBitmap.asImageBitmap() }
    val gradedImage = remember(gradedPreviewBitmap) { gradedPreviewBitmap?.asImageBitmap() }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val currentCrop by rememberUpdatedState(crop)
    val currentBaseW by rememberUpdatedState(baseWidth)
    val currentBaseH by rememberUpdatedState(baseHeight)
    val currentAngle by rememberUpdatedState(straightenDegrees)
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
        }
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
